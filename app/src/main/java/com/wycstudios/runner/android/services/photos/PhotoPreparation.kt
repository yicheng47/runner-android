package com.wycstudios.runner.android.services.photos

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

const val MAX_PHOTO_COUNT: Int = 8
const val MAX_PHOTO_BYTES: Int = 10 * 1_048_576
const val MAX_PHOTO_TOTAL_BYTES: Long = 32L * 1_048_576L
const val MAX_PHOTO_SIDE: Int = 16_384
const val MAX_PHOTO_PIXELS: Long = 33_554_432L
const val MAX_UPLOAD_CHUNK_BYTES: Int = 65_536
const val MAX_RAW_PHOTO_READ_BYTES: Int = 64 * 1_048_576
const val PHOTO_THUMBNAIL_MAX_SIDE: Int = 240
const val PHOTO_RESIZE_MAX_SIDE: Int = 2_560

enum class PhotoLimitKind {
    SideLimit,
    PixelLimit,
    ByteLimit,
}

enum class PhotoSourceFormat(
    val mediaType: String,
    val defaultExtension: String,
) {
    Png("image/png", "png"),
    Jpeg("image/jpeg", "jpg"),
    Webp("image/webp", "webp"),
    Heif("image/heif", "heic"),
}

enum class PhotoOutputFormat(
    val mediaType: String,
    val extension: String,
) {
    Png("image/png", "png"),
    Jpeg("image/jpeg", "jpg"),
}

data class ProbedImageHeader(
    val format: PhotoSourceFormat,
    val rawWidth: Int? = null,
    val rawHeight: Int? = null,
    val orientation: Int = 1,
    val hasAlpha: Boolean = false,
    val animated: Boolean = false,
) {
    fun orientedDimensions(): Pair<Int, Int>? {
        val w = rawWidth ?: return null
        val h = rawHeight ?: return null
        if (w <= 0 || h <= 0) return null
        return if (orientation in 5..8) h to w else w to h
    }
}

data class CodecImageInfo(
    val orientedWidth: Int,
    val orientedHeight: Int,
    val mimeType: String? = null,
    val animated: Boolean = false,
)

data class EncodedPhotoBytes(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
) {
    override fun toString(): String = "EncodedPhotoBytes(${bytes.size} bytes, ${width}x$height)"
}

interface PhotoImageCodec {
    fun inspect(bytes: ByteArray): CodecImageInfo?
    fun decodeThumbnailPng(bytes: ByteArray, maxSide: Int = PHOTO_THUMBNAIL_MAX_SIDE): ByteArray?
    fun transcode(
        bytes: ByteArray,
        outputFormat: PhotoOutputFormat,
        targetWidth: Int,
        targetHeight: Int,
        quality: Int,
        rawOrientation: Int,
    ): EncodedPhotoBytes?
}

sealed interface PhotoPayload {
    val sizeBytes: Int
    fun readRange(offset: Int, length: Int): ByteArray
    fun readAllBytes(): ByteArray
    fun delete()

    class InMemory(private val data: ByteArray) : PhotoPayload {
        override val sizeBytes: Int get() = data.size
        override fun readRange(offset: Int, length: Int): ByteArray {
            val end = (offset + length).coerceAtMost(data.size)
            return data.copyOfRange(offset, end)
        }

        override fun readAllBytes(): ByteArray = data.copyOf()
        override fun delete() = Unit
        override fun toString(): String = "PhotoPayload.InMemory(${data.size} bytes)"
    }

    class TempFile(private val file: File, override val sizeBytes: Int) : PhotoPayload {
        override fun readRange(offset: Int, length: Int): ByteArray {
            val actualLen = min(length, (sizeBytes - offset).coerceAtLeast(0))
            if (actualLen <= 0) return ByteArray(0)
            val buf = ByteArray(actualLen)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset.toLong())
                raf.readFully(buf)
            }
            return buf
        }

        override fun readAllBytes(): ByteArray = file.readBytes()
        override fun delete() {
            runCatching { file.delete() }
        }

        override fun toString(): String = "PhotoPayload.TempFile($sizeBytes bytes, [redacted])"
    }
}

