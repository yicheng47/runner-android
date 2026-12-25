package com.wycstudios.runner.android.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.SecretRedactor
import com.wycstudios.runner.android.services.update.ReleaseChannel
import com.wycstudios.runner.android.services.update.ReleaseUpdate
import com.wycstudios.runner.android.stores.AccountState
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.UpdateFailureKind
import com.wycstudios.runner.android.stores.UpdateStage
import com.wycstudios.runner.android.stores.UpdateStore
import com.wycstudios.runner.android.stores.UpdateUiState
import com.wycstudios.runner.android.ui.components.AccentSpinner
import com.wycstudios.runner.android.ui.components.RunnerBrandMark
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.i18n.LocalAppLocale
import com.wycstudios.runner.android.ui.onboarding.ExternalLinks
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsAccountScreen(
    accountStore: AccountStore,
    hosts: Hosts,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val accountState by accountStore.state.collectAsState()
    var syncing by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = stringResource(R.string.settings_account_title), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val state = accountState) {
                is AccountState.SignedIn -> {
                    item {
                        RunnerCard {
                            InfoRow(
                                stringResource(R.string.account_display_name),
                                state.account.displayName.ifBlank {
                                    state.account.username.ifBlank { stringResource(R.string.account_default_user) }
                                },
                            )
                            RunnerDivider()
                            InfoRow(stringResource(R.string.account_username), state.account.username.ifBlank { "—" })
                            RunnerDivider()
                            InfoRow(stringResource(R.string.account_origin), state.origin)
                            RunnerDivider()
                            InfoRow(stringResource(R.string.account_computers_count), state.hosts.size.toString())
                        }
                    }
                    item {
                        RunnerSecondaryButton(
                            text = if (syncing || state.syncing) {
                                stringResource(R.string.account_syncing)
                            } else {
                                stringResource(R.string.account_sync)
                            },
                            icon = RunnerIcons.Refresh,
                            enabled = !syncing && !state.syncing,
                            onClick = {
                                syncing = true
                                statusMessage = null
                                scope.launch {
                                    val res = hosts.syncAccountHosts()
                                    syncing = false
                                    statusMessage = res.fold(
                                        onSuccess = {
                                            resources.getQuantityString(
                                                R.plurals.account_synced_computers,
                                                it.size,
                                                it.size,
                                            )
                                        },
                                        onFailure = {
                                            SecretRedactor.redact(it.message ?: resources.getString(R.string.account_sync_failed))
                                        },
                                    )
                                }
                            },
                        )
                    }
                    item {
                        RunnerCard {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { confirmSignOut = true }
                                    .padding(horizontal = 16.dp, vertical = 15.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(RunnerIcons.MinusCircle, null, tint = colors.danger, modifier = Modifier.size(18.dp))
                                Text(
                                    text = stringResource(R.string.account_sign_out_row),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.danger,
                                )
                            }
                        }
                    }
                    item {
                        Text(
                            text = stringResource(R.string.account_sign_out_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg3,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                }

                is AccountState.SignedOut, is AccountState.Enrolling -> {
                    item {
                        RunnerCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.account_free_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.fg,
                                )
                                Text(
                                    text = stringResource(R.string.account_free_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg2,
                                )
                                RunnerPrimaryButton(
                                    text = stringResource(R.string.hub_sign_in_title),
                                    icon = RunnerIcons.ExternalLink,
                                    onClick = onSignIn,
                                )
                            }
                        }
                    }
                }
            }

            if (statusMessage != null) {
                item {
                    Text(statusMessage!!, style = MaterialTheme.typography.bodySmall, color = colors.fg2)
                }
            }
        }
    }

    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            containerColor = colors.panel,
            titleContentColor = colors.fg,
            textContentColor = colors.fg2,
            title = { Text(stringResource(R.string.account_sign_out_dialog_title)) },
            text = {
                Text(stringResource(R.string.account_sign_out_dialog_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = false
                        scope.launch {
                            val res = accountStore.signOut()
                            statusMessage = res.exceptionOrNull()?.message?.let(SecretRedactor::redact)
                        }
                    },
                ) {
                    Text(stringResource(R.string.account_sign_out_confirm), color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) {
                    Text(stringResource(R.string.common_cancel), color = colors.fg2)
                }
            },
        )
    }
}

