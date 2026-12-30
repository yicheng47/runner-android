package com.wycstudios.runner.android.ui.components

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.services.photos.AndroidPhotoCodec
import com.wycstudios.runner.android.services.photos.MAX_PHOTO_COUNT
import com.wycstudios.runner.android.services.photos.MAX_RAW_PHOTO_READ_BYTES
import com.wycstudios.runner.android.services.photos.PhotoDraftFailure
import com.wycstudios.runner.android.services.photos.PhotoDraftItem
import com.wycstudios.runner.android.services.photos.PhotoDraftNotice
import com.wycstudios.runner.android.services.photos.PhotoDraftState
import com.wycstudios.runner.android.services.photos.PhotoInput
import com.wycstudios.runner.android.services.photos.PhotoLimitKind
import com.wycstudios.runner.android.services.photos.PhotoPreparation
import com.wycstudios.runner.android.services.photos.PhotoTempStorage
import com.wycstudios.runner.android.services.photos.PhotoUriReader
import com.wycstudios.runner.android.services.photos.PreparedPhoto
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Extracts image URIs from a [ClipData] when any item carries an image payload, preferring images
 * over accompanying text when both are present in a mixed clipboard clip.
 */
internal fun extractImageInputsFromClip(
    context: Context,
    clip: ClipData?,
): List<PhotoInput> {
    if (clip == null || clip.itemCount == 0) return emptyList()
    val resolver = context.contentResolver
    val descHasImage = (0 until clip.description.mimeTypeCount).any { idx ->
        clip.description.getMimeType(idx).startsWith("image/", ignoreCase = true)
    }
    val uris = ArrayList<Uri>()
    for (i in 0 until clip.itemCount) {
        val uri = clip.getItemAt(i).uri ?: continue
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        val isImage = when {
            mime != null -> mime.startsWith("image/", ignoreCase = true)
            descHasImage -> true
            else -> false
        }
        if (isImage) uris.add(uri)
    }
    if (uris.isEmpty()) return emptyList()
    val appContext = context.applicationContext
    return uris.map { uri -> uriToPhotoInput(appContext, uri) }
}

internal fun extractImageInputsFromClipboard(
    context: Context,
    clipboard: ClipboardManager?,
): List<PhotoInput> {
    val clip = runCatching { clipboard?.primaryClip }.getOrNull() ?: return emptyList()
    return extractImageInputsFromClip(context, clip)
}

internal fun uriToPhotoInput(
    appContext: Context,
    uri: Uri,
    fallbackName: String = "Photo",
): PhotoInput {
    val resolver = appContext.contentResolver
    val name = runCatching { PhotoUriReader.resolveDisplayName(resolver, uri) }.getOrDefault(fallbackName)
    return PhotoInput(name = name) {
        withContext(Dispatchers.IO) {
            PhotoUriReader.readBounded(resolver, uri)
        }
    }
}

internal fun fileToPhotoInput(
    file: File,
    name: String = "Camera.jpg",
): PhotoInput = PhotoInput(
    name = name,
    cleanup = { runCatching { file.delete() } },
) {
    withContext(Dispatchers.IO) {
        PhotoTempStorage.readBoundedFile(file, MAX_RAW_PHOTO_READ_BYTES)
    }
}

/**
 * Unified Compose [ReceiveContentListener] for Draft and Mission Feed editors so clipboard image
 * paste and Gboard/IME image insertion route through one callback without duplicate processing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberImageReceiveContentListener(
    enabled: Boolean,
    onReceiveImages: (List<PhotoInput>) -> Unit,
): ReceiveContentListener {
    val context = LocalContext.current
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnReceive by rememberUpdatedState(onReceiveImages)
    return remember(context) {
        ReceiveContentListener { transferableContent: TransferableContent ->
            val clip = transferableContent.clipEntry.clipData
            val images = extractImageInputsFromClip(context, clip)
            if (images.isNotEmpty()) {
                if (currentEnabled) {
                    currentOnReceive(images)
                }
                // Consume the whole clip when an image is present (preferring images over text
                // and preventing raw content:// URIs from leaking into text fields).
                null
            } else {
                transferableContent
            }
        }
    }
}

internal class PhotoPickerActions(
    private val launchLibraryImpl: (Int) -> Unit,
    private val launchCameraImpl: () -> Unit,
    private val invalidateImpl: () -> Unit,
) {
    fun launchLibrary(remaining: Int) {
        if (remaining > 0) launchLibraryImpl(remaining.coerceAtMost(MAX_PHOTO_COUNT))
    }

    fun launchCamera() {
        launchCameraImpl()
    }

    fun invalidate() {
        invalidateImpl()
    }
}

/**
 * Scopes Android Photo Picker and Camera capture requests to a single destination token so
 * destination/pane/control changes invalidate pending requests and clean up temporary files.
 */
