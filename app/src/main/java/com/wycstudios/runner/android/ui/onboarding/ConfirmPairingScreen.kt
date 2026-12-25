package com.wycstudios.runner.android.ui.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.OriginValidationError
import com.wycstudios.runner.android.models.OriginValidationException
import com.wycstudios.runner.android.models.PairingLink
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.ui.components.BannerTone
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerStatusBanner
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.i18n.LocalValidationMessages
import com.wycstudios.runner.android.ui.i18n.LocalValidationStrings
import com.wycstudios.runner.android.ui.permissions.LocalNetworkPermission
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

@Composable
fun ConfirmPairingScreen(
    requestId: Long,
    link: PairingLink,
    expectedFingerprint: String?,
    alreadyPaired: Boolean,
    isSignedIn: Boolean,
    onBack: () -> Unit,
    onPasteDifferentLink: () -> Unit,
    onSignIn: () -> Unit,
    onPair: suspend (PairingLink) -> Result<Computer>,
    onPairedSuccess: (Computer) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val validationStrings = remember(resources) { LocalValidationStrings.fromResources(resources) }
    val scope = rememberCoroutineScope()
    var pairing by remember(requestId) { mutableStateOf(false) }
    var errorMessage by remember(requestId) { mutableStateOf<String?>(null) }
    var originValidationError by remember(requestId) { mutableStateOf<OriginValidationError?>(null) }
    var isLockedError by remember(requestId) { mutableStateOf(false) }
    var hasLanGrant by remember(requestId) { mutableStateOf(LocalNetworkPermission.hasGrant(context)) }
    var askedLanPermission by remember(requestId) { mutableStateOf(false) }
    var lanDenied by remember(requestId) { mutableStateOf(false) }
    var pendingPermissionRequestId by remember(requestId) { mutableStateOf<Long?>(null) }

    LifecycleResumeEffect(requestId) {
        val granted = LocalNetworkPermission.hasGrant(context)
        hasLanGrant = granted
        if (granted) lanDenied = false
        onPauseOrDispose { }
    }

    val displayName = link.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.confirm_pair_default_computer)
    val routes = link.routes()
    val relayLabel = stringResource(R.string.route_runner_relay)
    val primaryEndpointText = buildList {
        link.lanEndpoint()?.let { add(it.formatHostPort()) }
        link.tailscaleEndpoint()?.let { add(it.formatHostPort()) }
        if (link.relayHostId != null) add(relayLabel)
    }.joinToString(" · ")
    val fingerprintMismatch = expectedFingerprint != null && expectedFingerprint != link.fingerprint
    val needsHubSignIn = link.lan == null && link.tailscale == null && link.relayHostId != null && !isSignedIn
    val hasNonLanRoute = link.tailscale != null || (link.relayHostId != null && isSignedIn)
    val needsLanPermission = link.lan != null && !hasLanGrant

    fun runPairing(effectiveLink: PairingLink) {
        if (pairing) return
        val capturedRequestId = requestId
        errorMessage = null
        originValidationError = null
        isLockedError = false
        pairing = true
        scope.launch {
            val res = onPair(effectiveLink)
            pairing = false
            if (capturedRequestId != requestId) return@launch
            res.fold(
                onSuccess = { computer -> onPairedSuccess(computer) },
                onFailure = { err ->
                    val originErr = (err as? OriginValidationException)?.error
                    originValidationError = originErr
                    isLockedError = LocalValidationMessages.isPairingPinLocked(err)
                    errorMessage = LocalValidationMessages.resolvePairingAttemptError(
                        originError = originErr,
                        rawMessage = err.message,
                        fallback = resources.getString(R.string.confirm_pair_failed_fallback),
                        strings = validationStrings,
                    )
                },
            )
        }
    }

    val lanPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val originatedHere = pendingPermissionRequestId == requestId
        pendingPermissionRequestId = null
        askedLanPermission = true
        hasLanGrant = granted
        if (granted) {
            lanDenied = false
            if (originatedHere) {
                runPairing(link)
            }
        } else {
            lanDenied = true
        }
    }

    fun requestLanPermissionOrSettings() {
        if (pairing) return
        if (askedLanPermission && !LocalNetworkPermission.shouldShowRationale(context)) {
            LocalNetworkPermission.openAppSettings(context)
        } else {
            pendingPermissionRequestId = requestId
            lanPermissionLauncher.launch(LocalNetworkPermission.PERMISSION)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(
            title = stringResource(R.string.confirm_pair_title),
            onBack = onBack,
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            RunnerSectionLabel(text = stringResource(R.string.confirm_pair_destination))

            RunnerCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.raised),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Monitor,
                            contentDescription = null,
                            tint = colors.fg2,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.fg,
                            )
                            for (route in routes) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(colors.accentTint)
                                        .border(1.dp, colors.accentBorder, RoundedCornerShape(999.dp))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = routeBadgeLabel(route),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.accent,
                                    )
                                }
                            }
                        }
                        Text(
                            text = primaryEndpointText,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = colors.fg2,
                        )
                    }
                }

                RunnerDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.confirm_pair_fingerprint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.fg2,
                    )
                    Text(
                        text = link.fingerprint,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = colors.fg,
                    )
                }

                RunnerDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.confirm_pair_validity),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.fg2,
                    )
                    Text(
                        text = stringResource(R.string.confirm_pair_validity_value),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg,
                    )
                }
            }

            Text(
                text = if (alreadyPaired) {
                    stringResource(R.string.confirm_pair_already_paired)
                } else {
                    stringResource(R.string.confirm_pair_new_hint, displayName)
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            if (fingerprintMismatch) {
                RunnerStatusBanner(
                    title = stringResource(R.string.confirm_pair_mismatch_title),
                    body = stringResource(R.string.confirm_pair_mismatch_body),
                    tone = BannerTone.Warning,
                    icon = RunnerIcons.ShieldAlert,
                )
            }

            if (needsHubSignIn) {
                RunnerStatusBanner(
                    title = stringResource(R.string.confirm_pair_relay_signin_title),
                    body = stringResource(R.string.confirm_pair_relay_signin_body),
                    tone = BannerTone.Warning,
                    icon = RunnerIcons.Cloud,
                    primaryActionLabel = stringResource(R.string.hub_sign_in_title),
                    onPrimaryAction = onSignIn,
                )
            }

            if (needsLanPermission && lanDenied && !pairing) {
                val settingsFallback = askedLanPermission && !LocalNetworkPermission.shouldShowRationale(context)
                RunnerStatusBanner(
                    title = stringResource(R.string.confirm_pair_lan_denied_title),
                    body = if (hasNonLanRoute) {
                        stringResource(R.string.confirm_pair_lan_denied_fallback_body)
                    } else {
                        stringResource(
                            R.string.confirm_pair_lan_denied_only_body,
                            link.lanEndpoint()?.formatHostPort() ?: stringResource(R.string.common_this_computer),
                        )
                    },
                    tone = BannerTone.Warning,
                    icon = RunnerIcons.WifiOff,
                    primaryActionLabel = if (settingsFallback) {
                        stringResource(R.string.perm_open_app_settings)
                    } else {
                        stringResource(R.string.perm_allow_local_network)
                    },
                    onPrimaryAction = { requestLanPermissionOrSettings() },
                    secondaryActionLabel = if (hasNonLanRoute) stringResource(R.string.confirm_pair_use_fallback) else null,
                    onSecondaryAction = if (hasNonLanRoute) {
                        { runPairing(link) }
                    } else null,
                )
            }

            if (pairing) {
                RunnerStatusBanner(
                    title = stringResource(R.string.confirm_pair_in_progress_title),
                    body = stringResource(R.string.confirm_pair_in_progress_body, displayName),
                    tone = BannerTone.Neutral,
                    icon = RunnerIcons.ShieldCheck,
                )
            }

            val resolvedError = originValidationError?.let {
                LocalValidationMessages.formatOriginValidationError(it, validationStrings)
            } ?: errorMessage
            if (resolvedError != null) {
                RunnerStatusBanner(
                    title = if (isLockedError) {
                        stringResource(R.string.confirm_pair_locked_title)
                    } else {
                        stringResource(R.string.confirm_pair_failed_title, displayName)
                    },
                    body = resolvedError,
                    tone = if (isLockedError) BannerTone.Danger else BannerTone.Warning,
                    icon = if (isLockedError) RunnerIcons.Lock else RunnerIcons.WifiOff,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RunnerPrimaryButton(
                text = if (pairing) {
                    stringResource(R.string.confirm_pair_button_pairing)
                } else {
                    stringResource(R.string.confirm_pair_button)
                },
                icon = RunnerIcons.ShieldCheck,
                enabled = !pairing && !needsHubSignIn,
                onClick = {
                    if (needsLanPermission) {
                        requestLanPermissionOrSettings()
                    } else {
                        runPairing(link)
                    }
                },
            )
            Text(
                text = when {
                    RouteKind.Tailscale in routes && RouteKind.Lan !in routes ->
                        stringResource(R.string.confirm_pair_e2e_tailscale)
                    RouteKind.Lan in routes ->
                        stringResource(R.string.confirm_pair_e2e_lan)
                    else ->
                        stringResource(R.string.confirm_pair_e2e_relay)
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg3,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.confirm_pair_paste_different),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.accent,
                modifier = Modifier
                    .clickable(enabled = !pairing, onClick = onPasteDifferentLink)
                    .padding(vertical = 4.dp, horizontal = 8.dp),
            )
            Spacer(modifier = Modifier.height(2.dp))
        }
    }
}

@Composable
private fun routeBadgeLabel(route: RouteKind): String = when (route) {
    RouteKind.Lan -> stringResource(R.string.route_lan)
    RouteKind.Tailscale -> stringResource(R.string.route_tailscale)
    RouteKind.Relay -> stringResource(R.string.route_relay)
}