@Composable
fun SettingsAboutScreen(
    updateStore: UpdateStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val updateState by updateStore.state.collectAsState()
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(updateState.stage, updateState.lastCheckedEpochMs) {
        nowEpochMs = System.currentTimeMillis()
        if (updateState.enabled &&
            updateState.stage is UpdateStage.UpToDate &&
            updateState.lastCheckedEpochMs > 0L
        ) {
            while (true) {
                delay(30_000L)
                nowEpochMs = System.currentTimeMillis()
            }
        }
    }

    val channelLabel = when (updateState.channel) {
        ReleaseChannel.Production -> stringResource(R.string.about_channel_stable)
        ReleaseChannel.Nightly -> stringResource(R.string.about_channel_nightly)
    }
    val localizedBuildValue = when (updateState.channel) {
        ReleaseChannel.Production -> null
        ReleaseChannel.Nightly -> {
            val stamp = updateState.installedBuildStamp ?: stringResource(R.string.about_build_unstamped)
            "$stamp (${updateState.installedVersionCode})"
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = stringResource(R.string.settings_about_title), onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (updateState.enabled) {
                item(key = "update_hero") {
                    val fallbackReleasesUrl = when (updateState.channel) {
                        ReleaseChannel.Production -> ExternalLinks.RUNNER_ANDROID_RELEASES_URL
                        ReleaseChannel.Nightly -> ExternalLinks.RUNNER_ANDROID_NIGHTLY_RELEASE_URL
                    }
                    AboutUpdateHeroCard(
                        state = updateState,
                        nowEpochMs = nowEpochMs,
                        onCheckForUpdates = { updateStore.checkNow() },
                        onDownloadUpdate = { updateStore.downloadUpdate() },
                        onCancelDownload = { updateStore.cancelDownload() },
                        onSkipVersion = { updateStore.skipAvailableVersion() },
                        onInstallUpdate = { updateStore.installReadyApk() },
                        onDiscardUpdate = { updateStore.discardDownloadedApk() },
                        onRetry = { updateStore.retry() },
                        onOpenReleaseNotes = { url -> ExternalLinks.openInCustomTab(context, url) },
                        onOpenReleases = {
                            ExternalLinks.openInCustomTab(context, fallbackReleasesUrl)
                        },
                    )
                }
            }
            item(key = "details_card") {
                RunnerCard {
                    if (updateState.enabled) {
                        InfoRow(stringResource(R.string.about_installed_version), updateState.detailsInstalledVersion)
                        if (localizedBuildValue != null) {
                            RunnerDivider()
                            InfoRow(stringResource(R.string.about_build), localizedBuildValue)
                        }
                        RunnerDivider()
                        InfoRow(stringResource(R.string.about_channel), channelLabel)
                        RunnerDivider()
                        InfoRow(stringResource(R.string.about_distribution), "GitHub Releases")
                    } else {
                        InfoRow(stringResource(R.string.about_application), stringResource(R.string.brand_runner_android))
                        RunnerDivider()
                        InfoRow(stringResource(R.string.about_version), updateState.detailsInstalledVersion)
                        if (localizedBuildValue != null) {
                            RunnerDivider()
                            InfoRow(stringResource(R.string.about_build), localizedBuildValue)
                        }
                        RunnerDivider()
                        InfoRow(stringResource(R.string.about_channel), channelLabel)
                    }
                    RunnerDivider()
                    InfoRow(stringResource(R.string.about_protocol), "v1 (Noise + CPace)")
                    RunnerDivider()
                    InfoRow(stringResource(R.string.about_license), "AGPLv3")
                }
            }
            item(key = "links_card") {
                RunnerCard {
                    if (updateState.enabled) {
                        LinkRow(stringResource(R.string.about_all_releases)) {
                            ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_ANDROID_RELEASES_URL)
                        }
                        RunnerDivider()
                    }
                    LinkRow(stringResource(R.string.about_android_github)) {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_ANDROID_URL)
                    }
                    RunnerDivider()
                    LinkRow(stringResource(R.string.about_desktop_github)) {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_DESKTOP_URL)
                    }
                }
            }
            item(key = "bottom_pad") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun localizedDownloadCta(release: ReleaseUpdate): String = when (release.channel) {
    ReleaseChannel.Production -> stringResource(R.string.update_download_stable, requireNotNull(release.version).tagName)
    ReleaseChannel.Nightly -> stringResource(R.string.update_download_nightly, requireNotNull(release.nightlyVersion).displayLabel)
}