@Composable
internal fun rememberPhotoPickerActions(
    destinationKey: Any,
    remaining: Int,
    onPhotosPicked: (List<PhotoInput>) -> Unit,
    onPickerCancelled: () -> Unit = {},
): PhotoPickerActions {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val currentRemaining by rememberUpdatedState(remaining)
    val currentOnPhotos by rememberUpdatedState(onPhotosPicked)
    val currentOnCancelled by rememberUpdatedState(onPickerCancelled)

    var activeToken by rememberSaveable(destinationKey) { mutableStateOf<String?>(null) }
    var pendingCameraPath by rememberSaveable(destinationKey) { mutableStateOf<String?>(null) }
    var showCameraUnavailable by remember(destinationKey) { mutableStateOf(false) }

    fun invalidatePending() {
        activeToken = null
        pendingCameraPath?.let { path -> runCatching { File(path).delete() } }
        pendingCameraPath = null
    }

    val singlePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        val token = activeToken
        activeToken = null
        if (token == null || uri == null) {
            currentOnCancelled()
            return@rememberLauncherForActivityResult
        }
        currentOnPhotos(listOf(uriToPhotoInput(appContext, uri)))
    }

    val multiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTO_COUNT),
    ) { uris ->
        val token = activeToken
        activeToken = null
        if (token == null || uris.isEmpty()) {
            currentOnCancelled()
            return@rememberLauncherForActivityResult
        }
        // Forward the full selection so fallback pickers that ignore maxItems hit the whole-batch
        // limit notice rather than silently importing an unexpected subset.
        currentOnPhotos(uris.map { uriToPhotoInput(appContext, it) })
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val token = activeToken
        val file = pendingCameraPath?.let { File(it) }
        activeToken = null
        pendingCameraPath = null
        if (token == null || !success || file == null || !file.isFile || file.length() <= 0L) {
            file?.let { runCatching { it.delete() } }
            currentOnCancelled()
            return@rememberLauncherForActivityResult
        }
        currentOnPhotos(listOf(fileToPhotoInput(file, name = "Camera.jpg")))
    }

    fun startCameraCapture(token: String) {
        if (activeToken != token) return
        val hasCameraFeature = appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        if (!hasCameraFeature) {
            invalidatePending()
            showCameraUnavailable = true
            return
        }
        val file = runCatching { PhotoTempStorage.createCameraFile(appContext) }.getOrNull()
        if (file == null) {
            invalidatePending()
            showCameraUnavailable = true
            return
        }
        val uri = runCatching {
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        }.getOrNull()
        if (uri == null) {
            runCatching { file.delete() }
            invalidatePending()
            showCameraUnavailable = true
            return
        }
        pendingCameraPath = file.absolutePath
        try {
            takePictureLauncher.launch(uri)
        } catch (_: Throwable) {
            invalidatePending()
            showCameraUnavailable = true
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val token = activeToken ?: return@rememberLauncherForActivityResult
        if (granted) {
            startCameraCapture(token)
        } else {
            invalidatePending()
            showCameraUnavailable = true
        }
    }

    fun launchLibrary(maxItems: Int) {
        if (maxItems <= 0) return
        invalidatePending()
        val token = UUID.randomUUID().toString()
        activeToken = token
        try {
            if (maxItems == 1) {
                singlePicker.launch(
                    PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        .build(),
                )
            } else {
                multiPicker.launch(
                    PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        .setMaxItems(maxItems.coerceIn(2, MAX_PHOTO_COUNT))
                        .setOrderedSelection(true)
                        .build(),
                )
            }
        } catch (_: Throwable) {
            invalidatePending()
        }
    }

    fun launchCamera() {
        if (currentRemaining <= 0) return
        invalidatePending()
        val hasCamera = appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        if (!hasCamera) {
            showCameraUnavailable = true
            return
        }
        val token = UUID.randomUUID().toString()
        activeToken = token
        val granted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            startCameraCapture(token)
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    if (showCameraUnavailable) {
        AlertDialog(
            onDismissRequest = { showCameraUnavailable = false },
            title = { Text(stringResource(R.string.photo_camera_unavailable_title)) },
            text = { Text(stringResource(R.string.photo_camera_unavailable_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCameraUnavailable = false
                        launchLibrary(currentRemaining)
                    },
                ) {
                    Text(stringResource(R.string.photo_menu_library))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCameraUnavailable = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }

    return remember(destinationKey) {
        PhotoPickerActions(
            launchLibraryImpl = ::launchLibrary,
            launchCameraImpl = ::launchCamera,
            invalidateImpl = ::invalidatePending,
        )
    }
}

@Composable
internal fun localizedPhotoSize(bytes: Long): String {
    val resources = LocalResources.current
    return PhotoPreparation.formatSize(bytes) { exact ->
        val qty = if (exact == 1L) 1 else 2
        resources.getQuantityString(R.plurals.photo_bytes_exact, qty, exact)
    }
}

@Composable
internal fun localizedPhotoLimit(limit: PhotoLimitKind): String = when (limit) {
    PhotoLimitKind.SideLimit -> stringResource(R.string.photo_limit_side)
    PhotoLimitKind.PixelLimit -> stringResource(R.string.photo_limit_pixels)
    PhotoLimitKind.ByteLimit -> stringResource(R.string.photo_limit_bytes)
}

@Composable
internal fun localizedPhotoNotice(notice: PhotoDraftNotice): String = when (notice) {
    PhotoDraftNotice.MaxCountExceeded -> stringResource(R.string.photo_limit_count)
    PhotoDraftNotice.ResizeFailed -> stringResource(R.string.photo_resize_failed)
    is PhotoDraftNotice.Custom -> notice.message
}

@Composable
internal fun localizedPhotoFailure(failure: PhotoDraftFailure): String = when (failure) {
    PhotoDraftFailure.Interrupted -> stringResource(R.string.photo_upload_interrupted)
    is PhotoDraftFailure.HostRejected -> failure.message
}

internal fun announceForAccessibility(view: android.view.View, message: String) {
    val am = view.context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    if (am?.isEnabled == true) {
        @Suppress("DEPRECATION")
        view.announceForAccessibility(message)
    }
}

@Composable
internal fun PhotoTray(
    state: PhotoDraftState,
    showAddTile: Boolean,
    onAddLibrary: () -> Unit,
    onAddCamera: () -> Unit,
    onRemove: (String) -> Unit,
    onShrink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    var previewItem by remember { mutableStateOf<PhotoDraftItem?>(null) }
    var addTileMenuOpen by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            state.items.forEachIndexed { index, item ->
                PhotoTrayTile(
                    item = item,
                    position = index + 1,
                    totalCount = state.items.size,
                    locked = state.locked,
                    unconfirmed = state.unconfirmed,
                    overTotal = state.overTotal,
                    onPreview = { previewItem = item },
                    onRemove = { onRemove(item.id) },
                    onShrink = { onShrink(item.id) },
                )
            }
            if (showAddTile && state.remaining > 0 && !state.locked && !state.unconfirmed) {
                Box {
                    val addDesc = stringResource(R.string.photo_add_photos_cd)
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.raised)
                            .border(1.dp, colors.lineStrong, RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { addTileMenuOpen = true }
                            .semantics { contentDescription = addDesc },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Plus,
                            contentDescription = null,
                            tint = colors.fg2,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = addTileMenuOpen,
                        onDismissRequest = { addTileMenuOpen = false },
                        containerColor = colors.panel,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(RunnerIcons.Images, null, tint = colors.fg, modifier = Modifier.size(18.dp)) },
                            text = { Text(stringResource(R.string.photo_menu_library), color = colors.fg) },
                            onClick = {
                                addTileMenuOpen = false
                                onAddLibrary()
                            },
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(RunnerIcons.Camera, null, tint = colors.fg, modifier = Modifier.size(18.dp)) },
                            text = { Text(stringResource(R.string.photo_menu_camera), color = colors.fg) },
                            onClick = {
                                addTileMenuOpen = false
                                onAddCamera()
                            },
                        )
                    }
                }
            }
        }

        if (state.overTotal) {
            Text(
                text = stringResource(R.string.photo_limit_total, localizedPhotoSize(state.totalBytes)),
                style = MaterialTheme.typography.bodySmall,
                color = colors.warnText,
            )
        }
        state.notice?.let { notice ->
            Text(
                text = localizedPhotoNotice(notice),
                style = MaterialTheme.typography.bodySmall,
                color = colors.warnText,
            )
        }
    }

    val activePreview = previewItem?.photo
    if (activePreview != null) {
        LocalPhotoPreviewDialog(
            photo = activePreview,
            onDismiss = { previewItem = null },
        )
    }
}

