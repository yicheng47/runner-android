package com.wycstudios.runner.android.ui.missions

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.AttachmentVariant
import com.wycstudios.runner.android.models.companion.FeedAttachment
import com.wycstudios.runner.android.models.companion.canReadPhotos
import com.wycstudios.runner.android.services.photos.AndroidPhotoCodec
import com.wycstudios.runner.android.services.photos.FeedImageKey
import com.wycstudios.runner.android.services.photos.PhotoImageProbe
import com.wycstudios.runner.android.services.photos.PhotoTempStorage
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class FeedGallery(
    val eventId: String,
    val images: List<FeedAttachment>,
    val selectedIndex: Int,
)

internal fun feedPreviewDimensionsDp(photo: FeedAttachment): Pair<Int, Int> {
    val w = photo.width
    val h = photo.height
    if (w == null || h == null || w <= 0 || h <= 0) return 156 to 156
    val ratio = w.toFloat() / h.toFloat()
    val maxHeight = 180f
    val maxWidth = 240f
    val minWidth = 96f
    val minHeight = 104f
    val scaledW = maxHeight * ratio
    return if (scaledW > maxWidth) {
        val clampedH = (maxWidth / ratio).coerceIn(minHeight, maxHeight)
        maxWidth.roundToInt() to clampedH.roundToInt()
    } else {
        scaledW.coerceIn(minWidth, maxWidth).roundToInt() to maxHeight.roundToInt()
    }
}

@Composable
internal fun FeedAttachmentSection(
    row: MissionFeedRow.MessageRow,
    missionId: String,
    hostName: String,
    hostStore: HostStore,
    onOpenGallery: (FeedGallery) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val activeFeatures by hostStore.activeFeatures.collectAsState()
    val hasKnownCapabilities by hostStore.hasKnownCapabilities.collectAsState()
    val connectionGeneration by hostStore.connectionGeneration.collectAsState()
    val cacheEpoch by hostStore.feedImageStore.epoch.collectAsState()

    val canRead = activeFeatures.canReadPhotos()
    val images = row.imageAttachments
    val otherCount = row.otherAttachmentCount(canRead)
    if ((!canRead || images.isEmpty()) && otherCount <= 0) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (canRead && images.isNotEmpty()) {
            val openable = remember(images) { images.filter { !it.isMissing } }
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(images, key = { "${row.entryId}:${it.index}" }) { photo ->
                    FeedThumbnailTile(
                        photo = photo,
                        missionId = missionId,
                        eventId = row.entryId,
                        hostStore = hostStore,
                        connectionGeneration = connectionGeneration,
                        cacheEpoch = cacheEpoch,
                        onOpen = {
                            if (!photo.isMissing && openable.isNotEmpty()) {
                                onOpenGallery(
                                    FeedGallery(
                                        eventId = row.entryId,
                                        images = openable,
                                        selectedIndex = photo.index,
                                    ),
                                )
                            }
                        },
                    )
                }
            }
        }

        if (otherCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.raised)
                    .border(1.dp, colors.line, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = RunnerIcons.Paperclip,
                    contentDescription = null,
                    tint = colors.fg2,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = pluralStringResource(R.plurals.feed_attachments_on_host, otherCount, otherCount, hostName),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg,
                )
            }
            if (!canRead && hasKnownCapabilities) {
                Text(
                    text = stringResource(R.string.photo_feed_read_unsupported, hostName),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                )
            }
        }
    }
}