@Composable
private fun localizedInstallCta(release: ReleaseUpdate): String = when (release.channel) {
    ReleaseChannel.Production -> stringResource(R.string.update_install_stable, requireNotNull(release.version).tagName)
    ReleaseChannel.Nightly -> stringResource(R.string.update_install_nightly, requireNotNull(release.nightlyVersion).displayLabel)
}

@Composable
private fun localizedSkipCta(release: ReleaseUpdate): String = when (release.channel) {
    ReleaseChannel.Production -> stringResource(R.string.update_skip, requireNotNull(release.version).tagName)
    ReleaseChannel.Nightly -> stringResource(R.string.update_skip, requireNotNull(release.nightlyVersion).shortSha)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutUpdateHeroCard(
    state: UpdateUiState,
    nowEpochMs: Long,
    onCheckForUpdates: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onCancelDownload: () -> Unit,
    onSkipVersion: () -> Unit,
    onInstallUpdate: () -> Unit,
    onDiscardUpdate: () -> Unit,
    onRetry: () -> Unit,
    onOpenReleaseNotes: (String) -> Unit,
    onOpenReleases: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val stage = state.stage
    val borderColor = when (stage) {
        is UpdateStage.Available,
        is UpdateStage.Downloading,
        is UpdateStage.Verifying,
        is UpdateStage.ReadyToInstall,
        is UpdateStage.Skipped,
        -> colors.accentBorder
        is UpdateStage.Failed -> colors.dangerBorder
        is UpdateStage.UpToDate,
        is UpdateStage.Checking,
        -> colors.line
    }

    RunnerCard(borderColor = borderColor) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RunnerBrandMark(size = 44.dp, alwaysDarkTile = true)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Runner Android",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val isNightly = state.channel == ReleaseChannel.Nightly
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.raised)
                                .padding(
                                    horizontal = if (isNightly) 6.dp else 7.dp,
                                    vertical = 2.dp,
                                ),
                        ) {
                            if (isNightly) {
                                val shaText = state.installedBuildSha ?: "dev"
                                val baseStyle = MaterialTheme.typography.labelMedium
                                Text(
                                    text = buildAnnotatedString {
                                        append("Nightly (")
                                        withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) {
                                            append(shaText)
                                        }
                                        append(")")
                                    },
                                    style = baseStyle.copy(
                                        fontSize = (baseStyle.fontSize.value - 0.5f).sp,
                                    ),
                                    color = colors.fg2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            } else {
                                Text(
                                    text = state.aboutHeroInstalledPill,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.fg2,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    UpdateHeroStatusRow(
                        stage = stage,
                        lastCheckedEpochMs = state.lastCheckedEpochMs,
                        nowEpochMs = nowEpochMs,
                    )
                }
            }

            when (stage) {
                is UpdateStage.UpToDate -> {
                    UpdateActionButton(
                        text = stringResource(R.string.update_check_button),
                        leadingIcon = RunnerIcons.Refresh,
                        leadingIconTint = colors.fg,
                        height = 44.dp,
                        cornerRadius = 12.dp,
                        onClick = onCheckForUpdates,
                    )
                }

                is UpdateStage.Checking -> {
                    UpdateActionButton(
                        text = stringResource(R.string.update_checking_button),
                        enabled = false,
                        height = 44.dp,
                        cornerRadius = 12.dp,
                        borderColor = colors.line,
                        textColor = colors.fg3,
                        leadingContent = { AccentSpinner(size = 15.dp) },
                        onClick = {},
                    )
                }

                is UpdateStage.Available -> {
                    UpdateAccentPrimaryButton(
                        text = localizedDownloadCta(stage.release),
                        icon = RunnerIcons.Download,
                        onClick = onDownloadUpdate,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UpdateActionButton(
                            text = localizedSkipCta(stage.release),
                            leadingIcon = RunnerIcons.BellOff,
                            leadingIconTint = colors.fg2,
                            modifier = Modifier.weight(1f),
                            onClick = onSkipVersion,
                        )
                        UpdateActionButton(
                            text = stringResource(R.string.update_release_notes),
                            trailingIcon = RunnerIcons.ExternalLink,
                            trailingIconTint = colors.fg2,
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenReleaseNotes(stage.release.htmlUrl) },
                        )
                    }
                }

                is UpdateStage.Downloading -> {
                    val total = stage.totalBytes?.takeIf { it > 0L }
                    val fraction = if (total != null) {
                        (stage.downloadedBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    } else {
                        null
                    }
                    val leftReadout = if (total != null) {
                        stringResource(
                            R.string.update_bytes_of,
                            UpdateStore.formatByteSize(stage.downloadedBytes),
                            UpdateStore.formatByteSize(total),
                        )
                    } else {
                        UpdateStore.formatByteSize(stage.downloadedBytes)
                    }
                    val rightReadout = fraction?.let { "${(it * 100f).toInt()}%" }

                    UpdateProgressBlock(
                        fraction = fraction,
                        leftLabel = leftReadout,
                        rightLabel = rightReadout,
                    )
                    UpdateActionButton(
                        text = stringResource(R.string.update_cancel_download),
                        leadingIcon = RunnerIcons.Close,
                        leadingIconTint = colors.fg2,
                        onClick = onCancelDownload,
                    )
                }

                is UpdateStage.Verifying -> {
                    UpdateProgressBlock(
                        fraction = 1f,
                        leftLabel = stringResource(R.string.update_verifying_checksums),
                        rightLabel = "100%",
                    )
                    UpdateActionButton(
                        text = stringResource(R.string.update_verifying_button),
                        enabled = false,
                        borderColor = colors.line,
                        textColor = colors.fg3,
                        onClick = {},
                    )
                }

                is UpdateStage.ReadyToInstall -> {
                    UpdateAccentPrimaryButton(
                        text = localizedInstallCta(stage.release),
                        icon = RunnerIcons.PackageCheck,
                        onClick = onInstallUpdate,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UpdateActionButton(
                            text = stringResource(R.string.common_discard),
                            leadingIcon = RunnerIcons.Trash2,
                            leadingIconTint = colors.fg2,
                            modifier = Modifier.weight(1f),
                            onClick = onDiscardUpdate,
                        )
                        UpdateActionButton(
                            text = stringResource(R.string.update_release_notes),
                            trailingIcon = RunnerIcons.ExternalLink,
                            trailingIconTint = colors.fg2,
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenReleaseNotes(stage.release.htmlUrl) },
                        )
                    }
                }

                is UpdateStage.Skipped -> {
                    UpdateAccentPrimaryButton(
                        text = localizedDownloadCta(stage.release),
                        icon = RunnerIcons.Download,
                        onClick = onDownloadUpdate,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = RunnerIcons.BellOff,
                                contentDescription = null,
                                tint = colors.fg2,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = stringResource(R.string.update_skipped_caption),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        UpdateActionButton(
                            text = stringResource(R.string.update_release_notes),
                            trailingIcon = RunnerIcons.ExternalLink,
                            trailingIconTint = colors.fg2,
                            fillWidth = false,
                            horizontalPadding = 12.dp,
                            onClick = { onOpenReleaseNotes(stage.release.htmlUrl) },
                        )
                    }
                }

                is UpdateStage.Failed -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UpdateActionButton(
                            text = stringResource(R.string.common_try_again),
                            leadingIcon = RunnerIcons.Refresh,
                            leadingIconTint = colors.fg,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            onClick = onRetry,
                        )
                        UpdateActionButton(
                            text = stringResource(R.string.update_releases_short),
                            trailingIcon = RunnerIcons.ExternalLink,
                            trailingIconTint = colors.fg2,
                            backgroundColor = colors.bg,
                            textColor = colors.fg2,
                            fillWidth = false,
                            horizontalPadding = 13.dp,
                            onClick = onOpenReleases,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateHeroStatusRow(
    stage: UpdateStage,
    lastCheckedEpochMs: Long,
    nowEpochMs: Long,
) {
    val colors = RunnerThemeTokens.colors
    val appLocale = LocalAppLocale.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (stage) {
            is UpdateStage.UpToDate -> {
                val statusText = if (lastCheckedEpochMs > 0L) {
                    stringResource(
                        R.string.update_status_up_to_date_checked,
                        AppLocale.formatRelativeAge(lastCheckedEpochMs, nowEpochMs, appLocale),
                    )
                } else {
                    stringResource(R.string.update_status_up_to_date)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            is UpdateStage.Checking -> {
                Text(
                    text = stringResource(R.string.update_status_checking),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            is UpdateStage.Available,
            is UpdateStage.Skipped,
            -> {
                val release = if (stage is UpdateStage.Available) stage.release else (stage as UpdateStage.Skipped).release
                val sizeSuffix = release.apkSizeBytes.takeIf { it > 0L }?.let { " · ${UpdateStore.formatByteSize(it)}" }.orEmpty()
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(colors.accent),
                )
                Text(
                    text = stringResource(R.string.update_status_available, release.displayVersion, sizeSuffix),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            is UpdateStage.Downloading -> {
                Text(
                    text = stringResource(R.string.update_status_downloading, stage.release.displayVersion),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            is UpdateStage.Verifying -> {
                AccentSpinner(size = 13.dp, strokeWidth = 1.6.dp)
                Text(
                    text = stringResource(R.string.update_status_verifying),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            is UpdateStage.ReadyToInstall -> {
                Icon(
                    imageVector = RunnerIcons.ShieldCheck,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.update_status_ready, stage.release.displayVersion),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            is UpdateStage.Failed -> {
                val localizedFailure = when (stage.failureKind) {
                    UpdateFailureKind.NotCached -> stringResource(R.string.update_err_not_cached)
                    UpdateFailureKind.OpenInstallerFailed -> stringResource(R.string.update_err_open_installer)
                    UpdateFailureKind.OfflineOrRateLimited -> stringResource(R.string.update_err_offline_or_rate_limited)
                    UpdateFailureKind.HttpError -> stage.httpStatusCode?.let {
                        stringResource(R.string.update_err_http, it)
                    } ?: stage.message
                    UpdateFailureKind.InvalidMetadata -> stringResource(R.string.update_err_invalid_metadata)
                    UpdateFailureKind.ChecksumMismatch -> stringResource(R.string.update_err_checksum_mismatch)
                    UpdateFailureKind.CheckUntrustedRedirect -> stringResource(R.string.update_err_check_untrusted_redirect)
                    UpdateFailureKind.DownloadUntrustedRedirect -> stringResource(R.string.update_err_download_untrusted_redirect)
                    UpdateFailureKind.CachedFileUnavailable -> stringResource(R.string.update_err_cached_file_unavailable)
                    UpdateFailureKind.NetworkInterrupted -> stringResource(R.string.update_err_network_interrupted)
                    null -> stage.message
                }
                Text(
                    text = localizedFailure,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.dangerText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun UpdateProgressBlock(
    fraction: Float?,
    leftLabel: String,
    rightLabel: String?,
) {
    val colors = RunnerThemeTokens.colors
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val barShape = RoundedCornerShape(3.dp)
        if (fraction != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(barShape)
                    .background(colors.raised),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(barShape)
                        .background(colors.accent),
                )
            }
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(barShape),
                color = colors.accent,
                trackColor = colors.raised,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = leftLabel,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Normal,
                ),
                color = colors.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!rightLabel.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = rightLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = colors.accentText,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun UpdateAccentPrimaryButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = RunnerThemeTokens.colors
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(shape)
            .background(colors.accentButtonBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accentInk,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.accentInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun UpdateActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillWidth: Boolean = true,
    height: Dp = 38.dp,
    cornerRadius: Dp = 10.dp,
    horizontalPadding: Dp = 10.dp,
    backgroundColor: Color = RunnerThemeTokens.colors.raised,
    borderColor: Color = RunnerThemeTokens.colors.lineStrong,
    textColor: Color = RunnerThemeTokens.colors.fg,
    fontWeight: FontWeight = FontWeight.Medium,
    leadingIcon: ImageVector? = null,
    leadingIconTint: Color = RunnerThemeTokens.colors.fg2,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingIcon: ImageVector? = null,
    trailingIconTint: Color = RunnerThemeTokens.colors.fg2,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Row(
        modifier = modifier
            .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
            .height(height)
            .clip(shape)
            .background(backgroundColor)
            .border(1.dp, borderColor, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingContent != null) {
            leadingContent()
            Spacer(modifier = Modifier.width(7.dp))
        } else if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = leadingIconTint,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = fontWeight),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (trailingIcon != null) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = trailingIconTint,
                modifier = Modifier.size(13.dp),
            )
        }
    }
}

@Composable
fun SettingsHelpScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val colors = RunnerThemeTokens.colors
    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = stringResource(R.string.settings_help_title), onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                RunnerCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.help_pairing_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = stringResource(R.string.help_pairing_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                        )
                    }
                }
            }
            item {
                RunnerCard {
                    LinkRow(stringResource(R.string.help_report_issue)) {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_ANDROID_ISSUES_URL)
                    }
                    RunnerDivider()
                    LinkRow(stringResource(R.string.help_get_desktop)) {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_DESKTOP_URL)
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.fg2,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun LinkRow(title: String, onClick: () -> Unit) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = colors.fg)
        Icon(RunnerIcons.ExternalLink, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
    }
}
