package com.wycstudios.runner.android.services.photos

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Android API 31+ codec backed by [ImageDecoder] so bounds, animation flags, EXIF orientation,
 * and downsampling are applied before allocating pixel memory.
 */
object AndroidPhotoCodec : PhotoImageCodec {
    private val ALLOWED_MIME_TYPES = setOf(
        "image/png",
        "image/jpeg",
        "image/jpg",
        "image/webp",
        "image/heif",
        "image/heic",
    )

    override fun inspect(bytes: ByteArray): CodecImageInfo? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        var result: CodecImageInfo? = null
        // Probe header via minimal 1x1 decode so animated flags and EXIF-oriented size come directly
        // from the platform decoder without allocating full image memory.
        val probeBitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val mime = info.mimeType.lowercase()
            if (info.isAnimated || (mime.isNotEmpty() && mime !in ALLOWED_MIME_TYPES)) {
                result = CodecImageInfo(
                    orientedWidth = info.size.width,
                    orientedHeight = info.size.height,
                    mimeType = mime,
                    animated = true,
                )
            } else {
                result = CodecImageInfo(
                    orientedWidth = info.size.width,
                    orientedHeight = info.size.height,
                    mimeType = mime,
                    animated = false,
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(1, 1)
        }
        probeBitmap.recycle()
        result?.takeIf { !it.animated && it.orientedWidth > 0 && it.orientedHeight > 0 }
    }.getOrNull()

    override fun decodeThumbnailPng(bytes: ByteArray, maxSide: Int): ByteArray? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        var rejected = false
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val mime = info.mimeType.lowercase()
            if (info.isAnimated || (mime.isNotEmpty() && mime !in ALLOWED_MIME_TYPES)) {
                rejected = true
                decoder.setTargetSize(1, 1)
                return@decodeBitmap
            }
            val (tw, th) = PhotoPreparation.scaledDimensions(info.size.width, info.size.height, maxSide)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(tw, th)
        }
        try {
            if (rejected) return@runCatching null
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return@runCatching null
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    override fun transcode(
        bytes: ByteArray,
        outputFormat: PhotoOutputFormat,
        targetWidth: Int,
        targetHeight: Int,
        quality: Int,
        rawOrientation: Int,
    ): EncodedPhotoBytes? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        var rejected = false
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val mime = info.mimeType.lowercase()
            if (info.isAnimated || (mime.isNotEmpty() && mime !in ALLOWED_MIME_TYPES)) {
                rejected = true
                decoder.setTargetSize(1, 1)
                return@decodeBitmap
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(targetWidth.coerceAtLeast(1), targetHeight.coerceAtLeast(1))
        }
        try {
            if (rejected) return@runCatching null
            val out = ByteArrayOutputStream()
            val compressFormat = when (outputFormat) {
                PhotoOutputFormat.Png -> Bitmap.CompressFormat.PNG
                PhotoOutputFormat.Jpeg -> Bitmap.CompressFormat.JPEG
            }
            if (!bitmap.compress(compressFormat, quality.coerceIn(1, 100), out)) return@runCatching null
            EncodedPhotoBytes(
                bytes = out.toByteArray(),
                width = bitmap.width,
                height = bitmap.height,
            )
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    /**
     * Validates a downloaded Feed attachment image with bounded decoding so oversized or malformed
     * payloads never allocate excessive memory.
     */
    fun validateDecodedImageBounds(bytes: ByteArray): Pair<Int, Int>? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        var size: Pair<Int, Int>? = null
        var valid = true
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            if (w <= 0 || h <= 0 ||
                maxOf(w, h) > MAX_PHOTO_SIDE ||
                w.toLong() > MAX_PHOTO_PIXELS / h.toLong()
            ) {
                valid = false
                decoder.setTargetSize(1, 1)
                return@decodeBitmap
            }
            size = w to h
            val (tw, th) = PhotoPreparation.scaledDimensions(w, h, 128)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(tw, th)
        }
        bitmap.recycle()
        if (valid) size else null
    }.getOrNull()

    fun decodeBoundedBitmap(bytes: ByteArray, maxSide: Int): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        var valid = true
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            if (w <= 0 || h <= 0 ||
                maxOf(w, h) > MAX_PHOTO_SIDE ||
                w.toLong() > MAX_PHOTO_PIXELS / h.toLong()
            ) {
                valid = false
                decoder.setTargetSize(1, 1)
                return@decodeBitmap
            }
            val (tw, th) = PhotoPreparation.scaledDimensions(w, h, maxSide)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(tw, th)
        }
        if (!valid) {
            bitmap.recycle()
            null
        } else {
            bitmap
        }
    }.getOrNull()

    /**
     * Decodes a local photo for on-device preview by downsampling directly to [maxSide] during
     * decode. Unlike [decodeBoundedBitmap], this permits locally selected over-dimension images
     * (such as 48 MP camera shots) to be previewed before the user decides whether to shrink them.
     */
    fun decodePreviewBitmap(bytes: ByteArray, maxSide: Int): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        var rejected = false
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val mime = info.mimeType.lowercase()
            if (w <= 0 || h <= 0 || info.isAnimated || (mime.isNotEmpty() && mime !in ALLOWED_MIME_TYPES)) {
                rejected = true
                decoder.setTargetSize(1, 1)
                return@decodeBitmap
            }
            val (tw, th) = PhotoPreparation.scaledDimensions(w, h, maxSide)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(tw, th)
        }
        if (rejected) {
            bitmap.recycle()
            null
        } else {
            bitmap
        }
    }.getOrNull()
}