@Composable
private fun PhotoTrayTile(
    item: PhotoDraftItem,
    position: Int,
    totalCount: Int,
    locked: Boolean,
    unconfirmed: Boolean,
    overTotal: Boolean,
    onPreview: () -> Unit,
    onRemove: () -> Unit,
    onShrink: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val photo = item.photo
    val thumbBitmap = remember(photo?.thumbnailPng) {
        photo?.thumbnailPng?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }
    val previewCd = stringResource(R.string.photo_preview_cd, position, totalCount)
    val removeCd = stringResource(R.string.photo_remove_cd, position, totalCount)

    Column(
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(modifier = Modifier.size(74.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(11.dp))
                    .background(colors.raised)
                    .border(1.dp, colors.line, RoundedCornerShape(11.dp))
                    .clickable(enabled = photo != null && !locked, role = Role.Button, onClick = onPreview)
                    .semantics { contentDescription = previewCd },
                contentAlignment = Alignment.Center,
            ) {
                when {
                    item.preparing -> CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                    thumbBitmap != null -> Image(
                        bitmap = thumbBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> Icon(
                        imageVector = RunnerIcons.AlertTriangle,
                        contentDescription = null,
                        tint = colors.warnText,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            if (!locked && !unconfirmed) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(44.dp)
                        .clickable(role = Role.Button, onClick = onRemove)
                        .semantics { contentDescription = removeCd }
                        .padding(4.dp),
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.78f))
                            .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Close,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        }

        if (photo != null && (photo.limit != null || overTotal)) {
            val sizeLabel = localizedPhotoSize(photo.sizeBytes.toLong())
            Text(
                text = photo.name,
                style = MaterialTheme.typography.labelSmall,
                color = colors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 188.dp),
            )
            Text(
                text = stringResource(R.string.photo_item_dimensions_size, photo.width, photo.height, sizeLabel),
                style = MaterialTheme.typography.labelSmall,
                color = colors.fg2,
                maxLines = 1,
            )
            photo.limit?.let { lim ->
                Text(
                    text = localizedPhotoLimit(lim),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warnText,
                )
            }
            val shrinkCd = stringResource(R.string.photo_use_smaller_copy_cd, position)
            Box(
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !item.preparing && !locked && !unconfirmed, role = Role.Button, onClick = onShrink)
                    .semantics { contentDescription = shrinkCd }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = stringResource(R.string.photo_use_smaller_copy),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accentText,
                )
            }
        } else if (!item.preparing && photo == null) {
            Text(
                text = stringResource(R.string.photo_unsupported_format),
                style = MaterialTheme.typography.labelSmall,
                color = colors.warnText,
                modifier = Modifier.width(164.dp),
            )
        }
    }
}