@Composable
private fun FeedThumbnailTile(
    photo: FeedAttachment,
    missionId: String,
    eventId: String,
    hostStore: HostStore,
    connectionGeneration: Long,
    cacheEpoch: Long,
    onOpen: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val (widthDp, heightDp) = remember(photo.width, photo.height) { feedPreviewDimensionsDp(photo) }
    val key = remember(hostStore.fingerprint, missionId, eventId, photo.index) {
        FeedImageKey(
            hostFingerprint = hostStore.fingerprint,
            missionId = missionId,
            eventId = eventId,
            index = photo.index,
            variant = AttachmentVariant.Thumbnail,
        )
    }

    var bitmap by remember(key, cacheEpoch) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(key, cacheEpoch) { mutableStateOf(false) }
    var retryCount by remember(key, cacheEpoch) { mutableIntStateOf(0) }

    LaunchedEffect(key, connectionGeneration, cacheEpoch, retryCount, photo.isMissing) {
        if (photo.isMissing) return@LaunchedEffect
        if (bitmap != null) return@LaunchedEffect
        failed = false
        val cached = hostStore.feedImageStore.cached(key)
        val bytes = if (cached != null) {
            cached
        } else {
            val channel = hostStore.photoChannel()
            if (channel == null || connectionGeneration == 0L || !hostStore.liveFeatures.canReadPhotos()) {
                return@LaunchedEffect
            }
            try {
                hostStore.feedImageStore.load(key, channel, connectionGeneration)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                failed = true
                return@LaunchedEffect
            }
        }
        val decoded = withContext(Dispatchers.Default) {
            runCatching { AndroidPhotoCodec.decodeBoundedBitmap(bytes, maxSide = 768)?.asImageBitmap() }.getOrNull()
        }
        if (decoded != null) {
            bitmap = decoded
        } else {
            failed = true
        }
    }

    val openDesc = photo.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.feed_photo_open_cd)

    Box(
        modifier = Modifier
            .width(widthDp.dp)
            .height(heightDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.raised)
            .border(1.dp, colors.line, RoundedCornerShape(12.dp))
            .let { mod ->
                if (!photo.isMissing && bitmap != null) {
                    mod
                        .clickable(role = Role.Button, onClick = onOpen)
                        .semantics { contentDescription = openDesc }
                } else {
                    mod
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when {
            photo.isMissing -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(10.dp),
                ) {
                    Icon(
                        imageVector = RunnerIcons.ImageOff,
                        contentDescription = null,
                        tint = colors.fg3,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = stringResource(R.string.feed_photo_missing),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.fg3,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            bitmap != null -> {
                Image(
                    bitmap = bitmap!!,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            failed -> {
                TextButton(
                    onClick = { retryCount++ },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Icon(
                        imageVector = RunnerIcons.RotateCcw,
                        contentDescription = null,
                        tint = colors.accentText,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.common_retry),
                        color = colors.accentText,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            else -> {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
internal fun FeedPhotoViewerDialog(
    gallery: FeedGallery,
    missionId: String,
    hostStore: HostStore,
    onDismiss: () -> Unit,
) {
    if (gallery.images.isEmpty()) {
        onDismiss()
        return
    }
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connectionGeneration by hostStore.connectionGeneration.collectAsState()
    val cacheEpoch by hostStore.feedImageStore.epoch.collectAsState()
    val initialEpoch = remember { cacheEpoch }

    LaunchedEffect(cacheEpoch) {
        if (cacheEpoch != initialEpoch) {
            onDismiss()
        }
    }

    val initialPage = remember(gallery) {
        gallery.images.indexOfFirst { it.index == gallery.selectedIndex }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialPage) { gallery.images.size }
    val currentPos = pagerState.currentPage.coerceIn(0, gallery.images.lastIndex)
    val currentPhoto = gallery.images[currentPos]

    var isZoomed by remember(currentPos) { mutableStateOf(false) }
    var loadedBytes by remember(gallery.eventId, currentPhoto.index, cacheEpoch) { mutableStateOf<ByteArray?>(null) }
    var loadedBitmap by remember(gallery.eventId, currentPhoto.index, cacheEpoch) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(gallery.eventId, currentPhoto.index, cacheEpoch) { mutableStateOf(false) }
    var retryCount by remember(gallery.eventId, currentPhoto.index, cacheEpoch) { mutableIntStateOf(0) }
    var saveNoticeRes by remember(currentPos) { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }

    val key = remember(hostStore.fingerprint, missionId, gallery.eventId, currentPhoto.index) {
        FeedImageKey(
            hostFingerprint = hostStore.fingerprint,
            missionId = missionId,
            eventId = gallery.eventId,
            index = currentPhoto.index,
            variant = AttachmentVariant.Original,
        )
    }

    LaunchedEffect(key, connectionGeneration, cacheEpoch, retryCount) {
        if (loadedBitmap != null) return@LaunchedEffect
        failed = false
        val cached = hostStore.feedImageStore.cached(key)
        val bytes = if (cached != null) {
            cached
        } else {
            val channel = hostStore.photoChannel()
            if (channel == null || connectionGeneration == 0L || !hostStore.liveFeatures.canReadPhotos()) {
                failed = true
                return@LaunchedEffect
            }
            try {
                hostStore.feedImageStore.load(key, channel, connectionGeneration)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                failed = true
                return@LaunchedEffect
            }
        }
        val decoded = withContext(Dispatchers.Default) {
            runCatching { AndroidPhotoCodec.decodeBoundedBitmap(bytes, maxSide = 2048)?.asImageBitmap() }.getOrNull()
        }
        if (decoded != null) {
            loadedBytes = bytes
            loadedBitmap = decoded
        } else {
            failed = true
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = RunnerIcons.Close,
                        contentDescription = stringResource(R.string.common_cancel),
                        tint = colors.fg,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val fileName = currentPhoto.name.orEmpty()
                    if (fileName.isNotBlank()) {
                        Text(
                            text = fileName,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = stringResource(R.string.feed_photo_viewer_position, currentPos + 1, gallery.images.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                    )
                }
                IconButton(
                    enabled = loadedBytes != null,
                    onClick = {
                        val bytes = loadedBytes ?: return@IconButton
                        shareFeedImage(context, bytes, currentPhoto)
                    },
                ) {
                    Icon(
                        imageVector = RunnerIcons.Share,
                        contentDescription = stringResource(R.string.feed_photo_share_cd),
                        tint = if (loadedBytes != null) colors.fg else colors.fg3,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !isZoomed,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.Black),
            ) { page ->
                val photo = gallery.images[page]
                val isCurrent = page == currentPos
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        isCurrent && loadedBitmap != null -> {
                            ZoomableFeedImage(
                                bitmap = loadedBitmap!!,
                                contentDescription = photo.name ?: stringResource(R.string.feed_photo_open_cd),
                                onZoomChanged = { zoomed -> isZoomed = zoomed },
                            )
                        }
                        isCurrent && failed -> {
                            TextButton(onClick = { retryCount++ }) {
                                Icon(
                                    imageVector = RunnerIcons.RotateCcw,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.common_retry),
                                    color = colors.accent,
                                )
                            }
                        }
                        else -> {
                            CircularProgressIndicator(color = colors.accent)
                        }
                    }
                }
            }

            saveNoticeRes?.let { msgRes ->
                Text(
                    text = stringResource(msgRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, start = 16.dp, end = 16.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    enabled = currentPos > 0,
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage((currentPos - 1).coerceAtLeast(0)) }
                    },
                ) {
                    Icon(
                        imageVector = RunnerIcons.ChevronLeft,
                        contentDescription = stringResource(R.string.feed_photo_prev_cd),
                        tint = if (currentPos > 0) colors.fg else colors.fg3,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    enabled = loadedBytes != null && !saving,
                    onClick = {
                        val bytes = loadedBytes ?: return@TextButton
                        saving = true
                        scope.launch {
                            val ok = saveImageToMediaStore(context, bytes, currentPhoto)
                            saving = false
                            saveNoticeRes = if (ok) R.string.feed_photo_saved else R.string.feed_photo_save_failed
                        }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.feed_photo_save),
                        color = if (loadedBytes != null && !saving) colors.accentText else colors.fg3,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(
                    enabled = currentPos + 1 < gallery.images.size,
                    onClick = {
                        scope.launch {
                            pagerState.animateScrollToPage((currentPos + 1).coerceAtMost(gallery.images.lastIndex))
                        }
                    },
                ) {
                    Icon(
                        imageVector = RunnerIcons.ChevronRight,
                        contentDescription = stringResource(R.string.feed_photo_next_cd),
                        tint = if (currentPos + 1 < gallery.images.size) colors.fg else colors.fg3,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomableFeedImage(
    bitmap: ImageBitmap,
    contentDescription: String,
    onZoomChanged: (Boolean) -> Unit,
) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    fun clampOffset(raw: Offset, s: Float): Offset {
        if (s <= 1f || containerSize == IntSize.Zero) return Offset.Zero
        val maxX = (containerSize.width * (s - 1f)) / 2f
        val maxY = (containerSize.height * (s - 1f)) / 2f
        return Offset(
            x = raw.x.coerceIn(-maxX, maxX),
            y = raw.y.coerceIn(-maxY, maxY),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(bitmap) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.01f) {
                            scale = 1f
                            offset = Offset.Zero
                            onZoomChanged(false)
                        } else {
                            scale = 2.5f
                            offset = Offset.Zero
                            onZoomChanged(true)
                        }
                    },
                )
            }
            .pointerInput(bitmap) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var gestureZooming = false
                    do {
                        val event = awaitPointerEvent()
                        val activePointers = event.changes.count { it.pressed }
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        if (activePointers >= 2 || scale > 1.01f || gestureZooming) {
                            if (activePointers >= 2 && (abs(1f - zoomChange) > 0.005f || event.calculateCentroidSize(useCurrent = false) > 0f)) {
                                gestureZooming = true
                            }
                            val nextScale = (scale * zoomChange).coerceIn(1f, 6f)
                            val nextOffset = if (nextScale > 1.01f) {
                                clampOffset(offset + panChange, nextScale)
                            } else {
                                Offset.Zero
                            }
                            scale = nextScale
                            offset = nextOffset
                            onZoomChanged(nextScale > 1.01f)
                            if (activePointers >= 2 || nextScale > 1.01f) {
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
    }
}

private fun resolvedMimeAndExt(bytes: ByteArray, attachment: FeedAttachment): Pair<String, String> {
    val probed = PhotoImageProbe.probe(bytes)
    val mime = when {
        probed != null -> probed.format.mediaType
        !attachment.mediaType.isNullOrBlank() -> attachment.mediaType
        else -> "image/jpeg"
    }
    val ext = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/heic", "image/heif" -> "heic"
        else -> "jpg"
    }
    return mime to ext
}

private fun shareFeedImage(
    context: Context,
    bytes: ByteArray,
    attachment: FeedAttachment,
) {
    val (mime, ext) = resolvedMimeAndExt(bytes, attachment)
    val baseName = attachment.name
        ?.substringBeforeLast('.')
        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
        ?.take(60)
        ?.takeIf { it.isNotBlank() }
        ?: "photo"
    val file = runCatching {
        val f = PhotoTempStorage.createShareFile(context.applicationContext, "$baseName.$ext")
        f.writeBytes(bytes)
        f
    }.getOrNull() ?: return
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull() ?: run {
        runCatching { file.delete() }
        return
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, null))
    }
}

private suspend fun saveImageToMediaStore(
    context: Context,
    bytes: ByteArray,
    attachment: FeedAttachment,
): Boolean = withContext(Dispatchers.IO) {
    val (mime, ext) = resolvedMimeAndExt(bytes, attachment)
    val baseName = attachment.name
        ?.substringBeforeLast('.')
        ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
        ?.take(60)
        ?.takeIf { it.isNotBlank() }
        ?: "runner-photo-${System.currentTimeMillis()}"
    val displayName = "$baseName.$ext"
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Runner")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    var insertedUri: android.net.Uri? = null
    try {
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
        insertedUri = uri
        resolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IllegalStateException("Unable to open MediaStore output stream.")
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        val updated = resolver.update(uri, done, null, null)
        if (updated <= 0) {
            throw IllegalStateException("Failed to clear IS_PENDING on MediaStore image.")
        }
        true
    } catch (_: Throwable) {
        insertedUri?.let { uri -> runCatching { resolver.delete(uri, null, null) } }
        false
    }
}