object PhotoTempStorage {
    const val STAGING_DIR = "photo-staging"
    const val CAMERA_DIR = "photo-camera"
    const val SHARE_DIR = "photo-share"
    private const val MAX_RETAINED_SHARES = 16
    private const val SHARE_MAX_AGE_MS = 30L * 60L * 1_000L

    fun stagingDir(context: Context): File = File(context.cacheDir, STAGING_DIR).apply { mkdirs() }
    fun cameraDir(context: Context): File = File(context.cacheDir, CAMERA_DIR).apply { mkdirs() }
    fun shareDir(context: Context): File = File(context.cacheDir, SHARE_DIR).apply { mkdirs() }

    fun createCameraFile(context: Context): File =
        File(cameraDir(context), "capture-${UUID.randomUUID()}.jpg")

    fun createShareFile(context: Context, name: String): File {
        val clean = name.substringAfterLast('/').substringAfterLast('\\').ifBlank { "photo.jpg" }
        val safe = clean.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val root = shareDir(context)
        pruneStaleShareDirs(root)
        val uniqueDir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        return File(uniqueDir, safe)
    }

    internal fun pruneStaleShareDirs(
        root: File,
        nowMs: Long = System.currentTimeMillis(),
        maxRetained: Int = MAX_RETAINED_SHARES,
        maxAgeMs: Long = SHARE_MAX_AGE_MS,
    ) {
        val entries = root.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        entries.forEachIndexed { index, entry ->
            val expired = (nowMs - entry.lastModified()) > maxAgeMs
            if (expired || index >= maxRetained) {
                runCatching { entry.deleteRecursively() }
            }
        }
    }

    fun readBoundedFile(
        file: File,
        maxBytes: Int = MAX_RAW_PHOTO_READ_BYTES,
    ): ByteArray? = runCatching {
        if (!file.isFile) return@runCatching null
        val len = file.length()
        if (len <= 0L || len > maxBytes.toLong()) return@runCatching null
        file.inputStream().use { stream ->
            val out = ByteArrayOutputStream(len.toInt())
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return@runCatching null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    fun storePayload(context: Context, bytes: ByteArray): PhotoPayload {
        val file = File(stagingDir(context), "${UUID.randomUUID()}.bin")
        return try {
            file.writeBytes(bytes)
            PhotoPayload.TempFile(file, bytes.size)
        } catch (_: Throwable) {
            runCatching { file.delete() }
            PhotoPayload.InMemory(bytes)
        }
    }

    fun cleanAllTempFiles(context: Context) {
        for (dirName in listOf(STAGING_DIR, CAMERA_DIR, SHARE_DIR)) {
            val dir = File(context.cacheDir, dirName)
            dir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        }
    }
}

object PhotoUriReader {
    fun readBounded(
        contentResolver: ContentResolver,
        uri: Uri,
        maxBytes: Int = MAX_RAW_PHOTO_READ_BYTES,
    ): ByteArray? = runCatching {
        contentResolver.openInputStream(uri)?.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return@runCatching null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    fun resolveDisplayName(contentResolver: ContentResolver, uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val value = cursor.getString(idx)
                        if (!value.isNullOrBlank()) return value
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "Photo"
    }
}
