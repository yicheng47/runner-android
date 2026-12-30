package com.wycstudios.runner.android.services.photos

import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.CompanionErrorException
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.UploadCancelRequest
import com.wycstudios.runner.android.models.companion.UploadChunkRequest
import com.wycstudios.runner.android.models.companion.UploadStartRequest
import com.wycstudios.runner.android.models.companion.UploadStartResult
import com.wycstudios.runner.android.services.connection.DispatchedPhotoRequest
import com.wycstudios.runner.android.services.connection.OutboundWriteStatus
import com.wycstudios.runner.android.services.connection.PhotoChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

data class PhotoInput(
    val name: String,
    val cleanup: () -> Unit = {},
    val load: suspend () -> ByteArray?,
) {
    override fun toString(): String = "PhotoInput([redacted])"
}

data class PhotoDraftItem(
    val id: String = UUID.randomUUID().toString(),
    val photo: PreparedPhoto? = null,
    val preparing: Boolean = true,
)

data class PhotoTransferProgress(
    val item: Int,
    val totalItems: Int,
    val bytesSent: Long,
    val totalBytes: Long,
)

sealed interface PhotoDraftNotice {
    data object MaxCountExceeded : PhotoDraftNotice
    data object ResizeFailed : PhotoDraftNotice
    data class Custom(val message: String) : PhotoDraftNotice
}

sealed interface PhotoDraftFailure {
    data object Interrupted : PhotoDraftFailure
    data class HostRejected(val message: String) : PhotoDraftFailure
}

data class PhotoDeliveryCompletion(
    val id: Long,
    val result: PhotoDeliveryResult,
)

data class PhotoDraftState(
    val items: List<PhotoDraftItem> = emptyList(),
    val progress: PhotoTransferProgress? = null,
    val confirming: Boolean = false,
    val unconfirmed: Boolean = false,
    val failure: PhotoDraftFailure? = null,
    val notice: PhotoDraftNotice? = null,
    val lastCompletion: PhotoDeliveryCompletion? = null,
) {
    val locked: Boolean
        get() = progress != null || confirming

    val remaining: Int
        get() = (MAX_PHOTO_COUNT - items.size).coerceAtLeast(0)

    val preparing: Boolean
        get() = items.any { it.preparing }

    val totalBytes: Long
        get() = items.sumOf { it.photo?.sizeBytes?.toLong() ?: 0L }

    val overTotal: Boolean
        get() = totalBytes > MAX_PHOTO_TOTAL_BYTES

    val ready: Boolean
        get() = items.isNotEmpty() &&
            !locked &&
            !unconfirmed &&
            !preparing &&
            !overTotal &&
            items.all { it.photo != null && it.photo.limit == null }
}

sealed interface PhotoDeliveryResult {
    data class Confirmed(val count: Int) : PhotoDeliveryResult
    data object Unconfirmed : PhotoDeliveryResult
    data object Cancelled : PhotoDeliveryResult
    data class Failed(val message: String?) : PhotoDeliveryResult
}

private class InvalidPhotoReplyException : IllegalStateException("Invalid photo reply from host.")

/**
 * Retained owner of a photo review or Mission Feed attachment batch.
 * Lives in [com.wycstudios.runner.android.stores.HostStore] so selection, bounded preparation,
 * in-flight transfers, confirmed callbacks, and recovery state survive Activity recreation and
 * fold transitions without relying on ephemeral Compose scopes.
 */
