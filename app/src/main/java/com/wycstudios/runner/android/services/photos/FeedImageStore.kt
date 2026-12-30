package com.wycstudios.runner.android.services.photos

import com.wycstudios.runner.android.models.companion.AttachmentFetchRequest
import com.wycstudios.runner.android.models.companion.AttachmentFetchResult
import com.wycstudios.runner.android.models.companion.AttachmentVariant
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.DEFAULT_ATTACHMENT_MAX_BYTES
import com.wycstudios.runner.android.services.connection.PhotoChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.ByteArrayOutputStream

data class FeedImageKey(
    val hostFingerprint: String,
    val missionId: String,
    val eventId: String,
    val index: Int,
    val variant: AttachmentVariant,
)

class InvalidAttachmentChunkException(
    message: String = "Invalid attachment response from host.",
) : IllegalStateException(message)

/**
 * Validates chunked `attachmentFetch` streams against total-size caps, offset continuity,
 * forward progress, per-chunk size cap (64 KiB), and exact EOF termination.
 */
class AttachmentChunkBuffer {
    private var expectedTotal: Long? = null
    private val out = ByteArrayOutputStream()

    val offset: Long get() = out.size().toLong()
    val totalBytes: Long? get() = expectedTotal

    fun append(chunk: AttachmentFetchResult) {
        val bytes = chunk.data.bytes
        if (chunk.totalBytes <= 0L || chunk.totalBytes > MAX_PHOTO_BYTES.toLong()) {
            throw InvalidAttachmentChunkException("Attachment size out of bounds.")
        }
        val expected = expectedTotal
        if (expected != null && expected != chunk.totalBytes) {
            throw InvalidAttachmentChunkException("Attachment totalBytes changed mid-transfer.")
        }
        val currentOffset = offset
        if (chunk.offset != currentOffset) {
            throw InvalidAttachmentChunkException("Attachment offset mismatch.")
        }
        if (bytes.isEmpty() || bytes.size > MAX_UPLOAD_CHUNK_BYTES) {
            throw InvalidAttachmentChunkException("Attachment chunk size out of bounds.")
        }
        val nextOffset = currentOffset + bytes.size.toLong()
        if (nextOffset > chunk.totalBytes) {
            throw InvalidAttachmentChunkException("Attachment chunk exceeded totalBytes.")
        }
        val reachedEnd = nextOffset == chunk.totalBytes
        if (chunk.eof != reachedEnd) {
            throw InvalidAttachmentChunkException("Attachment EOF flag mismatch.")
        }
        expectedTotal = chunk.totalBytes
        out.write(bytes)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/**
 * Bounded LRU cache and prioritized fetcher for Mission Feed attachments.
 *
 * - Keys cache entries by `(hostFingerprint, missionId, eventId, index, variant)`.
 * - Limits concurrent `thumbnail` fetches to [maxConcurrentThumbnails] per route while letting
 *   selected `original` fetches bypass the thumbnail queue.
 * - Increments [epoch] on [clear] (forget host, retire host, sign-out) so obsolete requests fail
 *   fast and late results can never write back into the cache.
 */
class FeedImageStore(
    private val validateImageBytes: (ByteArray) -> Boolean = { bytes ->
        AndroidPhotoCodec.validateDecodedImageBounds(bytes) != null
    },
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxTotalBytes: Int = DEFAULT_MAX_TOTAL_BYTES,
    private val maxConcurrentThumbnails: Int = DEFAULT_MAX_CONCURRENT_THUMBNAILS,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val lock = Any()
    private val _epoch = MutableStateFlow(0L)
    val epoch: StateFlow<Long> = _epoch.asStateFlow()

    private val cache = LinkedHashMap<FeedImageKey, ByteArray>(16, 0.75f, true)
    private var totalCachedBytes: Int = 0
    private var activeThumbnails: Int = 0
    private val thumbnailQueue = ArrayDeque<CompletableDeferred<Unit>>()

    fun cached(key: FeedImageKey): ByteArray? = synchronized(lock) {
        cache[key]
    }

    fun cachedSize(): Int = synchronized(lock) { cache.size }

    fun clear() {
        val waiters: List<CompletableDeferred<Unit>> = synchronized(lock) {
            _epoch.value = _epoch.value + 1L
            cache.clear()
            totalCachedBytes = 0
            val drained = thumbnailQueue.toList()
            thumbnailQueue.clear()
            drained
        }
        for (waiter in waiters) {
            waiter.cancel(CancellationException("Feed image cache cleared."))
        }
    }

    suspend fun load(
        key: FeedImageKey,
        channel: PhotoChannel,
        connectionId: Long,
    ): ByteArray {
        val startEpoch = synchronized(lock) {
            val hit = cache[key]
            if (hit != null) return hit
            _epoch.value
        }

        val acquiredThumbnailSlot = key.variant == AttachmentVariant.Thumbnail
        if (acquiredThumbnailSlot) {
            acquireThumbnailSlot(startEpoch)
        }
        try {
            val buffer = AttachmentChunkBuffer()
            while (true) {
                currentCoroutineContext().ensureActive()
                if (_epoch.value != startEpoch) throw CancellationException("Feed image cache cleared.")
                val fetchOffset = buffer.offset
                val dispatched = channel.submitPhoto(
                    connectionId = connectionId,
                    shouldDispatch = { _epoch.value == startEpoch },
                ) { reqId ->
                    ClientMessage.AttachmentFetch(
                        AttachmentFetchRequest(
                            id = reqId,
                            mission = key.missionId,
                            eventId = key.eventId,
                            index = key.index,
                            variant = key.variant,
                            offset = fetchOffset,
                            maxBytes = DEFAULT_ATTACHMENT_MAX_BYTES,
                        ),
                    )
                }
                val json = try {
                    dispatched.response.await().getOrThrow()
                } catch (ce: CancellationException) {
                    dispatched.response.cancel()
                    throw ce
                }
                val chunk = CompanionJson.decodeFromJsonElement<AttachmentFetchResult>(json)
                buffer.append(chunk)
                if (chunk.eof) break
            }

            val bytes = buffer.toByteArray()
            val valid = withContext(decodeDispatcher) {
                validateImageBytes(bytes)
            }
            if (!valid) {
                throw InvalidAttachmentChunkException("Attachment image failed validation.")
            }

            synchronized(lock) {
                if (_epoch.value != startEpoch) {
                    throw CancellationException("Feed image cache cleared before storing result.")
                }
                if (bytes.size <= maxTotalBytes) {
                    val prev = cache.put(key, bytes)
                    if (prev != null) totalCachedBytes -= prev.size
                    totalCachedBytes += bytes.size
                    evictLocked()
                }
            }
            return bytes
        } finally {
            if (acquiredThumbnailSlot) {
                releaseThumbnailSlot()
            }
        }
    }

    private suspend fun acquireThumbnailSlot(startEpoch: Long) {
        val waiter: CompletableDeferred<Unit>? = synchronized(lock) {
            if (_epoch.value != startEpoch) throw CancellationException("Feed image cache cleared.")
            if (activeThumbnails < maxConcurrentThumbnails) {
                activeThumbnails++
                null
            } else {
                CompletableDeferred<Unit>().also { thumbnailQueue.addLast(it) }
            }
        }
        if (waiter == null) return
        try {
            waiter.await()
        } catch (err: Throwable) {
            val grantedBeforeCancel = synchronized(lock) {
                val removed = thumbnailQueue.remove(waiter)
                !removed && waiter.isCompleted && !waiter.isCancelled
            }
            if (grantedBeforeCancel) {
                releaseThumbnailSlot()
            }
            throw err
        }
    }

    private fun releaseThumbnailSlot() {
        var nextToWake: CompletableDeferred<Unit>? = null
        synchronized(lock) {
            while (thumbnailQueue.isNotEmpty()) {
                val candidate = thumbnailQueue.removeFirst()
                if (!candidate.isCancelled) {
                    nextToWake = candidate
                    break
                }
            }
            if (nextToWake == null) {
                activeThumbnails = (activeThumbnails - 1).coerceAtLeast(0)
            }
        }
        nextToWake?.complete(Unit)
    }

    private fun evictLocked() {
        val iterator = cache.entries.iterator()
        while ((cache.size > maxEntries || totalCachedBytes > maxTotalBytes) && iterator.hasNext()) {
            val oldest = iterator.next()
            totalCachedBytes -= oldest.value.size
            iterator.remove()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 128
        const val DEFAULT_MAX_TOTAL_BYTES: Int = 32 * 1_048_576
        const val DEFAULT_MAX_CONCURRENT_THUMBNAILS: Int = 3
    }
}
