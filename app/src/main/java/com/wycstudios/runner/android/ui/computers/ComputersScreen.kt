package com.wycstudios.runner.android.ui.computers

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.components.platformIcon
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.i18n.LocalAppLocale
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens

@Composable
fun ComputersScreen(
    hosts: Hosts,
    isSignedIn: Boolean,
    onBack: () -> Unit,
    onScanQr: () -> Unit,
    onOpenComputerDetail: (String) -> Unit,
    onPairWithPin: (Computer) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val computers by hosts.computers.collectAsState()
    val openHostFp by hosts.openSessionsHost.collectAsState()
    val activeConnPair by hosts.activeConnectionState.collectAsState()

    LaunchedEffect(Unit) {
        hosts.requestProbeStandbyHosts()
    }

    val paired = remember(computers) { computers.filter { it.paired } }
    val unpaired = remember(computers) { computers.filter { !it.paired } }
    val activeConn = if (activeConnPair.first == openHostFp) {
        activeConnPair.second
    } else {
        HostConnectionState.Disconnected
    }
    val mapProjection = remember(computers, openHostFp, activeConn) {
        ComputersMapProjector.project(computers, openHostFp, activeConn)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(
            title = stringResource(R.string.computers_title),
            onBack = onBack,
            trailing = {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(colors.accentTint)
                        .border(1.dp, colors.accentBorder, CircleShape)
                        .clickable(onClick = onScanQr),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = RunnerIcons.QrCode,
                        contentDescription = stringResource(R.string.computers_scan_qr_cd),
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "connection_map") {
                ConnectionMapCard(
                    projection = mapProjection,
                    isSignedIn = isSignedIn,
                    onOpenDetail = onOpenComputerDetail,
                    onPairWithPin = onPairWithPin,
                )
            }

            if (paired.isNotEmpty()) {
                item(key = "paired_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RunnerSectionLabel(text = stringResource(R.string.computers_section_paired))
                        RunnerCard {
                            paired.forEachIndexed { idx, comp ->
                                if (idx > 0) RunnerDivider()
                                PairedComputerRow(
                                    computer = comp,
                                    isActive = comp.fingerprint == openHostFp,
                                    activeConn = if (comp.fingerprint == openHostFp) activeConn else null,
                                    onClick = { onOpenComputerDetail(comp.fingerprint) },
                                )
                            }
                        }
                    }
                }
            }

            if (unpaired.isNotEmpty()) {
                item(key = "unpaired_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RunnerSectionLabel(text = stringResource(R.string.computers_section_not_paired))
                        RunnerCard {
                            unpaired.forEachIndexed { idx, comp ->
                                if (idx > 0) RunnerDivider()
                                UnpairedComputerRow(
                                    computer = comp,
                                    onPairWithPin = { onPairWithPin(comp) },
                                )
                            }
                        }
                    }
                }
            }

            if (paired.isEmpty() && unpaired.isEmpty()) {
                item(key = "empty_computers") {
                    RunnerCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.computers_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.fg,
                            )
                            Text(
                                text = stringResource(R.string.computers_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                            )
                            RunnerPrimaryButton(
                                text = stringResource(R.string.pair_pin_scan_instead),
                                icon = RunnerIcons.QrCode,
                                onClick = onScanQr,
                            )
                        }
                    }
                }
            }

            item(key = "bottom_spacer") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionMapCard(
    projection: ComputersMapProjection,
    isSignedIn: Boolean,
    onOpenDetail: (String) -> Unit,
    onPairWithPin: (Computer) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val routeStrings = remember(context) { RouteControlStrings.fromContext(context) }
    var showAllOffline by remember { mutableStateOf(false) }

    val activeNode = projection.activeNode
    val statusHeadline = if (activeNode != null) {
        stringResource(R.string.computers_phone_connected)
    } else {
        stringResource(R.string.computers_phone_standby)
    }
    val summaryParts = buildList {
        if (activeNode != null && activeNode.route != null) {
            add(stringResource(R.string.computers_summary_active, RouteControlProjector.shortLabel(activeNode.route, routeStrings)))
        }
        if (projection.standbyCount > 0) add(stringResource(R.string.computers_summary_standby, projection.standbyCount))
        if (projection.unpairedOnlineCount > 0) add(stringResource(R.string.computers_summary_unpaired, projection.unpairedOnlineCount))
        if (isEmpty()) add(stringResource(R.string.computers_summary_none))
    }.joinToString(" · ")

    RunnerCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (activeNode != null) colors.accent else colors.fg3),
                )
                Column {
                    Text(
                        text = statusHeadline,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.fg,
                    )
                    Text(
                        text = summaryParts,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg2,
                    )
                }
            }

            // Visual topology panel
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.sidebar)
                    .border(1.dp, colors.line, RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                val displayNodes = projection.reachableNodes.take(4)
                val accentColor = colors.accent
                val lineColor = colors.lineStrong

                if (displayNodes.isNotEmpty()) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val leftX = size.width * 0.34f
                        val phoneY = size.height * 0.45f
                        val rightX = size.width * 0.50f
                        val count = displayNodes.size
                        val slotH = size.height / count.coerceAtLeast(1)

                        displayNodes.forEachIndexed { idx, node ->
                            val targetY = slotH * idx + slotH * 0.5f
                            val isActiveNode = node.role == MapNodeRole.Active
                            val path = Path().apply {
                                moveTo(leftX, phoneY)
                                cubicTo(
                                    leftX + (rightX - leftX) * 0.45f,
                                    phoneY,
                                    leftX + (rightX - leftX) * 0.45f,
                                    targetY,
                                    rightX,
                                    targetY,
                                )
                            }
                            if (isActiveNode) {
                                drawPath(
                                    path = path,
                                    color = accentColor,
                                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                                )
                            } else {
                                drawPath(
                                    path = path,
                                    color = lineColor,
                                    style = Stroke(
                                        width = 1.4.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f),
                                    ),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Left phone node
                    Column(
                        modifier = Modifier
                            .weight(0.38f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.panel)
                            .border(
                                1.dp,
                                if (activeNode != null) colors.accentBorder else colors.lineStrong,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Smartphone,
                            contentDescription = null,
                            tint = if (activeNode != null) colors.accent else colors.fg2,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.computers_this_phone),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                            maxLines = 1,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            CapabilityChip(stringResource(R.string.route_lan), active = activeNode?.route == RouteKind.Lan)
                            CapabilityChip(stringResource(R.string.route_ts_short), active = activeNode?.route == RouteKind.Tailscale)
                            CapabilityChip(stringResource(R.string.route_relay), active = activeNode?.route == RouteKind.Relay || isSignedIn)
                        }
                    }

                    // Right host nodes stack
                    Column(
                        modifier = Modifier.weight(0.62f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (displayNodes.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.panel)
                                    .border(1.dp, colors.line, RoundedCornerShape(12.dp))
                                    .padding(14.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.computers_no_reachable),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg3,
                                )
                            }
                        } else {
                            for (node in displayNodes) {
                                MapHostNodeCard(
                                    node = node,
                                    onClick = {
                                        if (node.computer.paired) {
                                            onOpenDetail(node.computer.fingerprint)
                                        } else {
                                            onPairWithPin(node.computer)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Adaptive offline tray
            if (projection.offlineComputers.isNotEmpty()) {
                val visibleOffline = if (showAllOffline) projection.offlineComputers else projection.offlineComputers.take(2)
                val hiddenCount = (projection.offlineComputers.size - visibleOffline.size).coerceAtLeast(0)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.computers_offline_count, projection.offlineComputers.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.fg3,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                    for (off in visibleOffline) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.raised)
                                .border(1.dp, colors.line, RoundedCornerShape(999.dp))
                                .clickable { onOpenDetail(off.fingerprint) }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            val label = if (off.isTurnedOff) {
                                stringResource(R.string.computers_offline_turned_off, off.name)
                            } else {
                                "• ${off.name}"
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                                maxLines = 1,
                            )
                        }
                    }
                    if (hiddenCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(colors.raised)
                                .border(1.dp, colors.lineStrong, RoundedCornerShape(999.dp))
                                .clickable { showAllOffline = true }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.computers_more_offline, hiddenCount),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityChip(label: String, active: Boolean) {
    val colors = RunnerThemeTokens.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (active) colors.accentTint else colors.raised)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) colors.accent else colors.fg3,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MapHostNodeCard(
    node: MapComputerNode,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val routeStrings = remember(context) { RouteControlStrings.fromContext(context) }
    val isActiveConnected = node.role == MapNodeRole.Active
    val subtitle = when (node.role) {
        MapNodeRole.Unpaired -> stringResource(R.string.conn_online_not_paired)
        MapNodeRole.Active -> {
            val r = node.route?.let { RouteControlProjector.shortLabel(it, routeStrings) }
                ?: stringResource(R.string.conn_connected)
            if (node.rttMs != null) {
                stringResource(R.string.computers_node_active_rtt, r, node.rttMs)
            } else {
                stringResource(R.string.computers_node_active, r)
            }
        }
        MapNodeRole.Standby -> {
            if (node.route != null) {
                stringResource(R.string.computers_node_standby_route, RouteControlProjector.shortLabel(node.route, routeStrings))
            } else {
                stringResource(R.string.conn_standby)
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.panel)
            .border(
                1.dp,
                if (isActiveConnected) colors.accentBorder else colors.lineStrong,
                RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = platformIcon(node.computer.info.platform),
            contentDescription = null,
            tint = if (isActiveConnected) colors.fg else colors.fg2,
            modifier = Modifier.size(15.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = node.computer.name,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = if (isActiveConnected) colors.accent else colors.fg2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (node.role == MapNodeRole.Unpaired) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.accentTint)
                    .border(1.dp, colors.accentBorder, RoundedCornerShape(999.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(stringResource(R.string.common_pair), style = MaterialTheme.typography.labelSmall, color = colors.accent)
            }
        }
    }
}

@Composable
private fun PairedComputerRow(
    computer: Computer,
    isActive: Boolean,
    activeConn: HostConnectionState?,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val appLocale = LocalAppLocale.current
    val routeStrings = remember(context) { RouteControlStrings.fromContext(context) }
    val connected = activeConn as? HostConnectionState.Connected
    val routeBadge = when {
        computer.isTurnedOff -> stringResource(R.string.common_off)
        connected != null -> RouteControlProjector.shortLabel(connected.route, routeStrings)
        computer.online -> ComputersMapProjector.verifiedStandbyRoute(computer)?.let {
            RouteControlProjector.shortLabel(it, routeStrings)
        }
        else -> null
    }
    val subtitle = when {
        computer.isTurnedOff -> stringResource(R.string.conn_turned_off)
        connected != null -> {
            val rtt = connected.rttMs
            if (rtt != null) stringResource(R.string.conn_connected_rtt, rtt) else stringResource(R.string.conn_connected)
        }
        activeConn is HostConnectionState.Revoked -> stringResource(R.string.conn_access_revoked_repair)
        activeConn is HostConnectionState.Connecting -> stringResource(R.string.conn_connecting)
        computer.online && computer.activeRoute != null && computer.activeRoute != RouteKind.Relay ->
            stringResource(R.string.conn_standby_direct_ready)
        computer.online -> stringResource(R.string.conn_online_standby)
        else -> {
            val age = AppLocale.formatRelativeOfflineAge(computer.lastSeenAt, language = appLocale)
            if (age != null) stringResource(R.string.conn_offline_seen, age) else stringResource(R.string.conn_offline)
        }
    }
    val isOffline = computer.isTurnedOff || (!computer.online && connected == null && activeConn !is HostConnectionState.Connecting)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.raised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = platformIcon(computer.info.platform),
                contentDescription = null,
                tint = if (isOffline) colors.fg3 else colors.fg,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = computer.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (isOffline) colors.fg2 else colors.fg,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    connected != null -> colors.accent
                    activeConn is HostConnectionState.Revoked -> colors.warn
                    else -> colors.fg2
                },
            )
        }
        if (routeBadge != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (connected != null) colors.accentTint else colors.raised)
                    .border(
                        1.dp,
                        if (connected != null) colors.accentBorder else colors.line,
                        RoundedCornerShape(999.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = routeBadge,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (connected != null) colors.accent else colors.fg2,
                )
            }
        }
        Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun UnpairedComputerRow(
    computer: Computer,
    onPairWithPin: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPairWithPin)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.raised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = platformIcon(computer.info.platform),
                contentDescription = null,
                tint = colors.fg2,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = computer.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
            )
            Text(
                text = if (computer.online) stringResource(R.string.conn_online_relay) else stringResource(R.string.conn_offline_relay),
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
            )
        }
        Text(
            text = stringResource(R.string.pair_pin_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.accent,
        )
    }
}