data class PreparedPhoto(
    val payload: PhotoPayload,
    val mediaType: String,
    val name: String,
    val width: Int,
    val height: Int,
    val thumbnailPng: ByteArray?,
    val sourceFormat: PhotoSourceFormat,
    val originalOrientation: Int = 1,
) {
    val sizeBytes: Int get() = payload.sizeBytes
    val limit: PhotoLimitKind? get() = PhotoPreparation.checkLimit(width, height, sizeBytes)

    override fun toString(): String =
        "PreparedPhoto(size=$sizeBytes, mediaType=$mediaType, ${width}x$height, limit=$limit, [redacted])"
}

object PhotoImageProbe {
    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val HEIF_BRANDS = setOf("heic", "heix", "hevc", "hevx", "mif1")
    private val ANIMATED_HEIF_BRANDS = setOf("msf1", "hevs")

    fun probe(bytes: ByteArray): ProbedImageHeader? {
        if (bytes.size < 12) return null
        if (matchesAt(bytes, 0, PNG_MAGIC)) return probePng(bytes)
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return probeJpeg(bytes)
        }
        if (matchesAscii(bytes, 0, "RIFF") && matchesAscii(bytes, 8, "WEBP")) {
            return probeWebp(bytes)
        }
        if (matchesAscii(bytes, 4, "ftyp")) {
            return probeHeif(bytes)
        }
        return null
    }

    private fun probePng(bytes: ByteArray): ProbedImageHeader? {
        if (bytes.size < 29) return null
        if (!matchesAscii(bytes, 12, "IHDR")) return null
        val width = readU32Be(bytes, 16)
        val height = readU32Be(bytes, 20)
        if (width <= 0 || height <= 0) return null
        val colorType = bytes[25].toInt() and 0xFF
        var hasAlpha = colorType == 4 || colorType == 6
        var animated = false
        var orientation = 1
        var offset = 8
        while (offset + 12 <= bytes.size) {
            val chunkLen = readU32Be(bytes, offset)
            if (chunkLen < 0 || offset + 12L + chunkLen > bytes.size) break
            val typeOffset = offset + 4
            val dataOffset = offset + 8
            when {
                matchesAscii(bytes, typeOffset, "acTL") -> animated = true
                matchesAscii(bytes, typeOffset, "tRNS") -> hasAlpha = true
                matchesAscii(bytes, typeOffset, "eXIf") -> {
                    parseTiffOrientation(bytes, dataOffset, chunkLen)?.let { orientation = it }
                }
                matchesAscii(bytes, typeOffset, "IEND") -> break
            }
            offset += 12 + chunkLen
        }
        return ProbedImageHeader(
            format = PhotoSourceFormat.Png,
            rawWidth = width,
            rawHeight = height,
            orientation = orientation,
            hasAlpha = hasAlpha,
            animated = animated,
        )
    }

    private fun probeJpeg(bytes: ByteArray): ProbedImageHeader? {
        var width: Int? = null
        var height: Int? = null
        var orientation = 1
        var pos = 2
        while (pos + 4 <= bytes.size) {
            while (pos < bytes.size && bytes[pos] == 0xFF.toByte()) pos++
            if (pos >= bytes.size) break
            val marker = bytes[pos++].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) break
            if (marker == 0x01 || marker in 0xD0..0xD8) continue
            if (pos + 2 > bytes.size) break
            val segLen = readU16Be(bytes, pos)
            if (segLen < 2 || pos + segLen > bytes.size) break
            val payloadStart = pos + 2
            val payloadLen = segLen - 2
            when (marker) {
                0xE1 -> {
                    if (payloadLen >= 6 && matchesAscii(bytes, payloadStart, "Exif") &&
                        bytes[payloadStart + 4] == 0.toByte() && bytes[payloadStart + 5] == 0.toByte()
                    ) {
                        parseTiffOrientation(bytes, payloadStart + 6, payloadLen - 6)?.let { orientation = it }
                    }
                }
                0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> {
                    if (payloadLen >= 5) {
                        height = readU16Be(bytes, payloadStart + 1)
                        width = readU16Be(bytes, payloadStart + 3)
                    }
                }
            }
            pos += segLen
        }
        return ProbedImageHeader(
            format = PhotoSourceFormat.Jpeg,
            rawWidth = width,
            rawHeight = height,
            orientation = orientation,
            hasAlpha = false,
            animated = false,
        )
    }

    private fun probeWebp(bytes: ByteArray): ProbedImageHeader? {
        var width: Int? = null
        var height: Int? = null
        var hasAlpha = false
        var animated = false
        var orientation = 1
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkLen = readU32Le(bytes, pos + 4)
            if (chunkLen < 0 || pos + 8L + chunkLen > bytes.size) break
            val dataPos = pos + 8
            when {
                matchesAscii(bytes, pos, "VP8X") -> {
                    if (chunkLen >= 10) {
                        val flags = bytes[dataPos].toInt() and 0xFF
                        if ((flags and 0x02) != 0) animated = true
                        if ((flags and 0x10) != 0) hasAlpha = true
                        width = readU24Le(bytes, dataPos + 4) + 1
                        height = readU24Le(bytes, dataPos + 7) + 1
                    }
                }
                matchesAscii(bytes, pos, "ANIM") || matchesAscii(bytes, pos, "ANMF") -> {
                    animated = true
                }
                matchesAscii(bytes, pos, "VP8 ") -> {
                    if (chunkLen >= 10 &&
                        bytes[dataPos + 3] == 0x9D.toByte() &&
                        bytes[dataPos + 4] == 0x01.toByte() &&
                        bytes[dataPos + 5] == 0x2A.toByte()
                    ) {
                        width = readU16Le(bytes, dataPos + 6) and 0x3FFF
                        height = readU16Le(bytes, dataPos + 8) and 0x3FFF
                    }
                }
                matchesAscii(bytes, pos, "VP8L") -> {
                    if (chunkLen >= 5 && bytes[dataPos] == 0x2F.toByte()) {
                        val bits = readU32Le(bytes, dataPos + 1)
                        width = (bits and 0x3FFF) + 1
                        height = ((bits ushr 14) and 0x3FFF) + 1
                        if (((bits ushr 28) and 0x1) != 0) hasAlpha = true
                    }
                }
                matchesAscii(bytes, pos, "EXIF") -> {
                    val start = if (chunkLen >= 6 && matchesAscii(bytes, dataPos, "Exif")) dataPos + 6 else dataPos
                    val len = chunkLen - (start - dataPos)
                    parseTiffOrientation(bytes, start, len)?.let { orientation = it }
                }
            }
            val paddedLen = chunkLen + (chunkLen and 1)
            pos += 8 + paddedLen
        }
        return ProbedImageHeader(
            format = PhotoSourceFormat.Webp,
            rawWidth = width,
            rawHeight = height,
            orientation = orientation,
            hasAlpha = hasAlpha,
            animated = animated,
        )
    }

    private fun probeHeif(bytes: ByteArray): ProbedImageHeader? {
        val boxSize = readU32Be(bytes, 0)
        if (boxSize < 16 || boxSize > bytes.size) return null
        val majorBrand = String(bytes, 8, 4, Charsets.US_ASCII)
        val brands = LinkedHashSet<String>()
        brands.add(majorBrand)
        var pos = 16
        while (pos + 4 <= boxSize) {
            brands.add(String(bytes, pos, 4, Charsets.US_ASCII))
            pos += 4
        }
        val isHeif = brands.any { it in HEIF_BRANDS }
        if (!isHeif) return null
        val animated = majorBrand in ANIMATED_HEIF_BRANDS || ("msf1" in brands && "mif1" !in brands && "heic" !in brands)
        return ProbedImageHeader(
            format = PhotoSourceFormat.Heif,
            rawWidth = null,
            rawHeight = null,
            orientation = 1,
            hasAlpha = false,
            animated = animated,
        )
    }

    internal fun parseTiffOrientation(bytes: ByteArray, start: Int, length: Int): Int? {
        if (length < 8 || start < 0 || start + length > bytes.size) return null
        val littleEndian = when {
            bytes[start] == 'I'.code.toByte() && bytes[start + 1] == 'I'.code.toByte() -> true
            bytes[start] == 'M'.code.toByte() && bytes[start + 1] == 'M'.code.toByte() -> false
            else -> return null
        }
        val magic = readU16(bytes, start + 2, littleEndian)
        if (magic != 42) return null
        val ifdOffset = readU32(bytes, start + 4, littleEndian)
        if (ifdOffset < 8 || ifdOffset + 2 > length) return null
        val ifdPos = start + ifdOffset
        val entryCount = readU16(bytes, ifdPos, littleEndian)
        var entryPos = ifdPos + 2
        for (i in 0 until entryCount) {
            if (entryPos + 12 > start + length) break
            val tag = readU16(bytes, entryPos, littleEndian)
            if (tag == 0x0112) {
                val type = readU16(bytes, entryPos + 2, littleEndian)
                val count = readU32(bytes, entryPos + 4, littleEndian)
                if (type == 3 && count >= 1) {
                    val value = readU16(bytes, entryPos + 8, littleEndian)
                    if (value in 1..8) return value
                }
            }
            entryPos += 12
        }
        return null
    }

    private fun matchesAt(bytes: ByteArray, offset: Int, target: ByteArray): Boolean {
        if (offset + target.size > bytes.size) return false
        for (i in target.indices) {
            if (bytes[offset + i] != target[i]) return false
        }
        return true
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (offset + text.length > bytes.size) return false
        for (i in text.indices) {
            if (bytes[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun readU16Be(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun readU16Le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun readU16(b: ByteArray, o: Int, littleEndian: Boolean): Int =
        if (littleEndian) readU16Le(b, o) else readU16Be(b, o)

    private fun readU24Le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)

    private fun readU32Be(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun readU32Le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readU32(b: ByteArray, o: Int, littleEndian: Boolean): Int =
        if (littleEndian) readU32Le(b, o) else readU32Be(b, o)
}

object PhotoPreparation {

    fun checkLimit(width: Int, height: Int, bytes: Int): PhotoLimitKind? {
        if (max(width, height) > MAX_PHOTO_SIDE) return PhotoLimitKind.SideLimit
        if (height > 0 && width.toLong() > MAX_PHOTO_PIXELS / height.toLong()) return PhotoLimitKind.PixelLimit
        if (bytes > MAX_PHOTO_BYTES) return PhotoLimitKind.ByteLimit
        return null
    }

    fun formatSize(bytes: Long, formatBytes: (Long) -> String = { "$it bytes" }): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe < 1024L) return formatBytes(safe)
        if (safe < 1_048_576L) return String.format(Locale.US, "%.1f KiB", safe / 1024.0)
        val rounded = String.format(Locale.US, "%.1f MiB", safe / 1_048_576.0)
        if ((safe > MAX_PHOTO_BYTES && rounded == "10.0 MiB") || (safe > MAX_PHOTO_TOTAL_BYTES && rounded == "32.0 MiB")) {
            return formatBytes(safe)
        }
        return rounded
    }

    fun sanitizeStem(name: String?): String {
        val leaf = name?.trim()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            .orEmpty()
        if (leaf.isEmpty()) return "Photo"
        val dot = leaf.lastIndexOf('.')
        val stem = if (dot > 0) leaf.substring(0, dot).trim() else leaf
        return stem.ifEmpty { "Photo" }
    }

    fun scaledDimensions(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val longest = max(w, h)
        if (longest <= maxSide) return w to h
        val scale = maxSide.toDouble() / longest.toDouble()
        val targetW = (w * scale).roundToInt().coerceIn(1, maxSide)
        val targetH = (h * scale).roundToInt().coerceIn(1, maxSide)
        return targetW to targetH
    }

    fun smallerDimensions(width: Int, height: Int): Pair<Int, Int> {
        val longest = max(width, height).coerceAtLeast(1)
        val targetLongest = min(PHOTO_RESIZE_MAX_SIDE, max(1, (longest * 3) / 4))
        return scaledDimensions(width, height, targetLongest)
    }

    fun prepare(
        rawBytes: ByteArray,
        name: String?,
        codec: PhotoImageCodec,
        smaller: Boolean = false,
        payloadStore: (ByteArray) -> PhotoPayload = { PhotoPayload.InMemory(it) },
    ): PreparedPhoto? {
        if (rawBytes.isEmpty()) return null
        val header = PhotoImageProbe.probe(rawBytes) ?: return null
        if (header.animated) return null

        val codecInfo = codec.inspect(rawBytes) ?: return null
        if (codecInfo.animated) return null

        val oriented = header.orientedDimensions() ?: (codecInfo.orientedWidth to codecInfo.orientedHeight)
        val orientedWidth = oriented.first
        val orientedHeight = oriented.second
        if (orientedWidth <= 0 || orientedHeight <= 0) return null

        // Always validate decodability using a bounded thumbnail BEFORE full allocation.
        val thumbPng = codec.decodeThumbnailPng(rawBytes, PHOTO_THUMBNAIL_MAX_SIDE) ?: return null
        val stem = sanitizeStem(name)

        // Over dimension limit and user has not explicitly accepted resize: keep original untouched.
        if (!smaller && checkLimit(orientedWidth, orientedHeight, bytes = 0) != null) {
            return PreparedPhoto(
                payload = payloadStore(rawBytes),
                mediaType = header.format.mediaType,
                name = "$stem.${header.format.defaultExtension}",
                width = orientedWidth,
                height = orientedHeight,
                thumbnailPng = thumbPng,
                sourceFormat = header.format,
                originalOrientation = header.orientation,
            )
        }

        val canPreserveVerbatim = !smaller &&
            header.orientation == 1 &&
            (header.format == PhotoSourceFormat.Png || header.format == PhotoSourceFormat.Jpeg)

        if (canPreserveVerbatim) {
            val outFormat = if (header.format == PhotoSourceFormat.Png) PhotoOutputFormat.Png else PhotoOutputFormat.Jpeg
            return PreparedPhoto(
                payload = payloadStore(rawBytes),
                mediaType = outFormat.mediaType,
                name = "$stem.${outFormat.extension}",
                width = orientedWidth,
                height = orientedHeight,
                thumbnailPng = thumbPng,
                sourceFormat = header.format,
                originalOrientation = 1,
            )
        }

        val outputFormat = when {
            smaller -> PhotoOutputFormat.Jpeg
            header.format == PhotoSourceFormat.Png -> PhotoOutputFormat.Png
            header.format == PhotoSourceFormat.Webp && header.hasAlpha -> PhotoOutputFormat.Png
            else -> PhotoOutputFormat.Jpeg
        }
        val (targetW, targetH) = if (smaller) {
            smallerDimensions(orientedWidth, orientedHeight)
        } else {
            orientedWidth to orientedHeight
        }
        val quality = if (smaller) 82 else 94
        val encoded = codec.transcode(
            bytes = rawBytes,
            outputFormat = outputFormat,
            targetWidth = targetW,
            targetHeight = targetH,
            quality = quality,
            rawOrientation = header.orientation,
        ) ?: return null
        if (encoded.bytes.isEmpty() || encoded.width <= 0 || encoded.height <= 0) return null

        return PreparedPhoto(
            payload = payloadStore(encoded.bytes),
            mediaType = outputFormat.mediaType,
            name = "$stem.${outputFormat.extension}",
            width = encoded.width,
            height = encoded.height,
            thumbnailPng = thumbPng,
            sourceFormat = if (outputFormat == PhotoOutputFormat.Png) PhotoSourceFormat.Png else PhotoSourceFormat.Jpeg,
            originalOrientation = 1,
        )
    }
}
