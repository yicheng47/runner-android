package com.wycstudios.runner.android.services.photos

import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.Fingerprint
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.models.companion.AttachmentFetchRequest
import com.wycstudios.runner.android.models.companion.AttachmentFetchResult
import com.wycstudios.runner.android.models.companion.AttachmentKind
import com.wycstudios.runner.android.models.companion.AttachmentVariant
import com.wycstudios.runner.android.models.companion.ClientMessage
import com.wycstudios.runner.android.models.companion.Closed
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.CompanionErrorException
import com.wycstudios.runner.android.models.companion.CompanionJson
import com.wycstudios.runner.android.models.companion.Controller
import com.wycstudios.runner.android.models.companion.ErrorCode
import com.wycstudios.runner.android.models.companion.ErrorMessage
import com.wycstudios.runner.android.models.companion.FeedAppended
import com.wycstudios.runner.android.models.companion.FeedAttachment
import com.wycstudios.runner.android.models.companion.FeedContent
import com.wycstudios.runner.android.models.companion.FeedEntry
import com.wycstudios.runner.android.models.companion.FeedPage
import com.wycstudios.runner.android.models.companion.HostMessage
import com.wycstudios.runner.android.models.companion.Member
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionPhase
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.models.companion.POST_ATTACHMENTS_FEATURE
import com.wycstudios.runner.android.models.companion.POST_FEATURE
import com.wycstudios.runner.android.models.companion.PostRequest
import com.wycstudios.runner.android.models.companion.Resized
import com.wycstudios.runner.android.models.companion.ResultMessage
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SessionStatus
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.StatusPush
import com.wycstudios.runner.android.models.companion.TERMINAL_CHUNK_SIZE
import com.wycstudios.runner.android.models.companion.TERMINAL_PASTE_UPLOADS_FEATURE
import com.wycstudios.runner.android.models.companion.TerminalBytes
import com.wycstudios.runner.android.models.companion.TerminalPasteUploadsRequest
import com.wycstudios.runner.android.models.companion.TerminalPasteUploadsResult
import com.wycstudios.runner.android.models.companion.UPLOAD_FEATURE
import com.wycstudios.runner.android.models.companion.UploadStartRequest
import com.wycstudios.runner.android.models.companion.UploadStartResult
import com.wycstudios.runner.android.models.companion.Welcome
import com.wycstudios.runner.android.services.channel.X25519KeyPair
import com.wycstudios.runner.android.services.connection.ChannelReplacedException
import com.wycstudios.runner.android.services.connection.DirectRoute
import com.wycstudios.runner.android.services.connection.DispatchedPhotoRequest
import com.wycstudios.runner.android.services.connection.HostClient
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.services.connection.OutboundWriteStatus
import com.wycstudios.runner.android.services.connection.PhotoChannel
import com.wycstudios.runner.android.services.connection.PhotoRequestTimeoutException
import com.wycstudios.runner.android.services.connection.RouteTarget
import com.wycstudios.runner.android.services.connection.WebSocketDialRequest
import com.wycstudios.runner.android.services.connection.WebSocketDialResult
import com.wycstudios.runner.android.services.connection.WebSocketDialer
import com.wycstudios.runner.android.services.keystore.PairedHostKeys
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.stores.MissionRecipientSelection
import com.wycstudios.runner.android.stores.TerminalSessionState
import com.wycstudios.runner.android.terminal.TerminalScrollContext
import com.wycstudios.runner.android.terminal.TerminalScrollDestination
import com.wycstudios.runner.android.testsupport.FakeRunnerHost
import com.wycstudios.runner.android.ui.missions.MissionFeedRow
import com.wycstudios.runner.android.ui.missions.MissionProjector
import com.wycstudios.runner.android.ui.missions.feedPreviewDimensionsDp
import com.wycstudios.runner.android.ui.terminal.TerminalPickerRecoveryDecision
import com.wycstudios.runner.android.ui.terminal.resolveTerminalPhotoPickerRecovery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO

class PhotoAttachmentsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Pure-JVM [PhotoImageCodec] backed by `javax.imageio.ImageIO` + [PhotoImageProbe] so
     * preparation, resizing, EXIF rotation, and boundary limits run deterministically in unit tests.
     */
    private class JvmPhotoImageCodec(
        var fakeInspectOverride: ((ByteArray) -> CodecImageInfo?)? = null,
        var fakeTranscodeOverride: ((ByteArray, PhotoOutputFormat, Int, Int) -> EncodedPhotoBytes?)? = null,
        var fakeThumbResult: ByteArray? = null,
    ) : PhotoImageCodec {
        override fun inspect(bytes: ByteArray): CodecImageInfo? {
            fakeInspectOverride?.invoke(bytes)?.let { return it }
            val header = PhotoImageProbe.probe(bytes) ?: return null
            val dims = header.orientedDimensions()
            if (dims != null) {
                return CodecImageInfo(
                    orientedWidth = dims.first,
                    orientedHeight = dims.second,
                    mimeType = header.format.mediaType,
                    animated = header.animated,
                )
            }
            val img = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
            return CodecImageInfo(
                orientedWidth = img.width,
                orientedHeight = img.height,
                mimeType = header.format.mediaType,
                animated = header.animated,
            )
        }

        override fun decodeThumbnailPng(bytes: ByteArray, maxSide: Int): ByteArray? {
            fakeThumbResult?.let { return it }
            val header = PhotoImageProbe.probe(bytes)
            val src = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
            val oriented = applyOrientation(src, header?.orientation ?: 1)
            val (tw, th) = PhotoPreparation.scaledDimensions(oriented.width, oriented.height, maxSide)
            return encodeBuffered(oriented, tw, th, PhotoOutputFormat.Png)?.bytes
        }

        override fun transcode(
            bytes: ByteArray,
            outputFormat: PhotoOutputFormat,
            targetWidth: Int,
            targetHeight: Int,
            quality: Int,
            rawOrientation: Int,
        ): EncodedPhotoBytes? {
            fakeTranscodeOverride?.invoke(bytes, outputFormat, targetWidth, targetHeight)?.let { return it }
            val src = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
            val oriented = applyOrientation(src, rawOrientation)
            return encodeBuffered(oriented, targetWidth, targetHeight, outputFormat)
        }

        private fun encodeBuffered(
            oriented: BufferedImage,
            tw: Int,
            th: Int,
            outputFormat: PhotoOutputFormat,
        ): EncodedPhotoBytes? {
            val imgType = if (outputFormat == PhotoOutputFormat.Png) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
            val out = BufferedImage(tw, th, imgType)
            val g: Graphics2D = out.createGraphics()
            g.drawImage(oriented, 0, 0, tw, th, null)
            g.dispose()
            val baos = ByteArrayOutputStream()
            val fmt = if (outputFormat == PhotoOutputFormat.Png) "png" else "jpg"
            if (!ImageIO.write(out, fmt, baos)) return null
            return EncodedPhotoBytes(bytes = baos.toByteArray(), width = tw, height = th)
        }

        private fun applyOrientation(src: BufferedImage, orientation: Int): BufferedImage {
            if (orientation == 1) return src
            val swap = orientation in 5..8
            val w = if (swap) src.height else src.width
            val h = if (swap) src.width else src.height
            val dst = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            for (y in 0 until src.height) {
                for (x in 0 until src.width) {
                    val rgb = src.getRGB(x, y)
                    val (nx, ny) = when (orientation) {
                        6 -> (src.height - 1 - y) to x
                        8 -> y to (src.width - 1 - x)
                        3 -> (src.width - 1 - x) to (src.height - 1 - y)
                        else -> x to y
                    }
                    dst.setRGB(nx, ny, rgb)
                }
            }
            return dst
        }
    }

    private fun makePng(width: Int, height: Int, alpha: Boolean = false): ByteArray {
        val type = if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
        val img = BufferedImage(width, height, type)
        val g = img.createGraphics()
        g.color = if (alpha) Color(10, 200, 120, 180) else Color(10, 200, 120)
        g.fillRect(0, 0, width, height)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "png", out)
        return out.toByteArray()
    }

    private fun makeJpeg(width: Int, height: Int, exifOrientation: Int? = null): ByteArray {
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = Color(220, 80, 40)
        g.fillRect(0, 0, width, height)
        g.dispose()
        val out = ByteArrayOutputStream()
        ImageIO.write(img, "jpg", out)
        val raw = out.toByteArray()
        if (exifOrientation == null) return raw
        val exifPayload = ByteBuffer.allocate(6 + 8 + 2 + 12 + 4).order(ByteOrder.BIG_ENDIAN).apply {
            put("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            put('M'.code.toByte())
            put('M'.code.toByte())
            putShort(42)
            putInt(8)
            putShort(1)
            putShort(0x0112)
            putShort(3)
            putInt(1)
            putShort(exifOrientation.toShort())
            putShort(0)
            putInt(0)
        }.array()
        val app1 = ByteArrayOutputStream()
        app1.write(0xFF)
        app1.write(0xD8)
        app1.write(0xFF)
        app1.write(0xE1)
        val segLen = exifPayload.size + 2
        app1.write((segLen ushr 8) and 0xFF)
        app1.write(segLen and 0xFF)
        app1.write(exifPayload)
        app1.write(raw, 2, raw.size - 2)
        return app1.toByteArray()
    }

    private fun makeApngBytes(width: Int, height: Int): ByteArray {
        val base = makePng(width, height)
        val out = ByteArrayOutputStream()
        out.write(base, 0, 33)
        out.write(byteArrayOf(0, 0, 0, 8, 'a'.code.toByte(), 'c'.code.toByte(), 'T'.code.toByte(), 'L'.code.toByte()))
        out.write(ByteArray(12))
        out.write(base, 33, base.size - 33)
        return out.toByteArray()
    }

    private fun makeWebpHeader(width: Int, height: Int, animated: Boolean, alpha: Boolean): ByteArray {
        val flags = (if (animated) 0x02 else 0) or (if (alpha) 0x10 else 0)
        val wMinus1 = width - 1
        val hMinus1 = height - 1
        val vp8xPayload = byteArrayOf(
            flags.toByte(), 0, 0, 0,
            (wMinus1 and 0xFF).toByte(), ((wMinus1 ushr 8) and 0xFF).toByte(), ((wMinus1 ushr 16) and 0xFF).toByte(),
            (hMinus1 and 0xFF).toByte(), ((hMinus1 ushr 8) and 0xFF).toByte(), ((hMinus1 ushr 16) and 0xFF).toByte(),
        )
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        val riffSize = 4 + 8 + vp8xPayload.size
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(riffSize).array())
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write("VP8X".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(vp8xPayload.size).array())
        out.write(vp8xPayload)
        return out.toByteArray()
    }

    private fun makeHeifHeader(brand: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(24).array())
        out.write("ftyp".toByteArray(Charsets.US_ASCII))
        out.write(brand.toByteArray(Charsets.US_ASCII))
        out.write(ByteArray(4))
        out.write("mif1".toByteArray(Charsets.US_ASCII))
        out.write(brand.toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    private class ScriptedPhotoChannel(
        private val handler: suspend (
            connectionId: Long,
            message: ClientMessage,
            written: CompletableDeferred<OutboundWriteStatus>,
            response: CompletableDeferred<Result<JsonElement>>,
        ) -> Unit,
    ) : PhotoChannel {
        private val nextId = AtomicInteger(1)
        val sent = CopyOnWriteArrayList<Pair<Long, ClientMessage>>()

        override fun submitPhoto(
            connectionId: Long,
            timeoutMs: Long?,
            shouldDispatch: (() -> Boolean)?,
            build: (Long) -> ClientMessage,
        ): DispatchedPhotoRequest {
            val id = nextId.getAndIncrement().toLong()
            val msg = build(id)
            val written = CompletableDeferred<OutboundWriteStatus>()
            val response = CompletableDeferred<Result<JsonElement>>()
            if (shouldDispatch != null && !shouldDispatch()) {
                written.complete(OutboundWriteStatus.Cancelled)
                response.complete(Result.failure(ChannelReplacedException("Rejected before dispatch")))
                return DispatchedPhotoRequest(written, response)
            }
            sent.add(connectionId to msg)
            CoroutineScope(Dispatchers.Default).launch {
                handler(connectionId, msg, written, response)
            }
            return DispatchedPhotoRequest(written, response)
        }
    }

    private fun pairKeysFor(host: FakeRunnerHost): PairedHostKeys {
        val clientPair = X25519KeyPair.generate()
        host.allowedClientKeys.add(Fingerprint.encodeKey(clientPair.publicKeyCopy()))
        return PairedHostKeys.fromRaw(
            fingerprint = host.fingerprint,
            clientPrivateKey = clientPair.privateKeyCopy(),
            hostPublicKey = host.hostKeyPair.publicKeyCopy(),
            pairedAt = "2026-12-30T00:00:00Z",
        )
    }

    private suspend fun connectHost(
        scope: CoroutineScope,
        host: FakeRunnerHost,
        photoRequestTimeoutMs: Long = HostClient.DEFAULT_PHOTO_REQUEST_TIMEOUT_MS,
    ): Pair<HostClient, HostStore> {
        val keys = pairKeysFor(host)
        val dialer = object : WebSocketDialer {
            override suspend fun connect(request: WebSocketDialRequest): WebSocketDialResult =
                WebSocketDialResult.Connected(host.acceptConnection(scope))
        }
        val client = HostClient(
            fingerprint = host.fingerprint,
            dialer = dialer,
            parentScope = scope,
            photoRequestTimeoutMs = photoRequestTimeoutMs,
        )
        val store = HostStore(
            fingerprint = host.fingerprint,
            scope = scope,
            photoCodec = JvmPhotoImageCodec(),
            feedImageValidator = { it.isNotEmpty() },
        )
        store.bindClient(client)
        client.connect(
            routes = listOf(RouteTarget.Direct(RouteKind.Lan, DirectEndpoint("127.0.0.1", 41920))),
            keys = keys,
        ).getOrThrow()
        withTimeout(5_000L) {
            store.connectionState.first { it is HostConnectionState.Connected }
            store.connectionGeneration.first { it != 0L }
        }
        return client to store
    }

    @Test
    fun preparationPreservesUprightFormatsNormalizesRotatedAndStaticWebpHeifAndRejectsUnsupported() {
        val codec = JvmPhotoImageCodec()

        // 1. Upright PNG preserved byte-for-byte.
        val png = makePng(64, 48, alpha = true)
        val prepPng = PhotoPreparation.prepare(png, "diagram.png", codec)
        assertNotNull(prepPng)
        assertEquals("image/png", prepPng!!.mediaType)
        assertEquals(64, prepPng.width)
        assertEquals(48, prepPng.height)
        assertArrayEquals(png, prepPng.payload.readAllBytes())
        assertNull(prepPng.limit)

        // 2. Upright JPEG preserved byte-for-byte.
        val jpg = makeJpeg(80, 40)
        val prepJpg = PhotoPreparation.prepare(jpg, "photo.jpeg", codec)
        assertNotNull(prepJpg)
        assertEquals("image/jpeg", prepJpg!!.mediaType)
        assertEquals(80, prepJpg.width)
        assertEquals(40, prepJpg.height)
        assertArrayEquals(jpg, prepJpg.payload.readAllBytes())

        // 3. Rotated JPEG (orientation 6: 90° CW) normalized upright with swapped dimensions.
        val rotated = makeJpeg(80, 40, exifOrientation = 6)
        val prepRot = PhotoPreparation.prepare(rotated, "camera.jpg", codec)
        assertNotNull(prepRot)
        assertEquals("image/jpeg", prepRot!!.mediaType)
        assertEquals(40, prepRot.width)
        assertEquals(80, prepRot.height)
        assertFalse(rotated.contentEquals(prepRot.payload.readAllBytes()))

        // 4. Static WebP (opaque -> JPEG, alpha -> PNG) and static HEIF -> normalized via codec.
        val webpOpaque = makeWebpHeader(300, 200, animated = false, alpha = false)
        val webpAlpha = makeWebpHeader(300, 200, animated = false, alpha = true)
        val heic = makeHeifHeader("heic")
        val mockNormalizeCodec = JvmPhotoImageCodec(
            fakeInspectOverride = { bytes ->
                when {
                    bytes.contentEquals(webpOpaque) -> CodecImageInfo(300, 200, "image/webp", animated = false)
                    bytes.contentEquals(webpAlpha) -> CodecImageInfo(300, 200, "image/webp", animated = false)
                    bytes.contentEquals(heic) -> CodecImageInfo(400, 300, "image/heif", animated = false)
                    else -> null
                }
            },
            fakeTranscodeOverride = { _, fmt, tw, th ->
                val outBytes = if (fmt == PhotoOutputFormat.Png) makePng(tw, th, alpha = true) else makeJpeg(tw, th)
                EncodedPhotoBytes(outBytes, tw, th)
            },
            fakeThumbResult = makePng(32, 32),
        )
        val prepWebpOpaque = PhotoPreparation.prepare(webpOpaque, "pic.webp", mockNormalizeCodec)
        assertEquals("image/jpeg", prepWebpOpaque?.mediaType)
        assertEquals("pic.jpg", prepWebpOpaque?.name)
        val prepWebpAlpha = PhotoPreparation.prepare(webpAlpha, "sticker.webp", mockNormalizeCodec)
        assertEquals("image/png", prepWebpAlpha?.mediaType)
        assertEquals("sticker.png", prepWebpAlpha?.name)
        val prepHeic = PhotoPreparation.prepare(heic, "IMG_001.HEIC", mockNormalizeCodec)
        assertEquals("image/jpeg", prepHeic?.mediaType)
        assertEquals("IMG_001.jpg", prepHeic?.name)

        // 5. Reject animated GIF, APNG, animated WebP, animated HEIF (msf1), TIFF, and garbage.
        assertNull(PhotoPreparation.prepare("GIF89a123456".toByteArray(), "anim.gif", codec))
        assertNull(PhotoPreparation.prepare(makeApngBytes(32, 32), "anim.png", codec))
        assertNull(PhotoPreparation.prepare(makeWebpHeader(100, 100, animated = true, alpha = false), "anim.webp", mockNormalizeCodec))
        assertNull(PhotoPreparation.prepare(makeHeifHeader("msf1"), "anim.heif", mockNormalizeCodec))
        assertNull(PhotoPreparation.prepare(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0, 0, 0, 8), "scan.tiff", codec))
        assertNull(PhotoPreparation.prepare("not an image".toByteArray(), "bad.bin", codec))
    }

    @Test
    fun exactLimitBoundariesFormatSizeAndExplicitResizeChoiceWithoutAlteringOriginals() = runBlocking {
        // Exact inclusive boundary checks.
        assertNull(PhotoPreparation.checkLimit(MAX_PHOTO_SIDE, 1, MAX_PHOTO_BYTES))
        assertEquals(PhotoLimitKind.SideLimit, PhotoPreparation.checkLimit(MAX_PHOTO_SIDE + 1, 1, 1024))
        assertNull(PhotoPreparation.checkLimit(8_192, 4_096, MAX_PHOTO_BYTES)) // 33,554,432 px exact
        assertEquals(PhotoLimitKind.PixelLimit, PhotoPreparation.checkLimit(8_192, 4_097, 1024))
        assertNull(PhotoPreparation.checkLimit(1_000, 1_000, MAX_PHOTO_BYTES)) // 10,485,760 exact
        assertEquals(PhotoLimitKind.ByteLimit, PhotoPreparation.checkLimit(1_000, 1_000, MAX_PHOTO_BYTES + 1))

        // Exact byte formatting distinguishes 10 MiB from 10 MiB + 1 byte and 32 MiB from 32 MiB + 1 byte.
        val exact10 = PhotoPreparation.formatSize(MAX_PHOTO_BYTES.toLong()) { "$it bytes" }
        val over10 = PhotoPreparation.formatSize(MAX_PHOTO_BYTES.toLong() + 1L) { "$it bytes" }
        assertEquals("10.0 MiB", exact10)
        assertEquals("10485761 bytes", over10)
        assertNotEquals(exact10, over10)
        val exact32 = PhotoPreparation.formatSize(MAX_PHOTO_TOTAL_BYTES) { "$it bytes" }
        val over32 = PhotoPreparation.formatSize(MAX_PHOTO_TOTAL_BYTES + 1L) { "$it bytes" }
        assertEquals("32.0 MiB", exact32)
        assertEquals("33554433 bytes", over32)

        // 48 MP image keeps original untouched with PixelLimit until user explicitly taps "Use smaller copy".
        val bigRaw = makeJpeg(100, 75)
        var failResize = false
        val resizedBytes = makeJpeg(64, 48)
        val codec = JvmPhotoImageCodec(
            fakeInspectOverride = { bytes ->
                if (bytes.contentEquals(bigRaw)) CodecImageInfo(8_000, 6_000, "image/jpeg", animated = false) else null
            },
            fakeTranscodeOverride = { _, _, tw, th ->
                if (failResize) null else EncodedPhotoBytes(resizedBytes, tw, th)
            },
            fakeThumbResult = makePng(24, 18),
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Use fake header dims via WebP header so orientedDimensions() reports 8000x6000.
            val bigWebp = makeWebpHeader(8_000, 6_000, animated = false, alpha = false)
            val webpCodec = JvmPhotoImageCodec(
                fakeInspectOverride = { bytes ->
                    if (bytes.contentEquals(bigWebp)) CodecImageInfo(8_000, 6_000, "image/webp", animated = false) else null
                },
                fakeTranscodeOverride = { _, _, tw, th ->
                    if (failResize) null else EncodedPhotoBytes(resizedBytes, tw, th)
                },
                fakeThumbResult = makePng(24, 18),
            )
            val draft = PhotoDraftController(scope = scope, codec = webpCodec, prepDispatcher = Dispatchers.Default)
            draft.add(listOf(PhotoInput("48mp.webp") { bigWebp }))
            withTimeout(3_000L) {
                draft.state.first { it.items.size == 1 && !it.preparing }
            }
            val initial = draft.state.value.items.single()
            assertEquals(PhotoLimitKind.PixelLimit, initial.photo?.limit)
            assertEquals(8_000, initial.photo?.width)
            assertEquals(6_000, initial.photo?.height)
            assertArrayEquals(bigWebp, initial.photo?.payload?.readAllBytes())
            assertFalse(draft.state.value.ready)

            // If resize fails, original stays intact and notice explains failure.
            failResize = true
            draft.shrink(initial.id)
            withTimeout(3_000L) {
                draft.state.first { !it.preparing && it.notice == PhotoDraftNotice.ResizeFailed }
            }
            assertArrayEquals(bigWebp, draft.state.value.items.single().photo?.payload?.readAllBytes())
            assertEquals(PhotoLimitKind.PixelLimit, draft.state.value.items.single().photo?.limit)

            // Explicit resize succeeds -> 2560 x 1920, ready = true.
            failResize = false
            draft.shrink(initial.id)
            withTimeout(3_000L) {
                draft.state.first { it.ready }
            }
            val shrunk = draft.state.value.items.single().photo!!
            assertEquals(PHOTO_RESIZE_MAX_SIDE, shrunk.width)
            assertEquals(1920, shrunk.height)
            assertNull(shrunk.limit)
            assertArrayEquals(resizedBytes, shrunk.payload.readAllBytes())

            // Total 32 MiB cap + 8-photo count cap.
            val overTotalDraft = PhotoDraftState(
                items = List(4) { idx ->
                    PhotoDraftItem(
                        photo = PreparedPhoto(
                            payload = PhotoPayload.TempFile(
                                file = java.io.File(tempFolder.root, "dummy-$idx.jpg"),
                                sizeBytes = if (idx == 3) 8 * 1_048_576 + 1 else 8 * 1_048_576,
                            ),
                            mediaType = "image/jpeg",
                            name = "p$idx.jpg",
                            width = 1000,
                            height = 1000,
                            thumbnailPng = byteArrayOf(1),
                            sourceFormat = PhotoSourceFormat.Jpeg,
                        ),
                        preparing = false,
                    )
                },
            )
            assertTrue(overTotalDraft.overTotal)
            assertFalse(overTotalDraft.ready)
            assertEquals(MAX_PHOTO_TOTAL_BYTES + 1L, overTotalDraft.totalBytes)

            val small = makePng(16, 16)
            val countDraft = PhotoDraftController(scope = scope, codec = codec)
            countDraft.add(List(MAX_PHOTO_COUNT) { idx -> PhotoInput("p$idx.png") { small } })
            withTimeout(3_000L) { countDraft.state.first { it.items.size == MAX_PHOTO_COUNT && it.ready } }
            countDraft.add(listOf(PhotoInput("ninth.png") { small }))
            assertEquals(MAX_PHOTO_COUNT, countDraft.state.value.items.size)
            assertEquals(PhotoDraftNotice.MaxCountExceeded, countDraft.state.value.notice)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun outOfOrderPreparationPreservesSelectionOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val firstGate = CompletableDeferred<Unit>()
            val img1 = makePng(20, 20)
            val img2 = makePng(30, 30)
            val draft = PhotoDraftController(scope = scope, codec = JvmPhotoImageCodec())
            draft.add(
                listOf(
                    PhotoInput("first.png") { firstGate.await(); img1 },
                    PhotoInput("second.png") { img2 },
                ),
            )
            withTimeout(3_000L) {
                draft.state.first { it.items.size == 2 && it.items[0].preparing && !it.items[1].preparing }
            }
            firstGate.complete(Unit)
            withTimeout(3_000L) {
                draft.state.first { it.ready }
            }
            assertEquals(listOf("first.png", "second.png"), draft.state.value.items.map { it.photo?.name })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun chunkingCancellationFailureCleanupAndUnconfirmedRecoveryMatchLifecycleContract() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val payloadA = makePng(120, 120)
            val payloadB = makePng(100, 100)
            val codec = JvmPhotoImageCodec()

            // 1. Sequential chunking capped at min(chunkSize, 65_536) and NO Input/Return ever sent.
            val draft = PhotoDraftController(scope = scope, codec = codec)
            draft.add(listOf(PhotoInput("a.png") { payloadA }, PhotoInput("b.png") { payloadB }))
            withTimeout(3_000L) { draft.state.first { it.ready } }

            val uploadCounter = AtomicInteger(0)
            val chunkOffsets = CopyOnWriteArrayList<Pair<String, Long>>()
            val channel = ScriptedPhotoChannel { _, msg, written, response ->
                written.complete(OutboundWriteStatus.Written)
                when (msg) {
                    is ClientMessage.UploadStart -> {
                        val uid = "up-${uploadCounter.incrementAndGet()}"
                        response.complete(
                            Result.success(CompanionJson.encodeToJsonElement(UploadStartResult(uid, 200L))),
                        )
                    }
                    is ClientMessage.UploadChunk -> {
                        chunkOffsets.add(msg.request.uploadId to msg.request.offset)
                        assertTrue(msg.request.data.bytes.size <= 200)
                        response.complete(Result.success(JsonNull))
                    }
                    is ClientMessage.TerminalPasteUploads -> {
                        assertEquals(listOf("up-1", "up-2"), msg.request.uploads)
                        response.complete(
                            Result.success(CompanionJson.encodeToJsonElement(TerminalPasteUploadsResult(2))),
                        )
                    }
                    else -> response.complete(Result.success(JsonNull))
                }
            }
            val res = draft.deliver(
                channel = channel,
                connectionId = 7L,
                terminalSession = "s-1",
                eligible = { true },
                buildFinal = { reqId, ids ->
                    ClientMessage.TerminalPasteUploads(TerminalPasteUploadsRequest(reqId, "s-1", ids))
                },
                validateFinal = { el ->
                    CompanionJson.decodeFromJsonElement(TerminalPasteUploadsResult.serializer(), el).count == 2
                },
            )
            assertEquals(PhotoDeliveryResult.Confirmed(2), res)
            assertTrue(draft.state.value.items.isEmpty())
            assertTrue("Terminal photo paste must never emit Input/Return", channel.sent.none { it.second is ClientMessage.Input })
            assertTrue(chunkOffsets.any { it.first == "up-1" && it.second == 0L })
            assertTrue(chunkOffsets.any { it.first == "up-2" && it.second == 0L })

            // 2. Failure on item 2 cancels item 1's uploadId on original channel and skips final delivery.
            val draftFail = PhotoDraftController(scope = scope, codec = codec)
            draftFail.add(listOf(PhotoInput("a.png") { payloadA }, PhotoInput("b.png") { payloadB }))
            withTimeout(3_000L) { draftFail.state.first { it.ready } }
            val startCount = AtomicInteger(0)
            val failCancelDone = CompletableDeferred<String>()
            val failChannel = ScriptedPhotoChannel { _, msg, written, response ->
                written.complete(OutboundWriteStatus.Written)
                when (msg) {
                    is ClientMessage.UploadStart -> {
                        if (startCount.incrementAndGet() == 1) {
                            response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("up-a", 65_536L))))
                        } else {
                            response.complete(
                                Result.failure(
                                    CompanionErrorException(
                                        ErrorMessage(id = msg.request.id, code = ErrorCode.BadRequest, message = "Upload rejected"),
                                    ),
                                ),
                            )
                        }
                    }
                    is ClientMessage.UploadChunk -> response.complete(Result.success(JsonNull))
                    is ClientMessage.UploadCancel -> {
                        failCancelDone.complete(msg.request.uploadId)
                        response.complete(Result.success(JsonNull))
                    }
                    else -> response.complete(Result.success(JsonNull))
                }
            }
            val failRes = draftFail.deliver(
                channel = failChannel,
                connectionId = 9L,
                terminalSession = null,
                eligible = { true },
                buildFinal = { reqId, ids -> ClientMessage.Post(PostRequest(reqId, "m-1", emptyList(), "", ids)) },
                validateFinal = { true },
            )
            assertTrue(failRes is PhotoDeliveryResult.Failed)
            assertEquals(
                listOf("up-a"),
                failChannel.sent.mapNotNull { (it.second as? ClientMessage.UploadCancel)?.request?.uploadId },
            )
            assertEquals("up-a", withTimeout(3_000L) { failCancelDone.await() })
            assertTrue(failChannel.sent.none { it.second is ClientMessage.Post })
            assertEquals(2, draftFail.state.value.items.size)
            assertEquals(PhotoDraftFailure.HostRejected("Upload rejected"), draftFail.state.value.failure)

            // 3. Cancel during in-flight uploadStart still cancels late uploadId reply and never sends chunks/final.
            val draftCancel = PhotoDraftController(scope = scope, codec = codec)
            draftCancel.add(listOf(PhotoInput("a.png") { payloadA }))
            withTimeout(3_000L) { draftCancel.state.first { it.ready } }
            val startDispatched = CompletableDeferred<Unit>()
            val releaseStartReply = CompletableDeferred<Unit>()
            val lateCancelReceived = CompletableDeferred<String>()
            val cancelChannel = ScriptedPhotoChannel { _, msg, written, response ->
                written.complete(OutboundWriteStatus.Written)
                when (msg) {
                    is ClientMessage.UploadStart -> {
                        startDispatched.complete(Unit)
                        releaseStartReply.await()
                        response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("up-late", 65_536L))))
                    }
                    is ClientMessage.UploadCancel -> {
                        lateCancelReceived.complete(msg.request.uploadId)
                        response.complete(Result.success(JsonNull))
                    }
                    else -> response.complete(Result.success(JsonNull))
                }
            }
            val deliverJob = async {
                draftCancel.deliver(
                    channel = cancelChannel,
                    connectionId = 11L,
                    terminalSession = "s-1",
                    eligible = { true },
                    buildFinal = { reqId, ids ->
                        ClientMessage.TerminalPasteUploads(TerminalPasteUploadsRequest(reqId, "s-1", ids))
                    },
                    validateFinal = { true },
                )
            }
            withTimeout(3_000L) { startDispatched.await() }
            draftCancel.cancel(interrupted = false)
            releaseStartReply.complete(Unit)
            assertEquals(PhotoDeliveryResult.Cancelled, deliverJob.await())
            assertEquals("up-late", withTimeout(3_000L) { lateCancelReceived.await() })
            assertTrue(cancelChannel.sent.none { it.second is ClientMessage.UploadChunk })
            assertTrue(cancelChannel.sent.none { it.second is ClientMessage.TerminalPasteUploads })

            // 4. Missing reply after final message written -> Unconfirmed (no auto-replay); requires checkedDestination().
            val draftUncertain = PhotoDraftController(scope = scope, codec = codec)
            draftUncertain.add(listOf(PhotoInput("a.png") { payloadA }))
            withTimeout(3_000L) { draftUncertain.state.first { it.ready } }
            val uncertainChannel = ScriptedPhotoChannel { _, msg, written, response ->
                written.complete(OutboundWriteStatus.Written)
                when (msg) {
                    is ClientMessage.UploadStart ->
                        response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("up-u1", 65_536L))))
                    is ClientMessage.UploadChunk -> response.complete(Result.success(JsonNull))
                    is ClientMessage.Post -> response.complete(Result.failure(PhotoRequestTimeoutException()))
                    else -> response.complete(Result.success(JsonNull))
                }
            }
            val uncRes = draftUncertain.deliver(
                channel = uncertainChannel,
                connectionId = 12L,
                terminalSession = null,
                eligible = { true },
                buildFinal = { reqId, ids -> ClientMessage.Post(PostRequest(reqId, "m-1", emptyList(), "hi", ids)) },
                validateFinal = { true },
            )
            assertEquals(PhotoDeliveryResult.Unconfirmed, uncRes)
            assertTrue(draftUncertain.state.value.unconfirmed)
            assertFalse(draftUncertain.state.value.ready)
            draftUncertain.checkedDestination()
            assertFalse(draftUncertain.state.value.unconfirmed)
            assertTrue(draftUncertain.state.value.ready)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hostClientEnforcesLiveCapabilitiesGenerationAndPhotoTimeout() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // 1. Legacy host (no upload / postAttachments / terminalPasteUploads): rejected BEFORE socket write.
            val legacyHost = FakeRunnerHost(
                welcome = Welcome(1, "OldHost", "0.22.0", "macos", features = listOf("answer", "post", "ping")),
            )
            val (legacyClient, legacyStore) = connectHost(scope, legacyHost)
            val legacyGen = legacyStore.connectionGeneration.value
            val startRejected = legacyClient.submitPhoto(legacyGen) { id ->
                ClientMessage.UploadStart(UploadStartRequest(id, "a.png", 10L))
            }
            assertEquals(OutboundWriteStatus.Cancelled, startRejected.written.await())
            assertTrue(startRejected.response.await().isFailure)
            assertTrue(
                "Unsupported uploadStart must never hit wire",
                legacyHost.receivedClientMessages.none { it is ClientMessage.UploadStart },
            )
            val fetchRejected = legacyClient.submitPhoto(legacyGen) { id ->
                ClientMessage.AttachmentFetch(
                    AttachmentFetchRequest(id, "m-1", "e-1", 0, AttachmentVariant.Thumbnail, 0, 65_536),
                )
            }
            assertEquals(OutboundWriteStatus.Cancelled, fetchRejected.written.await())
            assertTrue(fetchRejected.response.await().isFailure)
            legacyClient.disconnect()

            // 2. Terminal-only host allows upload + terminalPasteUploads, rejects post with uploads & attachmentFetch.
            val termOnlyHost = FakeRunnerHost(
                welcome = Welcome(
                    1,
                    "TermHost",
                    "0.23.0",
                    "macos",
                    features = listOf("post", UPLOAD_FEATURE, TERMINAL_PASTE_UPLOADS_FEATURE),
                ),
            )
            val (termClient, termStore) = connectHost(scope, termOnlyHost)
            val termGen = termStore.connectionGeneration.value
            val postWithUpload = termClient.submitPhoto(termGen) { id ->
                ClientMessage.Post(PostRequest(id, "m-1", emptyList(), "", listOf("u-1")))
            }
            assertEquals(OutboundWriteStatus.Cancelled, postWithUpload.written.await())
            assertTrue(postWithUpload.response.await().isFailure)
            assertTrue(termOnlyHost.receivedClientMessages.none { it is ClientMessage.Post })

            // 3. Stale channel generation fails immediately before wire write with ChannelReplacedException.
            val staleDispatch = termClient.submitPhoto(termGen + 99L) { id ->
                ClientMessage.UploadStart(UploadStartRequest(id, "a.png", 10L))
            }
            assertEquals(OutboundWriteStatus.Cancelled, staleDispatch.written.await())
            val staleErr = staleDispatch.response.await().exceptionOrNull()
            assertTrue("Expected ChannelReplacedException, got $staleErr", staleErr is ChannelReplacedException)
            termClient.disconnect()

            // 4. Hung photo request times out via PhotoRequestTimeoutException.
            val hungHost = FakeRunnerHost(
                welcome = Welcome(1, "SlowHost", "0.23.0", "macos", features = listOf("post", UPLOAD_FEATURE, POST_ATTACHMENTS_FEATURE)),
                onClientMessage = { msg, _ ->
                    if (msg is ClientMessage.UploadStart) {
                        // Deliberately never reply so photo timeout fires.
                    }
                },
            )
            val (hungClient, hungStore) = connectHost(scope, hungHost, photoRequestTimeoutMs = 150L)
            val hungGen = hungStore.connectionGeneration.value
            val hungReq = hungClient.submitPhoto(hungGen) { id ->
                ClientMessage.UploadStart(UploadStartRequest(id, "a.png", 10L))
            }
            assertEquals(OutboundWriteStatus.Written, hungReq.written.await())
            val timeoutErr = withTimeout(3_000L) { hungReq.response.await().exceptionOrNull() }
            assertTrue("Expected PhotoRequestTimeoutException, got $timeoutErr", timeoutErr is PhotoRequestTimeoutException)
            hungClient.disconnect()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun terminalInputPauseDraftSendAndHostStoreUploadCancellationLifecycle() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val host = FakeRunnerHost(
                welcome = Welcome(
                    1,
                    "Studio",
                    "0.23.0",
                    "macos",
                    features = listOf("answer", POST_FEATURE, UPLOAD_FEATURE, TERMINAL_PASTE_UPLOADS_FEATURE, POST_ATTACHMENTS_FEATURE),
                ),
            )
            val (client, store) = connectHost(scope, host)

            // 1. Attach & grant control, then verify TerminalController.inputPaused drops send() and enqueueScroll() without buffering.
            val controller = store.openTerminal("s-agent")
            store.attachTerminal("s-agent", 80, 24).getOrThrow()
            host.activeServerSessions.single().sendMessage(
                HostMessage.ResizedPush(Resized("s-agent", 1L, 80, 24, 10, 20, Controller.You)),
            )
            withTimeout(3_000L) {
                store.terminals.first { it["s-agent"]?.controller == Controller.You }
            }
            assertTrue(controller.interactive)
            controller.inputPaused = true
            controller.send("\r".toByteArray())
            controller.send("hello".toByteArray())
            controller.enqueueScroll(
                context = TerminalScrollContext(
                    destination = TerminalScrollDestination.AlternateCursorKeys,
                    interactive = true,
                    cols = 80,
                    rows = 24,
                    cellWidth = 10,
                    cellHeight = 20,
                    alternateScreen = true,
                    alternateScroll = true,
                    mouseModeMask = 0,
                    resetGeneration = 0L,
                    lockedCol = 1f,
                    lockedRow = 1f,
                ),
                up = true,
                steps = 5,
            )
            delay(50L)
            controller.inputPaused = false
            delay(50L)
            assertTrue(
                "Paused terminal must never buffer or emit input",
                host.receivedClientMessages.none { it is ClientMessage.Input },
            )

            // 2. Draft send returns failure without clearing when host rejects, and succeeds when accepted.
            host.onClientMessage = { msg, reply ->
                if (msg is ClientMessage.Input) {
                    reply(HostMessage.Error(ErrorMessage(id = msg.request.id, code = ErrorCode.BadRequest, message = "Read-only")))
                } else {
                    msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            assertTrue(controller.sendDraftAndAwait("blocked line\r".toByteArray(), "blocked line").isFailure)

            host.onClientMessage = { msg, reply ->
                msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
            }
            assertTrue(controller.sendDraftAndAwait("accepted line\r".toByteArray(), "accepted line").isSuccess)

            // 3. HostStore reconciles unavailable mission recipients without silently dropping them.
            val overview1 = Overview(
                projects = emptyList(),
                tabs = emptyList(),
                missions = listOf(
                    Mission(
                        id = "m-1",
                        title = "Test",
                        crew = "trio",
                        state = MissionState.Running,
                        pinned = false,
                        members = listOf(
                            Member("coder", "s-coder-1", lead = false),
                            Member("reviewer", "s-rev-1", lead = false),
                        ),
                        asks = emptyList(),
                        shells = emptyList(),
                        phase = MissionPhase.Working,
                    ),
                ),
                sessions = mapOf(
                    "s-coder-1" to Session(kind = SessionKind.Agent, title = "Coder", runtime = "codex", status = SessionStatus(status = Status.Working, unread = false)),
                    "s-rev-1" to Session(kind = SessionKind.Agent, title = "Reviewer", runtime = "claude", status = SessionStatus(status = Status.Idle, unread = false)),
                    "s-agent" to Session(kind = SessionKind.Agent, title = "Agent", runtime = "codex", status = SessionStatus(status = Status.Idle, unread = false)),
                ),
            )
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview ->
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(overview1))))
                    else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            store.refreshOverview().getOrThrow()

            store.updateMissionDraftSelections(
                "m-1",
                "Please inspect",
                listOf(
                    MissionRecipientSelection("coder", "s-coder-1"),
                    MissionRecipientSelection("reviewer", "s-rev-1"),
                ),
            )
            assertFalse(store.missionDrafts.value["m-1"]!!.hasUnavailableRecipient)

            val overview2 = overview1.copy(
                missions = listOf(
                    overview1.missions.single().copy(
                        members = listOf(
                            Member("coder", "s-coder-2", lead = false),
                            Member("reviewer", "s-rev-1", lead = false),
                        ),
                    ),
                ),
            )
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview ->
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(overview2))))
                    else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            store.refreshOverview().getOrThrow()
            val afterReconcile = store.missionDrafts.value["m-1"]!!
            assertEquals(listOf("coder", "reviewer"), afterReconcile.recipients)
            assertEquals(setOf("coder"), afterReconcile.unavailableRecipients)
            assertTrue(afterReconcile.hasUnavailableRecipient)

            // 4. Control loss interrupts active terminal photo upload while keeping selection for recovery.
            val uploadHeld = CompletableDeferred<Unit>()
            val uploadStarted = CompletableDeferred<Unit>()
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.UploadStart -> {
                        uploadStarted.complete(Unit)
                        val session = host.activeServerSessions.single()
                        scope.launch {
                            uploadHeld.await()
                            session.sendMessage(
                                HostMessage.Result(
                                    ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(UploadStartResult("u-ctrl", 65_536L))),
                                ),
                            )
                        }
                    }
                    else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            val termDraft = store.terminalPhotoDraft("s-agent")
            termDraft.add(listOf(PhotoInput("shot.png") { makePng(32, 32) }))
            withTimeout(3_000L) { termDraft.state.first { it.ready } }
            val pasteJob = async {
                store.pasteTerminalPhotos("s-agent", store.connectionGeneration.value) { true }
            }
            withTimeout(3_000L) { uploadStarted.await() }
            host.activeServerSessions.single().sendMessage(
                HostMessage.ResizedPush(Resized("s-agent", 1L, 80, 24, 10, 20, Controller.Desktop)),
            )
            uploadHeld.complete(Unit)
            val pasteRes = withTimeout(3_000L) { pasteJob.await() }
            assertEquals(PhotoDeliveryResult.Cancelled, pasteRes)
            assertEquals(PhotoDraftFailure.Interrupted, termDraft.state.value.failure)
            assertEquals(1, termDraft.state.value.items.size)

            host.activeServerSessions.single().sendMessage(
                HostMessage.Status(StatusPush("s-agent", SessionStatus(status = Status.NeedsYou, unread = false))),
            )
            host.activeServerSessions.single().sendMessage(
                HostMessage.ClosedPush(Closed("s-agent", ClosedReason.Exited)),
            )

            // 5. Feed pagination & live feedAppended preserve photo-only rows and deduplicate by entry ID.
            val photoEntry = FeedEntry(
                id = "ev-photo-1",
                ts = "2026-12-30T03:00:00Z",
                from = "human",
                to = listOf("coder"),
                content = FeedContent.Message(
                    text = "",
                    attachmentCount = 1,
                    attachments = listOf(FeedAttachment(0, AttachmentKind.Image, "cap.png", 1024, "image/png", 800, 600)),
                ),
            )
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Feed -> reply(
                        HostMessage.Result(
                            ResultMessage(
                                msg.request.id,
                                CompanionJson.encodeToJsonElement(FeedPage(entries = listOf(photoEntry), before = null)),
                            ),
                        ),
                    )
                    else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            store.loadFeedPage("m-1").getOrThrow()
            host.activeServerSessions.single().sendMessage(
                HostMessage.Feed(FeedAppended("m-1", listOf(photoEntry))),
            )
            delay(100L)
            val projected = MissionProjector.projectFeed(null, store.feeds.value["m-1"])
            val msgRows = projected.rows.filterIsInstance<MissionFeedRow.MessageRow>()
            assertEquals(1, msgRows.size)
            assertEquals("ev-photo-1", msgRows.single().entryId)
            assertEquals(1, msgRows.single().imageAttachments.size)

            // 6. HostStore.retire() clears feedImageStore cache and increments epoch.
            val epochBeforeRetire = store.feedImageStore.epoch.value
            store.retire()
            assertEquals(epochBeforeRetire + 1L, store.feedImageStore.epoch.value)
            assertEquals(0, store.feedImageStore.cachedSize())

            client.disconnect()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun attachmentChunkBufferValidationFeedImageStoreConcurrencyLruAndClearEpoch() = runBlocking {
        // 1. AttachmentChunkBuffer rejects malformed replies and assembles valid multi-chunk streams.
        val good = AttachmentChunkBuffer()
        good.append(AttachmentFetchResult(totalBytes = 10, offset = 0, data = TerminalBytes(byteArrayOf(1, 2, 3, 4)), eof = false))
        good.append(AttachmentFetchResult(totalBytes = 10, offset = 4, data = TerminalBytes(byteArrayOf(5, 6, 7, 8, 9, 10)), eof = true))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), good.toByteArray())

        fun assertRejects(block: AttachmentChunkBuffer.() -> Unit) {
            var threw = false
            try {
                AttachmentChunkBuffer().block()
            } catch (_: InvalidAttachmentChunkException) {
                threw = true
            }
            assertTrue("Expected InvalidAttachmentChunkException", threw)
        }
        assertRejects { append(AttachmentFetchResult(0, 0, TerminalBytes(byteArrayOf(1)), true)) }
        assertRejects { append(AttachmentFetchResult(MAX_PHOTO_BYTES.toLong() + 1, 0, TerminalBytes(byteArrayOf(1)), false)) }
        assertRejects {
            append(AttachmentFetchResult(10, 0, TerminalBytes(byteArrayOf(1, 2)), false))
            append(AttachmentFetchResult(12, 2, TerminalBytes(byteArrayOf(3, 4)), false))
        }
        assertRejects { append(AttachmentFetchResult(10, 2, TerminalBytes(byteArrayOf(1, 2)), false)) }
        assertRejects { append(AttachmentFetchResult(10, 0, TerminalBytes(ByteArray(0)), false)) }
        assertRejects { append(AttachmentFetchResult(100_000, 0, TerminalBytes(ByteArray(MAX_UPLOAD_CHUNK_BYTES + 1)), false)) }
        assertRejects { append(AttachmentFetchResult(4, 0, TerminalBytes(byteArrayOf(1, 2, 3, 4, 5)), true)) }
        assertRejects { append(AttachmentFetchResult(4, 0, TerminalBytes(byteArrayOf(1, 2)), true)) }
        assertRejects { append(AttachmentFetchResult(4, 0, TerminalBytes(byteArrayOf(1, 2, 3, 4)), false)) }

        // 2. FeedImageStore: max 3 concurrent thumbnails, original bypasses queue, LRU eviction, clear() epoch blocks late writes.
        val store = FeedImageStore(
            validateImageBytes = { it.isNotEmpty() },
            maxEntries = 3,
            maxTotalBytes = 1024,
            maxConcurrentThumbnails = 3,
            decodeDispatcher = Dispatchers.Default,
        )
        val inFlightThumbs = AtomicInteger(0)
        val peakThumbs = AtomicInteger(0)
        val releaseThumbs = CompletableDeferred<Unit>()
        val threeActive = CompletableDeferred<Unit>()
        val originalServedWhileBlocked = CompletableDeferred<Unit>()

        val channel = ScriptedPhotoChannel { _, msg, written, response ->
            written.complete(OutboundWriteStatus.Written)
            val fetch = (msg as ClientMessage.AttachmentFetch).request
            if (fetch.variant == AttachmentVariant.Thumbnail) {
                val active = inFlightThumbs.incrementAndGet()
                peakThumbs.accumulateAndGet(active, ::maxOf)
                if (active == 3) threeActive.complete(Unit)
                releaseThumbs.await()
                inFlightThumbs.decrementAndGet()
            } else {
                originalServedWhileBlocked.complete(Unit)
            }
            val data = ByteArray(16) { fetch.index.toByte() }
            response.complete(
                Result.success(
                    CompanionJson.encodeToJsonElement(
                        AttachmentFetchResult(totalBytes = 16, offset = 0, data = TerminalBytes(data), eof = true),
                    ),
                ),
            )
        }

        val thumbJobs = (0 until 5).map { idx ->
            async {
                store.load(FeedImageKey("fp-1", "m-1", "e-1", idx, AttachmentVariant.Thumbnail), channel, 1L)
            }
        }
        withTimeout(3_000L) { threeActive.await() }
        delay(50L)
        assertEquals("Thumbnail fetches must cap at 3 concurrent", 3, peakThumbs.get())

        val origBytes = withTimeout(2_000L) {
            store.load(FeedImageKey("fp-1", "m-1", "e-1", 99, AttachmentVariant.Original), channel, 1L)
        }
        assertTrue(originalServedWhileBlocked.isCompleted)
        assertEquals(16, origBytes.size)

        releaseThumbs.complete(Unit)
        thumbJobs.forEach { it.await() }
        assertTrue("LRU must stay bounded at maxEntries=3", store.cachedSize() <= 3)

        val epochBefore = store.epoch.value
        val lateStarted = CompletableDeferred<Unit>()
        val lateRelease = CompletableDeferred<Unit>()
        val lateChannel = ScriptedPhotoChannel { _, _, written, response ->
            written.complete(OutboundWriteStatus.Written)
            lateStarted.complete(Unit)
            lateRelease.await()
            response.complete(
                Result.success(
                    CompanionJson.encodeToJsonElement(
                        AttachmentFetchResult(totalBytes = 8, offset = 0, data = TerminalBytes(ByteArray(8)), eof = true),
                    ),
                ),
            )
        }
        val lateKey = FeedImageKey("fp-1", "m-1", "e-late", 0, AttachmentVariant.Original)
        val lateJob = async {
            runCatching { store.load(lateKey, lateChannel, 1L) }
        }
        withTimeout(2_000L) { lateStarted.await() }
        store.clear()
        assertEquals(epochBefore + 1L, store.epoch.value)
        assertEquals(0, store.cachedSize())
        lateRelease.complete(Unit)
        assertTrue(lateJob.await().isFailure)
        assertNull("Late write after clear() must never repopulate cache", store.cached(lateKey))

        // Stable preview dimensions helper.
        assertEquals(156 to 156, feedPreviewDimensionsDp(FeedAttachment(0, AttachmentKind.Image)))
        val (lw, lh) = feedPreviewDimensionsDp(FeedAttachment(0, AttachmentKind.Image, width = 1600, height = 900))
        assertEquals(240, lw)
        assertTrue(lh in 104..180)
        val (pw, ph) = feedPreviewDimensionsDp(FeedAttachment(0, AttachmentKind.Image, width = 900, height = 1600))
        assertEquals(180, ph)
        assertTrue(pw in 96..120)
    }

    @Test
    fun leadingAtSelectionPreservesRecipientAcrossConcurrentTextSyncAndSendsRecipientOnWire() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val overview = Overview(
                projects = emptyList(),
                tabs = emptyList(),
                missions = listOf(
                    Mission(
                        id = "m-1",
                        title = "Test",
                        crew = "trio",
                        state = MissionState.Running,
                        pinned = false,
                        members = listOf(Member("coder", "s-coder", lead = false)),
                        asks = emptyList(),
                        shells = emptyList(),
                        phase = MissionPhase.Working,
                    ),
                ),
                sessions = mapOf(
                    "s-coder" to Session(kind = SessionKind.Agent, title = "Coder", runtime = "codex", status = SessionStatus(status = Status.Working, unread = false)),
                ),
            )
            val posted = CompletableDeferred<PostRequest>()
            val host = FakeRunnerHost(
                welcome = Welcome(1, "Studio", "0.23.0", "macos", features = listOf(POST_FEATURE, UPLOAD_FEATURE, POST_ATTACHMENTS_FEATURE)),
                onClientMessage = { msg, reply ->
                    when (msg) {
                        is ClientMessage.Overview ->
                            reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(overview))))
                        is ClientMessage.UploadStart ->
                            reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(UploadStartResult("u-at-1", 65_536L)))))
                        is ClientMessage.Post -> {
                            posted.complete(msg.request)
                            reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                        }
                        else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                    }
                },
            )
            val (client, store) = connectHost(scope, host)
            store.refreshOverview().getOrThrow()

            // Simulate "@coder, caption" -> tap coder -> concurrent text collector writes stripped text.
            store.updateMissionDraftText("m-1", "@coder, caption")
            val stripped = MissionProjector.stripLeadingAtToken("@coder, caption")
            assertEquals("caption", stripped)
            store.updateMissionDraftSelections("m-1", stripped, listOf(MissionRecipientSelection("coder", "s-coder")))
            // Simulate racing text update immediately after selection.
            store.updateMissionDraftText("m-1", stripped)

            val saved = store.missionDrafts.value["m-1"]!!
            assertEquals(listOf("coder"), saved.recipients)
            assertEquals("caption", saved.text)

            val draft = store.missionPhotoDraft("m-1")
            draft.add(listOf(PhotoInput("shot.png") { makePng(24, 24) }))
            withTimeout(3_000L) { draft.state.first { it.ready } }

            val delivery = store.startPostMissionPhotos(
                missionId = "m-1",
                submittedText = saved.text,
                submittedSelections = saved.selectedRecipients,
                generation = store.connectionGeneration.value,
            )
            assertEquals(PhotoDeliveryResult.Confirmed(1), withTimeout(3_000L) { delivery.await() })
            val wirePost = withTimeout(3_000L) { posted.await() }
            assertEquals(listOf("coder"), wirePost.to)
            assertEquals("caption", wirePost.text)
            assertEquals(listOf("u-at-1"), wirePost.uploads)
            assertNull("Confirmed photo post must clear Mission draft in retained store", store.missionDrafts.value["m-1"])
            client.disconnect()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retainedDeliverySurvivesObserverCancellationAndCancelRetryDoesNotClobberNewBatch() = runBlocking {
        val retainedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val codec = JvmPhotoImageCodec()
            val payload = makePng(32, 32)

            // 1. Observer coroutine cancels mid-staging AND mid-final reply; retained delivery still confirms & runs onConfirmed.
            val draft = PhotoDraftController(scope = retainedScope, codec = codec)
            draft.add(listOf(PhotoInput("a.png") { payload }))
            withTimeout(3_000L) { draft.state.first { it.ready } }

            val uploadGate = CompletableDeferred<Unit>()
            val finalGate = CompletableDeferred<Unit>()
            val uploadArrived = CompletableDeferred<Unit>()
            val finalArrived = CompletableDeferred<Unit>()
            val confirmedCallbackCount = AtomicInteger(0)

            val channel = ScriptedPhotoChannel { _, msg, written, response ->
                written.complete(OutboundWriteStatus.Written)
                when (msg) {
                    is ClientMessage.UploadStart -> {
                        uploadArrived.complete(Unit)
                        uploadGate.await()
                        response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("u-ret", 65_536L))))
                    }
                    is ClientMessage.UploadChunk -> response.complete(Result.success(JsonNull))
                    is ClientMessage.Post -> {
                        finalArrived.complete(Unit)
                        finalGate.await()
                        response.complete(Result.success(JsonNull))
                    }
                    else -> response.complete(Result.success(JsonNull))
                }
            }

            val ephemeralUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val deferred = draft.startDelivery(
                channel = channel,
                connectionId = 1L,
                eligible = { true },
                buildFinal = { reqId, ids -> ClientMessage.Post(PostRequest(reqId, "m-1", emptyList(), "", ids)) },
                validateFinal = { true },
                onConfirmed = { confirmedCallbackCount.incrementAndGet() },
            )
            val observerAttached = CompletableDeferred<Unit>()
            val uiObserverJob = ephemeralUiScope.launch {
                observerAttached.complete(Unit)
                deferred.await()
            }
            val uiStateCollector = ephemeralUiScope.launch {
                draft.state.collect { }
            }
            withTimeout(3_000L) {
                observerAttached.await()
                uploadArrived.await()
            }
            // Cancel ephemeral UI scope while staging is still in progress (simulates Activity recreation).
            ephemeralUiScope.cancel()
            uiObserverJob.join()
            uiStateCollector.join()
            assertTrue(uiObserverJob.isCancelled)
            uploadGate.complete(Unit)
            withTimeout(3_000L) { finalArrived.await() }
            // Recreate a second UI observer during confirming and cancel it too before the host replies.
            val secondUiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val secondAttached = CompletableDeferred<Unit>()
            val secondObserver = secondUiScope.launch {
                secondAttached.complete(Unit)
                deferred.await()
            }
            withTimeout(3_000L) { secondAttached.await() }
            secondUiScope.cancel()
            secondObserver.join()
            assertTrue(secondObserver.isCancelled)
            finalGate.complete(Unit)
            assertEquals(PhotoDeliveryResult.Confirmed(1), withTimeout(3_000L) { deferred.await() })
            assertEquals(1, confirmedCallbackCount.get())
            assertEquals(PhotoDeliveryResult.Confirmed(1), draft.state.value.lastCompletion?.result)

            // 2. Immediate Cancel -> Retry while old batch worker completes late must NOT clobber the new batch.
            val retryDraft = PhotoDraftController(scope = retainedScope, codec = codec)
            retryDraft.add(listOf(PhotoInput("b.png") { payload }))
            withTimeout(3_000L) { retryDraft.state.first { it.ready } }

            val attempt = AtomicInteger(0)
            val firstStarted = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val releaseSecond = CompletableDeferred<Unit>()
            val retryChannel = ScriptedPhotoChannel { _, msg, written, response ->
                written.complete(OutboundWriteStatus.Written)
                when (msg) {
                    is ClientMessage.UploadStart -> {
                        val n = attempt.incrementAndGet()
                        if (n == 1) {
                            firstStarted.complete(Unit)
                            releaseFirst.await()
                            response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("u-old", 65_536L))))
                        } else {
                            secondStarted.complete(Unit)
                            releaseSecond.await()
                            response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("u-new", 65_536L))))
                        }
                    }
                    is ClientMessage.UploadChunk -> response.complete(Result.success(JsonNull))
                    is ClientMessage.Post -> response.complete(Result.success(JsonNull))
                    else -> response.complete(Result.success(JsonNull))
                }
            }
            val oldDelivery = retryDraft.startDelivery(
                channel = retryChannel,
                connectionId = 2L,
                eligible = { true },
                buildFinal = { reqId, ids -> ClientMessage.Post(PostRequest(reqId, "m-1", emptyList(), "", ids)) },
                validateFinal = { true },
            )
            withTimeout(3_000L) { firstStarted.await() }
            retryDraft.cancel(interrupted = false)
            // Start Retry IMMEDIATELY before the old batch finishes unwinding.
            val newDelivery = retryDraft.startDelivery(
                channel = retryChannel,
                connectionId = 2L,
                eligible = { true },
                buildFinal = { reqId, ids -> ClientMessage.Post(PostRequest(reqId, "m-1", emptyList(), "", ids)) },
                validateFinal = { true },
            )
            withTimeout(3_000L) { secondStarted.await() }
            // Now let the old batch finish late; new batch progress MUST stay intact!
            releaseFirst.complete(Unit)
            assertEquals(PhotoDeliveryResult.Cancelled, withTimeout(3_000L) { oldDelivery.await() })
            assertTrue("New Retry batch must remain locked/in-progress", retryDraft.state.value.locked)
            assertNull("Old batch must not set failure on new batch", retryDraft.state.value.failure)
            releaseSecond.complete(Unit)
            assertEquals(PhotoDeliveryResult.Confirmed(1), withTimeout(3_000L) { newDelivery.await() })

            // 3. Invalidation during confirming BEFORE final wire write cancels staged IDs and yields Cancelled/Interrupted, NOT Unconfirmed.
            val confirmDraft = PhotoDraftController(scope = retainedScope, codec = codec)
            confirmDraft.add(listOf(PhotoInput("c.png") { payload }))
            withTimeout(3_000L) { confirmDraft.state.first { it.ready } }

            val finalGateEntered = CompletableDeferred<Unit>()
            val allowFinalDispatchCheck = CompletableDeferred<Unit>()
            val cancelledStaged = CopyOnWriteArrayList<String>()
            val confirmCancelDone = CompletableDeferred<String>()
            val confirmChannel = object : PhotoChannel {
                private val nextId = AtomicInteger(1)
                override fun submitPhoto(
                    connectionId: Long,
                    timeoutMs: Long?,
                    shouldDispatch: (() -> Boolean)?,
                    build: (Long) -> ClientMessage,
                ): DispatchedPhotoRequest {
                    val id = nextId.getAndIncrement().toLong()
                    val msg = build(id)
                    if (msg is ClientMessage.UploadCancel) {
                        cancelledStaged.add(msg.request.uploadId)
                    }
                    val written = CompletableDeferred<OutboundWriteStatus>()
                    val response = CompletableDeferred<Result<JsonElement>>()
                    retainedScope.launch {
                        when (msg) {
                            is ClientMessage.UploadStart -> {
                                written.complete(OutboundWriteStatus.Written)
                                response.complete(Result.success(CompanionJson.encodeToJsonElement(UploadStartResult("u-conf", 65_536L))))
                            }
                            is ClientMessage.UploadChunk -> {
                                written.complete(OutboundWriteStatus.Written)
                                response.complete(Result.success(JsonNull))
                            }
                            is ClientMessage.Post -> {
                                finalGateEntered.complete(Unit)
                                allowFinalDispatchCheck.await()
                                if (shouldDispatch?.invoke() == false) {
                                    written.complete(OutboundWriteStatus.Cancelled)
                                    response.complete(Result.failure(ChannelReplacedException("Cancelled before wire write")))
                                } else {
                                    written.complete(OutboundWriteStatus.Written)
                                    response.complete(Result.success(JsonNull))
                                }
                            }
                            is ClientMessage.UploadCancel -> {
                                confirmCancelDone.complete(msg.request.uploadId)
                                written.complete(OutboundWriteStatus.Written)
                                response.complete(Result.success(JsonNull))
                            }
                            else -> {
                                written.complete(OutboundWriteStatus.Written)
                                response.complete(Result.success(JsonNull))
                            }
                        }
                    }
                    return DispatchedPhotoRequest(written, response)
                }
            }
            val confJob = confirmDraft.startDelivery(
                channel = confirmChannel,
                connectionId = 3L,
                eligible = { true },
                buildFinal = { reqId, ids -> ClientMessage.Post(PostRequest(reqId, "m-1", emptyList(), "", ids)) },
                validateFinal = { true },
            )
            withTimeout(3_000L) { finalGateEntered.await() }
            assertTrue(confirmDraft.state.value.confirming)
            confirmDraft.cancel(interrupted = true)
            allowFinalDispatchCheck.complete(Unit)
            assertEquals(PhotoDeliveryResult.Cancelled, withTimeout(3_000L) { confJob.await() })
            assertFalse("Pre-write cancellation must NOT set unconfirmed", confirmDraft.state.value.unconfirmed)
            assertEquals(PhotoDraftFailure.Interrupted, confirmDraft.state.value.failure)
            assertEquals(listOf("u-conf"), cancelledStaged)
            assertEquals("u-conf", withTimeout(3_000L) { confirmCancelDone.await() })
        } finally {
            retainedScope.cancel()
        }
    }

    @Test
    fun queuedDraftBlockedOnNeedsYouWhileAnswerKeyPassesAndPriorMultiChunkInputCompletesBeforePhotoPaste() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val overview = Overview(
                projects = emptyList(),
                tabs = emptyList(),
                missions = emptyList(),
                sessions = mapOf(
                    "s-agent" to Session(kind = SessionKind.Agent, title = "Agent", runtime = "codex", status = SessionStatus(status = Status.Idle, unread = false)),
                ),
            )
            val firstInputReceived = CompletableDeferred<Unit>()
            val releaseFirstInput = CompletableDeferred<Unit>()
            val sentInputs = CopyOnWriteArrayList<String>()
            val eventsOrder = CopyOnWriteArrayList<String>()

            val host = FakeRunnerHost(
                welcome = Welcome(1, "Studio", "0.23.0", "macos", features = listOf("answer", POST_FEATURE, UPLOAD_FEATURE, TERMINAL_PASTE_UPLOADS_FEATURE)),
            )
            host.onClientMessage = { msg, reply ->
                when (msg) {
                    is ClientMessage.Overview ->
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(overview))))
                    is ClientMessage.Input -> {
                        val text = msg.request.data.bytes.toString(Charsets.UTF_8)
                        sentInputs.add(text)
                        eventsOrder.add("input:${text.length}")
                        if (sentInputs.size == 1) {
                            firstInputReceived.complete(Unit)
                            val session = host.activeServerSessions.single()
                            scope.launch {
                                releaseFirstInput.await()
                                session.sendMessage(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                            }
                        } else {
                            reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                        }
                    }
                    is ClientMessage.UploadStart -> {
                        eventsOrder.add("uploadStart")
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(UploadStartResult("u-ord", 65_536L)))))
                    }
                    is ClientMessage.UploadChunk -> reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                    is ClientMessage.TerminalPasteUploads -> {
                        eventsOrder.add("terminalPasteUploads")
                        reply(HostMessage.Result(ResultMessage(msg.request.id, CompanionJson.encodeToJsonElement(TerminalPasteUploadsResult(1)))))
                    }
                    else -> msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            val (client, store) = connectHost(scope, host)
            store.refreshOverview().getOrThrow()
            val controller = store.openTerminal("s-agent")
            store.attachTerminal("s-agent", 80, 24).getOrThrow()
            host.activeServerSessions.single().sendMessage(
                HostMessage.ResizedPush(Resized("s-agent", 1L, 80, 24, 10, 20, Controller.You)),
            )
            withTimeout(3_000L) { store.terminals.first { it["s-agent"]?.controller == Controller.You } }

            // 1. Multi-chunk prior input (> 32 KiB) must NOT be truncated when inputPaused turns true
            //    and photo paste must wait for it to drain before starting upload/paste!
            val largeText = "A".repeat(TERMINAL_CHUNK_SIZE + 500)
            controller.send(largeText.toByteArray(Charsets.UTF_8))
            withTimeout(3_000L) { firstInputReceived.await() }

            val termDraft = store.terminalPhotoDraft("s-agent")
            termDraft.add(listOf(PhotoInput("shot.png") { makePng(20, 20) }))
            withTimeout(3_000L) { termDraft.state.first { it.ready } }

            // Pause terminal and kick off photo paste while chunk 1 is still awaiting host ack.
            controller.inputPaused = true
            val pasteJob = store.startPasteTerminalPhotos("s-agent", store.connectionGeneration.value)
            delay(60L)
            assertFalse("uploadStart must wait for prior discrete paste to drain", "uploadStart" in eventsOrder)

            releaseFirstInput.complete(Unit)
            assertEquals(PhotoDeliveryResult.Confirmed(1), withTimeout(3_000L) { pasteJob.await() })
            controller.inputPaused = false

            assertEquals(2, sentInputs.size)
            assertEquals(largeText, sentInputs[0] + sentInputs[1])
            assertEquals(listOf("input:$TERMINAL_CHUNK_SIZE", "input:500", "uploadStart", "terminalPasteUploads"), eventsOrder)

            // 2. Queued Draft behind a delayed-ack send is blocked if NeedsYou arrives before dispatch,
            //    while a plain answer key still dispatches cleanly during NeedsYou!
            val blockerArrived = CompletableDeferred<Unit>()
            val releaseBlocker = CompletableDeferred<Unit>()
            val phase2Inputs = CopyOnWriteArrayList<String>()
            host.onClientMessage = { msg, reply ->
                if (msg is ClientMessage.Input) {
                    val s = msg.request.data.bytes.toString(Charsets.UTF_8)
                    phase2Inputs.add(s)
                    if (s == "first") {
                        blockerArrived.complete(Unit)
                        val session = host.activeServerSessions.single()
                        scope.launch {
                            releaseBlocker.await()
                            session.sendMessage(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                        }
                    } else {
                        reply(HostMessage.Result(ResultMessage(msg.request.id, JsonNull)))
                    }
                } else {
                    msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            controller.send("first".toByteArray())
            withTimeout(3_000L) { blockerArrived.await() }

            val queuedDraft = async { controller.sendDraftAndAwait("blocked draft\r".toByteArray(), "blocked draft") }
            delay(40L)
            // NeedsYou arrives while Draft is still queued behind "first".
            host.activeServerSessions.single().sendMessage(
                HostMessage.Status(StatusPush("s-agent", SessionStatus(status = Status.NeedsYou, unread = false))),
            )
            withTimeout(3_000L) {
                store.overview.first { it?.sessions?.get("s-agent")?.status?.status == Status.NeedsYou }
            }
            releaseBlocker.complete(Unit)
            assertTrue("Queued Draft must fail once NeedsYou arrives", withTimeout(3_000L) { queuedDraft.await() }.isFailure)
            assertFalse("Queued Draft must never reach host during NeedsYou", phase2Inputs.any { it.contains("blocked draft") })

            // Plain answer key (non-draft) MUST still dispatch during NeedsYou!
            controller.send("\r".toByteArray())
            withTimeout(3_000L) {
                while ("\r" !in phase2Inputs) delay(10L)
            }
            assertTrue("\r" in phase2Inputs)

            // 3. A Draft that WAS dispatched before NeedsYou arrived, where the host receives Input,
            //    pushes NeedsYou, and THEN acknowledges Input success, MUST still clear the submitted Draft text!
            host.activeServerSessions.single().sendMessage(
                HostMessage.Status(StatusPush("s-agent", SessionStatus(status = Status.Idle, unread = false))),
            )
            withTimeout(3_000L) {
                store.overview.first { it?.sessions?.get("s-agent")?.status?.status == Status.Idle }
            }
            val draftText = "submit before prompt"
            store.updateDraft("s-agent", draftText)
            val draftReceivedByHost = CompletableDeferred<Long>()
            host.onClientMessage = { msg, reply ->
                if (msg is ClientMessage.Input) {
                    draftReceivedByHost.complete(msg.request.id)
                } else {
                    msg.requestId()?.let { reply(HostMessage.Result(ResultMessage(it, JsonNull))) }
                }
            }
            val ackDraftJob = async { controller.sendDraftAndAwait("$draftText\r".toByteArray(), draftText) }
            val inputReqId = withTimeout(3_000L) { draftReceivedByHost.await() }
            // Host pushes NeedsYou BEFORE acknowledging the Draft's Input.
            host.activeServerSessions.single().sendMessage(
                HostMessage.Status(StatusPush("s-agent", SessionStatus(status = Status.NeedsYou, unread = false))),
            )
            withTimeout(3_000L) {
                store.overview.first { it?.sessions?.get("s-agent")?.status?.status == Status.NeedsYou }
            }
            host.activeServerSessions.single().sendMessage(
                HostMessage.Result(ResultMessage(inputReqId, JsonNull)),
            )
            assertTrue(withTimeout(3_000L) { ackDraftJob.await() }.isSuccess)
            assertEquals(
                "Submitted Draft text must clear even when NeedsYou arrived between host receipt and ack",
                "",
                store.terminals.value["s-agent"]?.draftText.orEmpty(),
            )
            client.disconnect()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun terminalPickerRecoveryHandlesDetachedAttachedNoneDelayedSnapshotCompetingOwnerAndLiveYou() {
        val fullFeatures = setOf(UPLOAD_FEATURE, TERMINAL_PASTE_UPLOADS_FEATURE)
        val connected = HostConnectionState.Connected(
            route = RouteKind.Lan,
            welcome = Welcome(1, "Studio", "0.23.0", "macos", features = fullFeatures.toList()),
        )
        fun decide(
            connection: HostConnectionState = connected,
            gen: Long = 5L,
            term: TerminalSessionState? = TerminalSessionState("s-1", attached = true, controller = Controller.You),
            sessionPresent: Boolean = true,
            overlay: Boolean = false,
            error: String? = null,
            answering: Boolean = false,
            features: Set<String> = fullFeatures,
            canDispatch: Boolean = false,
        ) = resolveTerminalPhotoPickerRecovery(
            connection = connection,
            connectionGeneration = gen,
            hasKnownCapabilities = true,
            activeFeatures = features,
            liveFeatures = if (connection is HostConnectionState.Connected) features else emptySet(),
            terminalState = term,
            sessionPresent = sessionPresent,
            overlayPresent = overlay,
            controllerDisposed = false,
            controllerError = error,
            busy = false,
            isAnsweringPrompt = answering,
            draftLockedOrUnconfirmed = false,
            canDispatchPhotoPaste = canDispatch,
        )

        // Transient foreground recovery sequence: Disconnected -> Connecting -> detached -> attached/None -> snapshotInProgress -> You.
        assertEquals(
            TerminalPickerRecoveryDecision.WaitForRecovery,
            decide(connection = HostConnectionState.Disconnected, gen = 0L, term = TerminalSessionState("s-1", attached = false)),
        )
        assertEquals(
            TerminalPickerRecoveryDecision.WaitForRecovery,
            decide(connection = HostConnectionState.Connecting, gen = 0L, term = TerminalSessionState("s-1", attached = false)),
        )
        assertEquals(
            TerminalPickerRecoveryDecision.WaitForRecovery,
            decide(term = TerminalSessionState("s-1", attached = false, controller = Controller.None)),
        )
        assertEquals(
            TerminalPickerRecoveryDecision.WaitForRecovery,
            decide(term = TerminalSessionState("s-1", attached = true, controller = Controller.None)),
        )
        assertEquals(
            TerminalPickerRecoveryDecision.WaitForRecovery,
            decide(term = TerminalSessionState("s-1", attached = true, controller = Controller.You, snapshotInProgress = true)),
        )
        // Settled live Controller.You with snapshot complete -> AcceptNow.
        assertEquals(
            TerminalPickerRecoveryDecision.AcceptNow,
            decide(
                term = TerminalSessionState("s-1", attached = true, controller = Controller.You, snapshotInProgress = false),
                canDispatch = true,
            ),
        )
        // Confirmed competing owner (Desktop or Browser), NeedsYou, closed/ended, error, or unsupported -> Reject immediately.
        assertEquals(
            TerminalPickerRecoveryDecision.Reject,
            decide(term = TerminalSessionState("s-1", attached = true, controller = Controller.Desktop)),
        )
        assertEquals(
            TerminalPickerRecoveryDecision.Reject,
            decide(term = TerminalSessionState("s-1", attached = true, controller = Controller.Browser("Chrome"))),
        )
        assertEquals(TerminalPickerRecoveryDecision.Reject, decide(answering = true))
        assertEquals(TerminalPickerRecoveryDecision.Reject, decide(overlay = true))
        assertEquals(TerminalPickerRecoveryDecision.Reject, decide(error = "Attach failed"))
        assertEquals(TerminalPickerRecoveryDecision.Reject, decide(features = setOf(POST_FEATURE)))
    }

    @Test
    fun preparationBoundsConcurrencyCleansRejectedInputsAndShareFilesUseUniquePaths() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // 1. Bounded preparation concurrency (cap = 2 across 8 items) + guaranteed cleanup on rejection/removal.
            val activePrep = AtomicInteger(0)
            val peakPrep = AtomicInteger(0)
            val sample = makePng(16, 16)
            val cleanupCount = AtomicInteger(0)
            val allCleanupsDone = CompletableDeferred<Unit>()
            val draft = PhotoDraftController(
                scope = scope,
                codec = JvmPhotoImageCodec(),
                maxConcurrentPreparations = 2,
            )
            draft.add(
                List(MAX_PHOTO_COUNT) { idx ->
                    PhotoInput(
                        name = "p$idx.png",
                        cleanup = {
                            if (cleanupCount.incrementAndGet() == MAX_PHOTO_COUNT) {
                                allCleanupsDone.complete(Unit)
                            }
                        },
                    ) {
                        val cur = activePrep.incrementAndGet()
                        peakPrep.accumulateAndGet(cur, ::maxOf)
                        delay(25L)
                        activePrep.decrementAndGet()
                        sample
                    }
                },
            )
            withTimeout(5_000L) {
                draft.state.first { it.ready }
                allCleanupsDone.await()
            }
            assertTrue("Expected peak prep concurrency <= 2, got ${peakPrep.get()}", peakPrep.get() <= 2)
            assertEquals(MAX_PHOTO_COUNT, cleanupCount.get())

            // Oversized return rejected as a whole still invokes cleanup for every rejected input.
            val rejectedCleanups = AtomicInteger(0)
            draft.add(
                List(3) { idx ->
                    PhotoInput(
                        name = "extra$idx.png",
                        cleanup = { rejectedCleanups.incrementAndGet() },
                    ) { sample }
                },
            )
            assertEquals(3, rejectedCleanups.get())
            assertEquals(PhotoDraftNotice.MaxCountExceeded, draft.state.value.notice)

            // 2. Bounded file read enforces maxBytes.
            val smallFile = tempFolder.newFile("cam-small.jpg").apply { writeBytes(ByteArray(128) { 1 }) }
            val bigFile = tempFolder.newFile("cam-big.jpg").apply { writeBytes(ByteArray(256) { 2 }) }
            assertEquals(128, PhotoTempStorage.readBoundedFile(smallFile, maxBytes = 200)?.size)
            assertNull(PhotoTempStorage.readBoundedFile(bigFile, maxBytes = 200))

            // 3. Unique per-share URIs & bounded pruning never delete a fresh previous share.
            val shareRoot = tempFolder.newFolder("photo-share-test")
            val dir1 = java.io.File(shareRoot, "share-1").apply { mkdirs() }
            val f1 = java.io.File(dir1, "shot.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val dir2 = java.io.File(shareRoot, "share-2").apply { mkdirs() }
            val f2 = java.io.File(dir2, "shot.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            assertNotEquals(f1.absolutePath, f2.absolutePath)
            PhotoTempStorage.pruneStaleShareDirs(shareRoot, maxRetained = 4, maxAgeMs = 60_000L)
            assertTrue(f1.isFile)
            assertTrue(f2.isFile)
            // Old share beyond maxAgeMs is pruned while fresh share remains.
            dir1.setLastModified(System.currentTimeMillis() - 120_000L)
            PhotoTempStorage.pruneStaleShareDirs(shareRoot, maxRetained = 4, maxAgeMs = 60_000L)
            assertFalse(f1.exists())
            assertTrue(f2.isFile)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rapidDraftAndMissionTypingNeverBumpsExternalRevisionWhileExternalClearsAndStripsDo() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = HostStore(
                fingerprint = "fp-rev",
                scope = scope,
                photoCodec = JvmPhotoImageCodec(),
                feedImageValidator = { it.isNotEmpty() },
            )

            // 1. Terminal Draft: rapid character-by-character typing keeps draftExternalRevision stable.
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
            for (i in 1..alphabet.length) {
                val prefix = alphabet.substring(0, i)
                store.updateDraft("s-1", prefix, i, i)
                assertEquals(0L, store.terminals.value["s-1"]?.draftExternalRevision)
            }
            assertEquals(alphabet, store.terminals.value["s-1"]?.draftText)

            // External clearDraft MUST bump draftExternalRevision and empty draftText.
            store.clearDraft("s-1")
            val revAfterClear = store.terminals.value["s-1"]?.draftExternalRevision ?: 0L
            assertTrue("clearDraft must bump draftExternalRevision", revAfterClear > 0L)
            assertEquals("", store.terminals.value["s-1"]?.draftText)

            // Subsequent rapid typing stays at revAfterClear without bumping again.
            store.updateDraft("s-1", "qa17draft", 9, 9)
            assertEquals(revAfterClear, store.terminals.value["s-1"]?.draftExternalRevision)

            // 2. Mission Feed composer: rapid typing keeps missionDraftExternalRevisions stable.
            for (i in 1..alphabet.length) {
                store.updateMissionDraftText("m-1", alphabet.substring(0, i))
                assertEquals(0L, store.missionDraftExternalRevisions.value["m-1"] ?: 0L)
            }
            assertEquals(alphabet, store.missionDrafts.value["m-1"]?.text)

            // Recipient-only toggle with unchanged text does NOT bump external text revision.
            store.updateMissionDraftSelections(
                "m-1",
                alphabet,
                listOf(MissionRecipientSelection("coder", "s-coder")),
            )
            assertEquals(0L, store.missionDraftExternalRevisions.value["m-1"] ?: 0L)

            // Leading @ strip (changing text) DOES bump external text revision.
            store.updateMissionDraftSelections(
                "m-1",
                "stripped caption",
                listOf(MissionRecipientSelection("coder", "s-coder")),
            )
            val revAfterStrip = store.missionDraftExternalRevisions.value["m-1"] ?: 0L
            assertTrue("Text-modifying selection must bump external revision", revAfterStrip > 0L)

            // External clearMissionDraft MUST bump external text revision even when removing the map entry.
            store.clearMissionDraft("m-1")
            val revAfterMissionClear = store.missionDraftExternalRevisions.value["m-1"] ?: 0L
            assertTrue("clearMissionDraft must bump external revision", revAfterMissionClear > revAfterStrip)
            assertNull(store.missionDrafts.value["m-1"])
        } finally {
            scope.cancel()
        }
    }
}