private sealed interface LocalPreviewState {
    data object Loading : LocalPreviewState
    data class Loaded(val bitmap: Bitmap) : LocalPreviewState
    data object Failed : LocalPreviewState
}

@Composable
private fun LocalPhotoPreviewDialog(
    photo: PreparedPhoto,
    onDismiss: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val previewState by produceState<LocalPreviewState>(initialValue = LocalPreviewState.Loading, key1 = photo) {
        value = withContext(Dispatchers.IO) {
            val decoded = runCatching {
                val bytes = photo.payload.readAllBytes()
                AndroidPhotoCodec.decodePreviewBitmap(bytes, maxSide = 2048)
            }.getOrNull() ?: photo.thumbnailPng?.let { thumb ->
                runCatching { BitmapFactory.decodeByteArray(thumb, 0, thumb.size) }.getOrNull()
            }
            if (decoded != null) LocalPreviewState.Loaded(decoded) else LocalPreviewState.Failed
        }
    }
    val sizeLabel = localizedPhotoSize(photo.sizeBytes.toLong())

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
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(RunnerIcons.Close, stringResource(R.string.common_close), tint = colors.fg)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = photo.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.photo_item_dimensions_size, photo.width, photo.height, sizeLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                when (val state = previewState) {
                    is LocalPreviewState.Loaded -> {
                        Image(
                            bitmap = state.bitmap.asImageBitmap(),
                            contentDescription = photo.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    LocalPreviewState.Loading -> {
                        CircularProgressIndicator(color = colors.accent)
                    }
                    LocalPreviewState.Failed -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Icon(
                                imageVector = RunnerIcons.ImageOff,
                                contentDescription = null,
                                tint = colors.fg3,
                                modifier = Modifier.size(32.dp),
                            )
                            Text(
                                text = stringResource(R.string.photo_unsupported_format),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.fg2,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PhotoTransferStatusBar(
    state: PhotoDraftState,
    isTerminal: Boolean,
    onCancelTransfer: () -> Unit,
    onCheckedDestination: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val progress = state.progress
        when {
            progress != null -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = RunnerIcons.Upload,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.photo_uploading_item, progress.item, progress.totalItems),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.fg,
                    )
                    Text(
                        text = stringResource(
                            R.string.photo_uploading_bytes,
                            localizedPhotoSize(progress.bytesSent),
                            localizedPhotoSize(progress.totalBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onCancelTransfer,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.common_cancel), color = colors.accentText)
                    }
                }
                val fraction = if (progress.totalBytes > 0L) {
                    (progress.bytesSent.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.accent,
                    trackColor = colors.raised,
                )
            }
            state.confirming -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                    Text(
                        text = stringResource(R.string.photo_waiting_confirmation),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.fg2,
                    )
                }
            }
            state.unconfirmed -> {
                Text(
                    text = if (isTerminal) {
                        stringResource(R.string.photo_unconfirmed_terminal)
                    } else {
                        stringResource(R.string.photo_unconfirmed_feed)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warnText,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    TextButton(
                        onClick = onCheckedDestination,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        Text(stringResource(R.string.photo_i_checked), color = colors.accentText)
                    }
                }
            }
            state.failure != null -> {
                Text(
                    text = localizedPhotoFailure(state.failure),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.dangerText,
                )
            }
        }
    }
}

