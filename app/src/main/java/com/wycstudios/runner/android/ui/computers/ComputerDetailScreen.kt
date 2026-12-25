package com.wycstudios.runner.android.ui.computers

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.DEFAULT_DIRECT_PORT
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectEndpointTestResult
import com.wycstudios.runner.android.models.DirectEndpointValidationError
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.components.BannerTone
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerStatusBanner
import com.wycstudios.runner.android.ui.components.RunnerSwitch
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.components.platformIcon
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.i18n.LocalAppLocale
import com.wycstudios.runner.android.ui.i18n.LocalValidationMessages
import com.wycstudios.runner.android.ui.i18n.LocalValidationStrings
import com.wycstudios.runner.android.ui.onboarding.ExternalLinks
import com.wycstudios.runner.android.ui.permissions.LocalNetworkPermission
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComputerDetailScreen(
    fingerprint: String,
    hosts: Hosts,
    preferencesStore: PreferencesStore,
    isSignedIn: Boolean,
    onBack: () -> Unit,
    onScanQrForComputer: () -> Unit,
    onRepairWithPin: (relayHostId: String, name: String) -> Unit,
    onForgotten: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val appLocale = LocalAppLocale.current
    val routeStrings = remember(context) { RouteControlStrings.fromContext(context) }
    val scope = rememberCoroutineScope()
    val computers by hosts.computers.collectAsState()
    val prefs by preferencesStore.preferences.collectAsState()
    val activeConnPair by hosts.activeConnectionState.collectAsState()

    val computer = computers.firstOrNull { it.fingerprint == fingerprint }
    val activeConn = if (activeConnPair.first == fingerprint) activeConnPair.second else null

    var editingRoute by remember { mutableStateOf<RouteKind?>(null) }
    var confirmForget by remember { mutableStateOf(false) }
    var forgetError by remember { mutableStateOf<String?>(null) }
    var copiedFingerprint by remember { mutableStateOf(false) }
    var hasLanGrant by remember { mutableStateOf(LocalNetworkPermission.hasGrant(context)) }
    var askedLanPermission by remember { mutableStateOf(false) }

    val lanPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        askedLanPermission = true
        hasLanGrant = granted
        if (granted) {
            hosts.requestOnLocalNetworkPermissionGranted()
        }
    }

    LifecycleResumeEffect(Unit) {
        val prev = hasLanGrant
        val now = LocalNetworkPermission.hasGrant(context)
        hasLanGrant = now
        if (!prev && now) {
            hosts.requestOnLocalNetworkPermissionGranted()
        }
        onPauseOrDispose { }
    }

    // Live drag-by-handle reordering state
    var localOrder by remember(computer?.routeOverride, prefs.defaultRoutePriority) {
        val projected = computer?.let {
            RouteControlProjector.project(it, activeConn, prefs.defaultRoutePriority, isSignedIn).orderedRoutes
        } ?: RouteKind.defaultPriority()
        mutableStateOf(projected)
    }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = "", onBack = onBack)

        if (computer == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.computers_not_found), color = colors.fg2)
            }
            return@Column
        }

        val projection = remember(computer, activeConn, prefs.defaultRoutePriority, isSignedIn, localOrder, hasLanGrant, routeStrings) {
            val base = RouteControlProjector.project(
                computer = computer,
                activeConnectionState = activeConn,
                globalDefaultPriority = prefs.defaultRoutePriority,
                isSignedIn = isSignedIn,
                hasLanPermission = hasLanGrant,
                strings = routeStrings,
            )
            val rowsByKind = base.rows.associateBy { it.kind }
            val orderedRows = localOrder.mapNotNull { rowsByKind[it] }
            base.copy(orderedRoutes = localOrder, rows = orderedRows)
        }

        val connected = activeConn as? HostConnectionState.Connected
        val rowHeightPx = with(LocalDensity.current) { 74.dp.toPx() }
        val activeDragFrom = draggingIndex
        val activeDragTo = if (activeDragFrom != null) {
            (activeDragFrom + (dragOffsetPx / rowHeightPx).roundToInt()).coerceIn(0, localOrder.lastIndex)
        } else {
            null
        }
        val previewOrder = if (activeDragFrom != null && activeDragTo != null && activeDragFrom != activeDragTo) {
            RouteControlProjector.moveRoute(localOrder, activeDragFrom, activeDragTo)
        } else {
            localOrder
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Hero header
            item(key = "hero") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(colors.panel)
                            .border(1.dp, colors.lineStrong, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = platformIcon(computer.info.platform),
                            contentDescription = null,
                            tint = colors.fg,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = computer.name,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.fg,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            connected != null -> colors.accent
                                            computer.isTurnedOff -> colors.fg3
                                            activeConn is HostConnectionState.Revoked -> colors.warn
                                            computer.online -> colors.accent
                                            else -> colors.fg3
                                        },
                                    ),
                            )
                            val statusText = when {
                                computer.isTurnedOff -> stringResource(R.string.conn_turned_off)
                                connected != null -> {
                                    val r = RouteControlProjector.shortLabel(connected.route, routeStrings)
                                    val rtt = connected.rttMs
                                    if (rtt != null) {
                                        stringResource(R.string.computers_status_connected_rtt, r, rtt)
                                    } else {
                                        stringResource(R.string.computers_status_connected, r)
                                    }
                                }
                                activeConn is HostConnectionState.Revoked -> stringResource(R.string.conn_access_revoked)
                                activeConn is HostConnectionState.Connecting -> stringResource(R.string.conn_connecting)
                                computer.online -> stringResource(R.string.conn_standby_reachable)
                                else -> {
                                    val age = AppLocale.formatRelativeOfflineAge(computer.lastSeenAt, language = appLocale)
                                    if (age != null) {
                                        stringResource(R.string.conn_offline_seen, age)
                                    } else {
                                        stringResource(R.string.conn_offline)
                                    }
                                }
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (connected != null) colors.accent else colors.fg2,
                            )
                        }
                        val hostMeta = listOfNotNull(
                            computer.info.runnerVersion.takeIf { it.isNotBlank() }?.let { "Runner $it" },
                            computer.info.platform.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (hostMeta.isNotEmpty()) {
                            Text(
                                text = hostMeta,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg3,
                            )
                        }
                    }
                }
            }

            // Active path strip
            item(key = "path_strip") {
                RunnerCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PathEndpointPill(
                            icon = RunnerIcons.Smartphone,
                            label = stringResource(R.string.computers_phone_short),
                            active = connected != null,
                        )
                        val middleLabel = when {
                            computer.isTurnedOff -> stringResource(R.string.conn_turned_off)
                            connected != null -> {
                                val r = RouteControlProjector.shortLabel(connected.route, routeStrings)
                                val rtt = connected.rttMs
                                if (rtt != null) {
                                    stringResource(R.string.computers_path_rtt, r, rtt)
                                } else {
                                    stringResource(R.string.computers_path_route, r)
                                }
                            }
                            else -> stringResource(R.string.conn_standby)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (connected != null) colors.accentTint else colors.raised)
                                .border(
                                    1.dp,
                                    if (connected != null) colors.accentBorder else colors.line,
                                    RoundedCornerShape(999.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = middleLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (connected != null) colors.accent else colors.fg2,
                            )
                        }
                        PathEndpointPill(
                            icon = platformIcon(computer.info.platform),
                            label = computer.name,
                            active = connected != null,
                        )
                    }
                }
            }

            if (!hasLanGrant && LocalNetworkPermission.isLanEnabledFor(computer)) {
                item(key = "lan_perm_detail_banner") {
                    val settingsFallback = askedLanPermission && !LocalNetworkPermission.shouldShowRationale(context)
                    RunnerStatusBanner(
                        title = stringResource(R.string.perm_lan_required_detail_title),
                        body = stringResource(
                            R.string.perm_lan_required_detail_body,
                            computer.lanEndpoint?.formatHostPort() ?: stringResource(R.string.perm_lan_endpoints_fallback),
                        ),
                        tone = BannerTone.Warning,
                        icon = RunnerIcons.WifiOff,
                        primaryActionLabel = if (settingsFallback) {
                            stringResource(R.string.perm_open_app_settings)
                        } else {
                            stringResource(R.string.perm_allow_local_network)
                        },
                        onPrimaryAction = {
                            if (settingsFallback) {
                                LocalNetworkPermission.openAppSettings(context)
                            } else {
                                lanPermissionLauncher.launch(LocalNetworkPermission.PERMISSION)
                            }
                        },
                    )
                }
            }

            if (activeConn is HostConnectionState.Revoked) {
                item(key = "revoked_banner") {
                    RunnerStatusBanner(
                        title = stringResource(R.string.computers_revoked_title, computer.name),
                        body = stringResource(R.string.computers_revoked_body),
                        tone = BannerTone.Warning,
                        icon = RunnerIcons.ShieldAlert,
                        primaryActionLabel = stringResource(R.string.computers_repair_qr),
                        onPrimaryAction = onScanQrForComputer,
                        secondaryActionLabel = if (isSignedIn && computer.relayHostId != null) {
                            stringResource(R.string.computers_repair_pin)
                        } else null,
                        onSecondaryAction = if (isSignedIn && computer.relayHostId != null) {
                            { onRepairWithPin(computer.relayHostId, computer.name) }
                        } else null,
                    )
                }
            }

            // Routes section header + Reset
            item(key = "routes_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RunnerSectionLabel(
                        text = stringResource(R.string.computers_routes_section),
                        trailing = {
                            Text(
                                text = stringResource(R.string.computers_routes_reset),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.accent,
                                modifier = Modifier
                                    .clickable {
                                        localOrder = RouteKind.defaultPriority()
                                        hosts.requestResetRoutePolicy(fingerprint)
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        },
                    )

                    RunnerCard {
                        // Read-only numbered priority header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.computers_priority_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                            )
                            previewOrder.forEachIndexed { idx, kind ->
                                if (idx > 0) {
                                    Text("→", style = MaterialTheme.typography.bodySmall, color = colors.fg3)
                                }
                                val isActiveRoute = connected?.route == kind
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (isActiveRoute) colors.accentTint else colors.raised)
                                        .border(
                                            1.dp,
                                            if (isActiveRoute) colors.accentBorder else colors.line,
                                            RoundedCornerShape(8.dp),
                                        )
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "${idx + 1} ${RouteControlProjector.shortLabel(kind, routeStrings)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isActiveRoute) colors.accent else colors.fg2,
                                    )
                                }
                            }
                        }

                        RunnerDivider()

                        // Draggable route rows: translate smoothly during drag and commit order on release.
                        projection.rows.forEachIndexed { idx, row ->
                            if (idx > 0) RunnerDivider()
                            val isDragging = activeDragFrom == idx
                            val visualShiftY = when {
                                isDragging -> dragOffsetPx
                                activeDragFrom != null && activeDragTo != null && activeDragFrom < activeDragTo &&
                                    idx in (activeDragFrom + 1)..activeDragTo -> -rowHeightPx
                                activeDragFrom != null && activeDragTo != null && activeDragFrom > activeDragTo &&
                                    idx in activeDragTo until activeDragFrom -> rowHeightPx
                                else -> 0f
                            }
                            RouteRowItem(
                                row = row,
                                modifier = Modifier
                                    .zIndex(if (isDragging) 1f else 0f)
                                    .graphicsLayer {
                                        translationY = visualShiftY
                                    },
                                handleModifier = Modifier.pointerInput(idx, localOrder) {
                                    detectVerticalDragGestures(
                                        onDragStart = {
                                            draggingIndex = idx
                                            dragOffsetPx = 0f
                                        },
                                        onVerticalDrag = { change, dragAmount ->
                                            change.consume()
                                            val maxUp = -idx * rowHeightPx
                                            val maxDown = (localOrder.lastIndex - idx) * rowHeightPx
                                            dragOffsetPx = (dragOffsetPx + dragAmount).coerceIn(maxUp, maxDown)
                                        },
                                        onDragEnd = {
                                            val from = draggingIndex
                                            val to = from?.let {
                                                (it + (dragOffsetPx / rowHeightPx).roundToInt())
                                                    .coerceIn(0, localOrder.lastIndex)
                                            }
                                            draggingIndex = null
                                            dragOffsetPx = 0f
                                            if (from != null && to != null && from != to) {
                                                val committed = RouteControlProjector.moveRoute(localOrder, from, to)
                                                localOrder = committed
                                                hosts.requestReorderRoutes(fingerprint, committed)
                                            }
                                        },
                                        onDragCancel = {
                                            draggingIndex = null
                                            dragOffsetPx = 0f
                                        },
                                    )
                                },
                                onTapRow = {
                                    if (row.editable) editingRoute = row.kind
                                },
                                onToggle = { checked ->
                                    if (row.kind == RouteKind.Lan && checked && !hasLanGrant) {
                                        lanPermissionLauncher.launch(LocalNetworkPermission.PERMISSION)
                                    }
                                    hosts.requestSetRouteEnabled(fingerprint, row.kind, checked)
                                },
                            )
                        }

                        RunnerDivider()

                        // Independent Turned off switch
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (projection.isTurnedOff) colors.warnTint else colors.raised),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = RunnerIcons.PowerOff,
                                    contentDescription = null,
                                    tint = if (projection.isTurnedOff) colors.warn else colors.fg2,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.conn_turned_off),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.fg,
                                )
                                Text(
                                    text = stringResource(R.string.computers_turned_off_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg2,
                                )
                            }
                            RunnerSwitch(
                                checked = projection.isTurnedOff,
                                onCheckedChange = { checked ->
                                    hosts.requestSetTurnedOff(fingerprint, checked)
                                },
                            )
                        }
                    }

                    Text(
                        text = stringResource(R.string.computers_routes_drag_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg3,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            // Re-pair / update routes via QR
            item(key = "scan_qr_row") {
                RunnerCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onScanQrForComputer)
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(RunnerIcons.QrCode, null, tint = colors.accent, modifier = Modifier.size(18.dp))
                        Text(
                            text = stringResource(R.string.computers_scan_or_paste),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.accent,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // Pairing info & Forget
            item(key = "pairing_section") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RunnerSectionLabel(text = stringResource(R.string.computers_pairing_section))
                    RunnerCard {
                        val pairedDateLabel = remember(computer.pairedAt, appLocale) {
                            AppLocale.formatPairedDate(computer.pairedAt, language = appLocale)
                        }
                        if (pairedDateLabel != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.computers_paired_date),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.fg2,
                                )
                                Text(
                                    text = pairedDateLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg,
                                )
                            }
                            RunnerDivider()
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    ExternalLinks.copyToClipboard(
                                        context,
                                        resources.getString(R.string.common_clipboard_fingerprint_label),
                                        computer.fingerprint,
                                    )
                                    copiedFingerprint = true
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (copiedFingerprint) {
                                    stringResource(R.string.computers_fingerprint_copied)
                                } else {
                                    stringResource(R.string.confirm_pair_fingerprint)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.fg2,
                            )
                            Text(
                                text = computer.fingerprint,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = colors.fg,
                            )
                        }
                        if (isSignedIn && computer.relayHostId != null) {
                            RunnerDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onRepairWithPin(computer.relayHostId, computer.name) }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.computers_repair_six_digit_pin),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.fg,
                                )
                                Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
                            }
                        }
                        RunnerDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { confirmForget = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(RunnerIcons.MinusCircle, null, tint = colors.danger, modifier = Modifier.size(18.dp))
                            Text(
                                text = stringResource(R.string.computers_forget_action, computer.name),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.danger,
                            )
                        }
                    }
                    if (forgetError != null) {
                        Text(forgetError!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                    }
                }
            }

            item(key = "bottom_pad") { Spacer(modifier = Modifier.height(16.dp)) }
        }

        // Manual endpoint editor with verified Test & Save
        val routeToEdit = editingRoute
        if (routeToEdit != null) {
            val initialEndpoint = when (routeToEdit) {
                RouteKind.Lan -> computer.lanEndpoint
                RouteKind.Tailscale -> computer.tailscaleEndpoint
                RouteKind.Relay -> null
            }
            ManualEndpointEditorSheet(
                route = routeToEdit,
                initialEndpoint = initialEndpoint,
                hasLanGrant = hasLanGrant,
                onLanGrantChanged = { granted ->
                    hasLanGrant = granted
                    if (granted) hosts.requestOnLocalNetworkPermissionGranted()
                },
                onDismiss = { editingRoute = null },
                onTestAndSave = { addr, port ->
                    hosts.testAndSaveDirectEndpoint(fingerprint, routeToEdit, addr, port)
                },
            )
        }

        if (confirmForget) {
            AlertDialog(
                onDismissRequest = { confirmForget = false },
                containerColor = colors.panel,
                titleContentColor = colors.fg,
                textContentColor = colors.fg2,
                title = { Text(stringResource(R.string.computers_forget_title, computer.name)) },
                text = {
                    Text(stringResource(R.string.computers_forget_body, computer.name))
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmForget = false
                            forgetError = null
                            scope.launch {
                                val res = hosts.forgetComputer(fingerprint)
                                res.fold(
                                    onSuccess = { onForgotten() },
                                    onFailure = {
                                        forgetError = it.message ?: resources.getString(R.string.computers_forget_failed)
                                    },
                                )
                            }
                        },
                    ) {
                        Text(stringResource(R.string.computers_forget_confirm), color = colors.danger)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmForget = false }) {
                        Text(stringResource(R.string.common_cancel), color = colors.fg2)
                    }
                },
            )
        }
    }
}