class PhotoDraftController(
    private val scope: CoroutineScope,
    private val codec: PhotoImageCodec,
    private val prepDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val payloadStore: (ByteArray) -> PhotoPayload = { PhotoPayload.InMemory(it) },
    maxConcurrentPreparations: Int = DEFAULT_MAX_CONCURRENT_PREPARATIONS,
) {
    private val stateLock = Any()
    private val _state = MutableStateFlow(PhotoDraftState())
    val state: StateFlow<PhotoDraftState> = _state.asStateFlow()

    private val prepSemaphore = Semaphore(maxConcurrentPreparations.coerceAtLeast(1))
    private val nextCompletionId = AtomicLong(1L)

    private class ActiveBatch(
        val channel: PhotoChannel,
        val connectionId: Long,
    ) {
        val lock = Any()
        val stagedIds = ArrayList<String>()
        var stagingJob: Job? = null
        var cancelled = false
        var interrupted = false
    }

    private var activeBatch: ActiveBatch? = null

    fun add(inputs: List<PhotoInput>) {
        if (inputs.isEmpty()) return
        val slots: List<Pair<PhotoDraftItem, PhotoInput>> = synchronized(stateLock) {
            val cur = _state.value
            if (cur.locked || cur.unconfirmed) {
                inputs.forEach { runCatching { it.cleanup() } }
                return
            }
            if (inputs.size > cur.remaining) {
                _state.value = cur.copy(notice = PhotoDraftNotice.MaxCountExceeded)
                inputs.forEach { runCatching { it.cleanup() } }
                return
            }
            val created = inputs.map { PhotoDraftItem(preparing = true) to it }
            _state.value = cur.copy(
                items = cur.items + created.map { it.first },
                failure = null,
                notice = null,
            )
            created
        }
        // Bound concurrent photo reading and decoding so multi-select batches cannot spike memory.
        for ((slot, input) in slots) {
            scope.launch(prepDispatcher) {
                try {
                    prepSemaphore.withPermit {
                        val stillPresent = synchronized(stateLock) {
                            _state.value.items.any { it.id == slot.id }
                        }
                        if (!stillPresent) return@withPermit
                        val rawBytes = runCatching { input.load() }.getOrNull()
                        val prepared = rawBytes?.let {
                            PhotoPreparation.prepare(
                                rawBytes = it,
                                name = input.name,
                                codec = codec,
                                smaller = false,
                                payloadStore = payloadStore,
                            )
                        }
                        finishPrepare(slot.id, prepared, keepExistingOnNull = false)
                    }
                } finally {
                    runCatching { input.cleanup() }
                }
            }
        }
    }

    fun shrink(itemId: String) {
        val targetPhoto: PreparedPhoto = synchronized(stateLock) {
            val cur = _state.value
            if (cur.locked || cur.unconfirmed) return
            val idx = cur.items.indexOfFirst { it.id == itemId }
            if (idx < 0) return
            val item = cur.items[idx]
            val existing = item.photo ?: return
            if (item.preparing) return
            val updated = cur.items.toMutableList()
            updated[idx] = item.copy(preparing = true)
            _state.value = cur.copy(items = updated, failure = null, notice = null)
            existing
        }

        scope.launch(prepDispatcher) {
            prepSemaphore.withPermit {
                val stillSame = synchronized(stateLock) {
                    _state.value.items.firstOrNull { it.id == itemId }?.photo === targetPhoto
                }
                if (!stillSame) return@withPermit
                val rawBytes = runCatching { targetPhoto.payload.readAllBytes() }.getOrNull()
                val resized = rawBytes?.let {
                    PhotoPreparation.prepare(
                        rawBytes = it,
                        name = targetPhoto.name,
                        codec = codec,
                        smaller = true,
                        payloadStore = payloadStore,
                    )
                }
                finishPrepare(
                    itemId = itemId,
                    prepared = resized,
                    keepExistingOnNull = true,
                    previous = targetPhoto,
                )
            }
        }
    }

    private fun finishPrepare(
        itemId: String,
        prepared: PreparedPhoto?,
        keepExistingOnNull: Boolean,
        previous: PreparedPhoto? = null,
    ) {
        var payloadToDelete: PhotoPayload? = null
        synchronized(stateLock) {
            val cur = _state.value
            val idx = cur.items.indexOfFirst { it.id == itemId }
            if (idx < 0) {
                payloadToDelete = prepared?.payload
                return@synchronized
            }
            val updated = cur.items.toMutableList()
            val existing = updated[idx]
            if (prepared != null) {
                updated[idx] = existing.copy(photo = prepared, preparing = false)
                if (previous != null && previous.payload !== prepared.payload) {
                    payloadToDelete = previous.payload
                }
                _state.value = cur.copy(items = updated)
            } else if (keepExistingOnNull) {
                updated[idx] = existing.copy(preparing = false)
                _state.value = cur.copy(items = updated, notice = PhotoDraftNotice.ResizeFailed)
            } else {
                updated[idx] = existing.copy(photo = null, preparing = false)
                _state.value = cur.copy(items = updated)
            }
        }
        payloadToDelete?.delete()
    }

    fun remove(itemId: String) {
        var deleted: PhotoPayload? = null
        synchronized(stateLock) {
            val cur = _state.value
            if (cur.locked || cur.unconfirmed) return
            val target = cur.items.firstOrNull { it.id == itemId } ?: return
            deleted = target.photo?.payload
            _state.value = cur.copy(
                items = cur.items.filterNot { it.id == itemId },
                failure = null,
                notice = null,
            )
        }
        deleted?.delete()
    }

    fun setNotice(notice: PhotoDraftNotice?) {
        synchronized(stateLock) {
            _state.value = _state.value.copy(notice = notice)
        }
    }

    fun clearFailure() {
        synchronized(stateLock) {
            _state.value = _state.value.copy(failure = null)
        }
    }

    fun consumeCompletion(id: Long) {
        synchronized(stateLock) {
            if (_state.value.lastCompletion?.id == id) {
                _state.value = _state.value.copy(lastCompletion = null)
            }
        }
    }

    fun discard() {
        val payloads = ArrayList<PhotoPayload>()
        synchronized(stateLock) {
            val cur = _state.value
            if (cur.locked) return
            for (item in cur.items) {
                item.photo?.payload?.let(payloads::add)
            }
            _state.value = PhotoDraftState()
        }
        payloads.forEach { it.delete() }
    }

    fun forceClear() {
        val batchToCancel: ActiveBatch?
        val payloads = ArrayList<PhotoPayload>()
        synchronized(stateLock) {
            batchToCancel = activeBatch
            activeBatch = null
            for (item in _state.value.items) {
                item.photo?.payload?.let(payloads::add)
            }
            _state.value = PhotoDraftState()
        }
        if (batchToCancel != null) {
            cancelBatch(batchToCancel)
        }
        payloads.forEach { it.delete() }
    }

    fun checkedDestination() {
        synchronized(stateLock) {
            if (_state.value.unconfirmed) {
                _state.value = _state.value.copy(unconfirmed = false)
            }
        }
    }

    fun cancel(interrupted: Boolean = false) {
        val batchToCancel: ActiveBatch? = synchronized(stateLock) {
            val cur = _state.value
            val current = activeBatch ?: return
            if (cur.confirming) {
                // During confirming, mark the batch cancelled so a not-yet-written final request is
                // aborted by HostClient's shouldDispatch gate without clobbering an already-written one.
                synchronized(current.lock) {
                    current.cancelled = true
                    if (interrupted) current.interrupted = true
                }
                return
            }
            activeBatch = null
            _state.value = cur.copy(
                progress = null,
                failure = if (interrupted) PhotoDraftFailure.Interrupted else null,
            )
            current
        }
        if (batchToCancel != null) {
            cancelBatch(batchToCancel)
        }
    }

    /**
     * Runs the full upload and final delivery transaction inside this controller's retained [scope]
     * so Activity recreation (rotation/folding) never cancels an in-flight upload or final reply.
     */
    fun startDelivery(
        channel: PhotoChannel,
        connectionId: Long,
        terminalSession: String? = null,
        eligible: () -> Boolean,
        beforeStart: (suspend () -> Unit)? = null,
        buildFinal: (Long, List<String>) -> ClientMessage,
        validateFinal: (JsonElement) -> Boolean,
        onConfirmed: (suspend (Int) -> Unit)? = null,
    ): Deferred<PhotoDeliveryResult> {
        val (photos, current) = synchronized(stateLock) {
            val cur = _state.value
            if (!cur.ready || !eligible()) {
                return CompletableDeferred(PhotoDeliveryResult.Cancelled)
            }
            val prepared = cur.items.mapNotNull { it.photo }
            if (prepared.size != cur.items.size || prepared.isEmpty()) {
                return CompletableDeferred(PhotoDeliveryResult.Cancelled)
            }
            val batch = ActiveBatch(channel = channel, connectionId = connectionId)
            activeBatch = batch
            val totalBytes = prepared.sumOf { it.sizeBytes.toLong() }
            _state.value = cur.copy(
                failure = null,
                notice = null,
                lastCompletion = null,
                progress = PhotoTransferProgress(
                    item = 1,
                    totalItems = prepared.size,
                    bytesSent = 0L,
                    totalBytes = totalBytes,
                ),
            )
            prepared to batch
        }

        return scope.async {
            runDelivery(
                photos = photos,
                current = current,
                channel = channel,
                connectionId = connectionId,
                terminalSession = terminalSession,
                eligible = eligible,
                beforeStart = beforeStart,
                buildFinal = buildFinal,
                validateFinal = validateFinal,
                onConfirmed = onConfirmed,
            )
        }
    }

    suspend fun deliver(
        channel: PhotoChannel,
        connectionId: Long,
        terminalSession: String? = null,
        eligible: () -> Boolean,
        beforeStart: (suspend () -> Unit)? = null,
        buildFinal: (Long, List<String>) -> ClientMessage,
        validateFinal: (JsonElement) -> Boolean,
        onConfirmed: (suspend (Int) -> Unit)? = null,
    ): PhotoDeliveryResult = startDelivery(
        channel = channel,
        connectionId = connectionId,
        terminalSession = terminalSession,
        eligible = eligible,
        beforeStart = beforeStart,
        buildFinal = buildFinal,
        validateFinal = validateFinal,
        onConfirmed = onConfirmed,
    ).await()

    private suspend fun runDelivery(
        photos: List<PreparedPhoto>,
        current: ActiveBatch,
        channel: PhotoChannel,
        connectionId: Long,
        terminalSession: String?,
        eligible: () -> Boolean,
        beforeStart: (suspend () -> Unit)?,
        buildFinal: (Long, List<String>) -> ClientMessage,
        validateFinal: (JsonElement) -> Boolean,
        onConfirmed: (suspend (Int) -> Unit)?,
    ): PhotoDeliveryResult {
        val totalBytes = photos.sumOf { it.sizeBytes.toLong() }
        var finalReq: DispatchedPhotoRequest? = null

        try {
            val stagingDeferred = scope.async {
                if (beforeStart != null) {
                    beforeStart()
                }
                var acknowledged = 0L
                for ((index, photo) in photos.withIndex()) {
                    if (!isActive || !eligible() || isBatchCancelled(current)) throw CancellationException()
                    updateProgress(current, index + 1, photos.size, acknowledged, totalBytes)

                    val startReq = channel.submitPhoto(
                        connectionId = connectionId,
                        shouldDispatch = { eligible() && !isBatchCancelled(current) },
                    ) { reqId ->
                        ClientMessage.UploadStart(
                            UploadStartRequest(
                                id = reqId,
                                name = photo.name,
                                size = photo.sizeBytes.toLong(),
                                mediaType = photo.mediaType,
                                terminalSession = terminalSession,
                            ),
                        )
                    }

                    // If cancelled while uploadStart is already on the wire, collect its uploadId
                    // in the background and cancel it on the original channel so the host cleans up.
                    val startJson = try {
                        startReq.response.await().getOrThrow()
                    } catch (ce: CancellationException) {
                        scope.launch(NonCancellable) {
                            val late = runCatching { startReq.response.await().getOrNull() }.getOrNull()
                            val lateId = late?.let {
                                runCatching { CompanionJson.decodeFromJsonElement<UploadStartResult>(it).uploadId }.getOrNull()
                            }
                            if (lateId != null) {
                                channel.submitPhoto(connectionId) { id ->
                                    ClientMessage.UploadCancel(UploadCancelRequest(id = id, uploadId = lateId))
                                }
                            }
                        }
                        throw ce
                    }

                    val startResult = CompanionJson.decodeFromJsonElement<UploadStartResult>(startJson)
                    val shouldCancelNow = synchronized(current.lock) {
                        if (current.cancelled) {
                            true
                        } else {
                            current.stagedIds.add(startResult.uploadId)
                            false
                        }
                    }
                    if (shouldCancelNow) {
                        channel.submitPhoto(connectionId) { id ->
                            ClientMessage.UploadCancel(UploadCancelRequest(id = id, uploadId = startResult.uploadId))
                        }
                        throw CancellationException()
                    }

                    val hostChunkSize = startResult.chunkSize
                    if (hostChunkSize <= 0L) throw InvalidPhotoReplyException()
                    val maxStep = minOf(hostChunkSize, MAX_UPLOAD_CHUNK_BYTES.toLong()).toInt()
                    if (maxStep <= 0) throw InvalidPhotoReplyException()

                    var offset = 0
                    while (offset < photo.sizeBytes) {
                        if (!isActive || !eligible() || isBatchCancelled(current)) throw CancellationException()
                        val end = minOf(photo.sizeBytes, offset + maxStep)
                        val len = end - offset
                        if (len <= 0) throw InvalidPhotoReplyException()
                        val chunkBytes = withContext(prepDispatcher) {
                            photo.payload.readRange(offset, len)
                        }
                        if (chunkBytes.size != len) throw InvalidPhotoReplyException()
                        val chunkOffset = offset.toLong()
                        val chunkReq = channel.submitPhoto(
                            connectionId = connectionId,
                            shouldDispatch = { eligible() && !isBatchCancelled(current) },
                        ) { reqId ->
                            ClientMessage.UploadChunk(
                                UploadChunkRequest(
                                    id = reqId,
                                    uploadId = startResult.uploadId,
                                    offset = chunkOffset,
                                    data = TerminalBytes(chunkBytes),
                                ),
                            )
                        }
                        val chunkReply = try {
                            chunkReq.response.await().getOrThrow()
                        } catch (ce: CancellationException) {
                            chunkReq.response.cancel()
                            throw ce
                        }
                        if (chunkReply != JsonNull) throw InvalidPhotoReplyException()
                        acknowledged += len
                        offset = end
                        updateProgress(current, index + 1, photos.size, acknowledged, totalBytes)
                    }
                }
            }

            synchronized(current.lock) {
                if (current.cancelled) {
                    stagingDeferred.cancel()
                } else {
                    current.stagingJob = stagingDeferred
                }
            }
            stagingDeferred.await()

            // Re-check eligibility and enter confirming state atomically before final dispatch.
            val stagedIds: List<String> = synchronized(stateLock) {
                if (activeBatch !== current || isBatchCancelled(current) || !eligible()) {
                    throw CancellationException()
                }
                _state.value = _state.value.copy(progress = null, confirming = true)
                synchronized(current.lock) { current.stagedIds.toList() }
            }

            val req = channel.submitPhoto(
                connectionId = connectionId,
                shouldDispatch = { eligible() && !isBatchCancelled(current) },
            ) { reqId ->
                buildFinal(reqId, stagedIds)
            }
            finalReq = req

            val writeStatus = req.written.await()
            if (writeStatus == OutboundWriteStatus.Cancelled) {
                throw CancellationException()
            }
            val finalReply = req.response.await().getOrThrow()
            if (!validateFinal(finalReply)) {
                throw InvalidPhotoReplyException()
            }

            val result = PhotoDeliveryResult.Confirmed(photos.size)
            val payloadsToDelete = ArrayList<PhotoPayload>()
            val stillOwned = synchronized(stateLock) {
                if (activeBatch !== current) return@synchronized false
                for (item in _state.value.items) {
                    item.photo?.payload?.let(payloadsToDelete::add)
                }
                activeBatch = null
                _state.value = PhotoDraftState(
                    lastCompletion = PhotoDeliveryCompletion(nextCompletionId.getAndIncrement(), result),
                )
                true
            }
            payloadsToDelete.forEach { it.delete() }
            if (stillOwned && onConfirmed != null) {
                withContext(NonCancellable) {
                    runCatching { onConfirmed(photos.size) }
                }
            }
            return result
        } catch (err: Throwable) {
            val hostRejection = err as? CompanionErrorException
            // If finalReq was already submitted, resolve its true wire status under NonCancellable
            // so a cancellation between submitPhoto and written.await never misclassifies a sent request.
            val dispatchedFinal = finalReq?.let { req ->
                withContext(NonCancellable) {
                    val status = runCatching { req.written.await() }.getOrNull()
                    status != null && status != OutboundWriteStatus.Cancelled
                }
            } ?: false

            if (dispatchedFinal && hostRejection == null) {
                val result = PhotoDeliveryResult.Unconfirmed
                synchronized(stateLock) {
                    if (activeBatch !== current) return result
                    activeBatch = null
                    _state.value = _state.value.copy(
                        progress = null,
                        confirming = false,
                        unconfirmed = true,
                        failure = null,
                        lastCompletion = PhotoDeliveryCompletion(nextCompletionId.getAndIncrement(), result),
                    )
                }
                return result
            }

            val (wasCancelledBeforeCatch, wasInterruptedBeforeCatch) = synchronized(current.lock) {
                current.cancelled to current.interrupted
            }
            cancelBatch(current)
            val result: PhotoDeliveryResult = synchronized(stateLock) {
                // Never touch state if this batch was already superseded by cancel() + a new Retry.
                if (activeBatch !== current) {
                    return@synchronized PhotoDeliveryResult.Cancelled
                }
                activeBatch = null
                val nextFailure = when {
                    hostRejection != null -> PhotoDraftFailure.HostRejected(hostRejection.error.message)
                    wasCancelledBeforeCatch && !wasInterruptedBeforeCatch -> null
                    else -> PhotoDraftFailure.Interrupted
                }
                val res = when {
                    hostRejection != null -> PhotoDeliveryResult.Failed(hostRejection.error.message)
                    wasCancelledBeforeCatch -> PhotoDeliveryResult.Cancelled
                    else -> PhotoDeliveryResult.Failed(null)
                }
                _state.value = _state.value.copy(
                    progress = null,
                    confirming = false,
                    failure = nextFailure,
                    lastCompletion = PhotoDeliveryCompletion(nextCompletionId.getAndIncrement(), res),
                )
                res
            }
            return result
        }
    }

    private fun isBatchCancelled(batch: ActiveBatch): Boolean =
        synchronized(batch.lock) { batch.cancelled }

    private fun updateProgress(
        batch: ActiveBatch,
        item: Int,
        totalItems: Int,
        bytesSent: Long,
        totalBytes: Long,
    ) {
        synchronized(stateLock) {
            if (activeBatch !== batch) return
            val cur = _state.value
            if (cur.confirming) return
            _state.value = cur.copy(
                progress = PhotoTransferProgress(
                    item = item,
                    totalItems = totalItems,
                    bytesSent = bytesSent,
                    totalBytes = totalBytes,
                ),
            )
        }
    }

    private fun cancelBatch(batch: ActiveBatch) {
        val idsToCancel: List<String>
        val jobToCancel: Job?
        synchronized(batch.lock) {
            batch.cancelled = true
            idsToCancel = batch.stagedIds.toList()
            batch.stagedIds.clear()
            jobToCancel = batch.stagingJob
            batch.stagingJob = null
        }
        jobToCancel?.cancel()
        // PhotoChannel.submitPhoto is non-blocking; enqueue cancellations synchronously so callers
        // and subsequent retries immediately observe the UploadCancel frames on the original channel.
        for (uploadId in idsToCancel) {
            batch.channel.submitPhoto(batch.connectionId) { id ->
                ClientMessage.UploadCancel(UploadCancelRequest(id = id, uploadId = uploadId))
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT_PREPARATIONS: Int = 2
    }
}