@Composable
internal fun TerminalPhotoReviewPanel(
    hostName: String,
    sessionTitle: String,
    state: PhotoDraftState,
    eligible: Boolean,
    unsupported: Boolean,
    onAddLibrary: () -> Unit,
    onAddCamera: () -> Unit,
    onRemove: (String) -> Unit,
    onShrink: (String) -> Unit,
    onCancelReview: () -> Unit,
    onCancelTransfer: () -> Unit,
    onCheckedDestination: () -> Unit,
    onPastePhotos: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val countLabel = pluralStringResource(R.plurals.photo_count, state.items.size, state.items.size)
    val sizeLabel = localizedPhotoSize(state.totalBytes)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.panel)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header: Computer + destination on the left, count & total size on the right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = RunnerIcons.Monitor,
                    contentDescription = null,
                    tint = colors.fg2,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (sessionTitle.isNotBlank()) "$hostName · $sessionTitle" else hostName,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = stringResource(R.string.photo_count_and_size, countLabel, sizeLabel),
                style = MaterialTheme.typography.bodySmall,
                color = if (state.overTotal) colors.warnText else colors.fg2,
                maxLines = 1,
            )
        }

        PhotoTray(
            state = state,
            showAddTile = true,
            onAddLibrary = onAddLibrary,
            onAddCamera = onAddCamera,
            onRemove = onRemove,
            onShrink = onShrink,
        )

        if (unsupported) {
            Text(
                text = stringResource(R.string.photo_terminal_unsupported),
                style = MaterialTheme.typography.bodySmall,
                color = colors.warnText,
            )
        }

        if (state.locked || state.unconfirmed || state.failure != null) {
            PhotoTransferStatusBar(
                state = state,
                isTerminal = true,
                onCancelTransfer = onCancelTransfer,
                onCheckedDestination = onCheckedDestination,
            )
        }

        if (!state.locked && !state.unconfirmed) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.common_cancel),
                    color = colors.fg2,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onCancelReview)
                        .padding(horizontal = 4.dp, vertical = 10.dp),
                )
                Text(
                    text = stringResource(R.string.photo_review_no_return),
                    color = colors.fg3,
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                )
                Button(
                    onClick = onPastePhotos,
                    enabled = state.ready && eligible,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentButtonBg,
                        contentColor = colors.accentInk,
                    ),
                ) {
                    Text(
                        text = if (state.failure != null) {
                            stringResource(R.string.common_retry)
                        } else {
                            stringResource(R.string.photo_review_paste)
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