@Composable
private fun PathEndpointPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(colors.raised)
            .border(1.dp, if (active) colors.accentBorder else colors.line, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = if (active) colors.accent else colors.fg2, modifier = Modifier.size(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RouteRowItem(
    row: RouteRowModel,
    modifier: Modifier = Modifier,
    handleModifier: Modifier,
    onTapRow: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val icon = when (row.kind) {
        RouteKind.Lan -> RunnerIcons.Wifi
        RouteKind.Tailscale -> RunnerIcons.Network
        RouteKind.Relay -> RunnerIcons.Cloud
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = row.editable, onClick = onTapRow)
            .padding(start = 8.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = handleModifier
                .size(width = 28.dp, height = 40.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = RunnerIcons.GripVertical,
                contentDescription = stringResource(R.string.computers_reorder_cd, row.title),
                tint = colors.fg3,
                modifier = Modifier.size(16.dp),
            )
        }

        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (row.badgeActive) colors.accentTint else colors.raised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (row.badgeActive) colors.accent else colors.fg2,
                modifier = Modifier.size(16.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.fg,
                    maxLines = 1,
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            when {
                                row.badgeActive -> colors.accentTint
                                row.badgeWarning -> colors.warnTint
                                else -> colors.raised
                            },
                        )
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = row.badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            row.badgeActive -> colors.accent
                            row.badgeWarning -> colors.warn
                            else -> colors.fg2
                        },
                    )
                }
            }
            Text(
                text = row.subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = if (row.editable) FontFamily.Monospace else FontFamily.Default,
                ),
                color = colors.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        RunnerSwitch(
            checked = row.enabled,
            onCheckedChange = onToggle,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManualEndpointEditorSheet(
    route: RouteKind,
    initialEndpoint: DirectEndpoint?,
    hasLanGrant: Boolean,
    onLanGrantChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit,
    onTestAndSave: suspend (String, Int) -> DirectEndpointTestResult,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val validationStrings = remember(resources) { LocalValidationStrings.fromResources(resources) }
    val appLocale = LocalAppLocale.current
    val routeStrings = remember(context) { RouteControlStrings.fromContext(context) }
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf(initialEndpoint?.address ?: "") }
    var portText by remember { mutableStateOf((initialEndpoint?.port ?: DEFAULT_DIRECT_PORT).toString()) }
    var testing by remember { mutableStateOf(false) }
    var feedbackError by remember { mutableStateOf<String?>(null) }
    var feedbackValidationError by remember { mutableStateOf<DirectEndpointValidationError?>(null) }
    var feedbackSuccess by remember { mutableStateOf<String?>(null) }
    var askedLanPerm by remember { mutableStateOf(false) }
    var lanDenied by remember { mutableStateOf(false) }

    fun runVerify() {
        val port = portText.toIntOrNull() ?: return
        testing = true
        feedbackError = null
        feedbackValidationError = null
        feedbackSuccess = null
        scope.launch {
            val result = onTestAndSave(address.trim(), port)
            testing = false
            when (result) {
                is DirectEndpointTestResult.Reachable -> {
                    feedbackSuccess = resources.getString(R.string.computers_editor_verified_rtt, result.rttMs)
                    onDismiss()
                }
                is DirectEndpointTestResult.Failed -> {
                    feedbackValidationError = result.validationError
                    feedbackError = LocalValidationMessages.formatDirectEndpointError(
                        validationError = result.validationError,
                        rawMessage = result.message,
                        strings = validationStrings,
                    )
                }
            }
        }
    }

    val sheetLanLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        askedLanPerm = true
        onLanGrantChanged(granted)
        if (granted) {
            lanDenied = false
            runVerify()
        } else {
            lanDenied = true
        }
    }

    val routeTitle = if (route == RouteKind.Lan) {
        stringResource(R.string.computers_editor_lan_title)
    } else {
        stringResource(R.string.computers_editor_ts_title)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = routeTitle,
                style = MaterialTheme.typography.titleLarge,
                color = colors.fg,
            )
            Text(
                text = stringResource(R.string.computers_editor_desc),
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
            )
            OutlinedTextField(
                value = address,
                onValueChange = {
                    address = it
                    feedbackError = null
                    feedbackSuccess = null
                },
                label = {
                    Text(
                        if (route == RouteKind.Lan) {
                            stringResource(R.string.computers_editor_lan_label)
                        } else {
                            stringResource(R.string.computers_editor_ts_label)
                        },
                    )
                },
                placeholder = { Text(if (route == RouteKind.Lan) "192.168.1.42" else "mac-studio.tail1a2b.ts.net") },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    color = colors.fg,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.lineStrong,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = portText,
                onValueChange = {
                    portText = it.filter { ch -> ch.isDigit() }.take(5)
                    feedbackError = null
                },
                label = { Text(stringResource(R.string.computers_editor_port_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    color = colors.fg,
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accent,
                    unfocusedBorderColor = colors.lineStrong,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            if (route == RouteKind.Lan && !hasLanGrant && lanDenied) {
                val settingsFallback = askedLanPerm && !LocalNetworkPermission.shouldShowRationale(context)
                RunnerStatusBanner(
                    title = stringResource(R.string.confirm_pair_lan_denied_title),
                    body = stringResource(R.string.perm_lan_denied_editor_body),
                    tone = BannerTone.Warning,
                    icon = RunnerIcons.WifiOff,
                    primaryActionLabel = if (settingsFallback) {
                        stringResource(R.string.perm_open_app_settings)
                    } else {
                        stringResource(R.string.perm_allow_local_network)
                    },
                    onPrimaryAction = {
                        if (settingsFallback) {
                            LocalNetworkPermission.openAppSettings(context)
                        } else {
                            sheetLanLauncher.launch(LocalNetworkPermission.PERMISSION)
                        }
                    },
                )
            }

            val resolvedFeedbackError = feedbackError?.let { raw ->
                LocalValidationMessages.formatDirectEndpointError(
                    validationError = feedbackValidationError,
                    rawMessage = raw,
                    strings = validationStrings,
                )
            }
            if (resolvedFeedbackError != null) {
                RunnerStatusBanner(
                    title = stringResource(R.string.computers_editor_verify_failed_title),
                    body = resolvedFeedbackError,
                    tone = BannerTone.Warning,
                    icon = RunnerIcons.WifiOff,
                )
            }
            if (feedbackSuccess != null) {
                RunnerStatusBanner(
                    title = stringResource(R.string.computers_editor_verified_title),
                    body = feedbackSuccess!!,
                    tone = BannerTone.Neutral,
                    icon = RunnerIcons.ShieldCheck,
                )
            }

            RunnerPrimaryButton(
                text = if (testing) {
                    stringResource(R.string.computers_editor_verifying)
                } else {
                    stringResource(R.string.computers_editor_test_save)
                },
                icon = RunnerIcons.ShieldCheck,
                enabled = !testing && address.isNotBlank() && portText.toIntOrNull() in 1..65535,
                onClick = {
                    if (route == RouteKind.Lan && !hasLanGrant) {
                        if (askedLanPerm && !LocalNetworkPermission.shouldShowRationale(context)) {
                            LocalNetworkPermission.openAppSettings(context)
                        } else {
                            sheetLanLauncher.launch(LocalNetworkPermission.PERMISSION)
                        }
                    } else {
                        runVerify()
                    }
                },
            )
            Spacer(modifier = Modifier.height(18.dp))
        }
    }
}
