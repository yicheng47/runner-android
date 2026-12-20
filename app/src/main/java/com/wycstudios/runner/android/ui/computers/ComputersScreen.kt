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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
        hosts.probeStandbyHosts()
    }

    val paired = remember(computers) { computers.filter { it.paired } }
    val unpaired = remember(computers) { computers.filter { !it.paired } }
    val activeComputer = remember(paired, openHostFp) {
        paired.firstOrNull { it.fingerprint == openHostFp }
    }
    val activeConn = if (activeConnPair.first == activeComputer?.fingerprint) {
        activeConnPair.second
    } else {
        HostConnectionState.Disconnected
    }

    val onlineMapNodes = remember(paired, unpaired, openHostFp) {
        buildList {
            activeComputer?.let { add(it) }
            paired.filter { it.fingerprint != openHostFp && !it.isTurnedOff && it.online }.forEach { add(it) }
            unpaired.filter { it.online }.forEach { add(it) }
        }
    }
    val offlinePaired = remember(paired, openHostFp) {
        paired.filter { it.fingerprint != openHostFp && (it.isTurnedOff || !it.online) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(
            title = "Computers",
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
                        contentDescription = "Scan QR code",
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
                    activeComputer = activeComputer,
                    activeConn = activeConn,
                    mapNodes = onlineMapNodes,
                    offlineComputers = offlinePaired,
                    unpairedCount = unpaired.size,
                    isSignedIn = isSignedIn,
                    onOpenDetail = onOpenComputerDetail,
                    onPairWithPin = onPairWithPin,
                )
            }

            if (paired.isNotEmpty()) {
                item(key = "paired_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RunnerSectionLabel(text = "Paired")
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
                        RunnerSectionLabel(text = "Not paired")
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
                                text = "No computers yet",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.fg,
                            )
                            Text(
                                text = "Scan a runner://pair QR code or paste a pairing link from Runner on your computer.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                            )
                            RunnerPrimaryButton(
                                text = "Scan QR code or paste link",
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
    activeComputer: Computer?,
    activeConn: HostConnectionState,
    mapNodes: List<Computer>,
    offlineComputers: List<Computer>,
    unpairedCount: Int,
    isSignedIn: Boolean,
    onOpenDetail: (String) -> Unit,
    onPairWithPin: (Computer) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    var showAllOffline by remember { mutableStateOf(false) }

    val connected = activeConn as? HostConnectionState.Connected
    val standbyCount = mapNodes.count { it.paired && it.fingerprint != activeComputer?.fingerprint }
    val statusHeadline = if (connected != null) "This Phone · Connected" else "This Phone · Standby"
    val summaryParts = buildList {
        if (connected != null) {
            add("1 active (${RouteControlProjector.shortLabel(connected.route)})")
        }
        if (standbyCount > 0) add("$standbyCount standby")
        if (unpairedCount > 0) add("$unpairedCount unpaired")
        if (isEmpty()) add("No active connections")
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
                        .background(if (connected != null) colors.accent else colors.fg3),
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
                val displayNodes = mapNodes.take(4)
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
                            val isActiveNode = node.fingerprint == activeComputer?.fingerprint && connected != null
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
                                if (connected != null) colors.accentBorder else colors.lineStrong,
                                RoundedCornerShape(12.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = RunnerIcons.Smartphone,
                            contentDescription = null,
                            tint = if (connected != null) colors.accent else colors.fg2,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "This Phone",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                            maxLines = 1,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CapabilityChip("LAN", active = connected?.route == RouteKind.Lan)
                            CapabilityChip("TS", active = connected?.route == RouteKind.Tailscale)
                            CapabilityChip("Relay", active = connected?.route == RouteKind.Relay || isSignedIn)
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
                                    text = "No reachable computers",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg3,
                                )
                            }
                        } else {
                            for (node in displayNodes) {
                                val isActiveNode = node.fingerprint == activeComputer?.fingerprint && connected != null
                                MapHostNodeCard(
                                    computer = node,
                                    isActiveConnected = isActiveNode,
                                    connectedRoute = if (isActiveNode) connected?.route else null,
                                    connectedRttMs = if (isActiveNode) connected?.rttMs ?: node.activeRttMs else node.activeRttMs,
                                    onClick = {
                                        if (node.paired) onOpenDetail(node.fingerprint) else onPairWithPin(node)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Adaptive offline tray
            if (offlineComputers.isNotEmpty()) {
                val visibleOffline = if (showAllOffline) offlineComputers else offlineComputers.take(2)
                val hiddenCount = (offlineComputers.size - visibleOffline.size).coerceAtLeast(0)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Offline (${offlineComputers.size})",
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
                            Text(
                                text = "• ${off.name}",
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
                                text = "+$hiddenCount more",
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
        )
    }
}

@Composable
private fun MapHostNodeCard(
    computer: Computer,
    isActiveConnected: Boolean,
    connectedRoute: RouteKind?,
    connectedRttMs: Int?,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val subtitle = when {
        !computer.paired -> "Online · Not paired"
        isActiveConnected && connectedRoute != null -> {
            val r = RouteControlProjector.shortLabel(connectedRoute)
            if (connectedRttMs != null) "Active · $r · $connectedRttMs ms" else "Active · $r"
        }
        else -> {
            val route = computer.activeRoute ?: computer.availableRoutes.firstOrNull()
            if (route != null) "Standby · ${RouteControlProjector.shortLabel(route)}" else "Standby"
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
            imageVector = platformIcon(computer.info.platform),
            contentDescription = null,
            tint = if (isActiveConnected) colors.fg else colors.fg2,
            modifier = Modifier.size(15.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = computer.name,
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
        if (!computer.paired) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.accentTint)
                    .border(1.dp, colors.accentBorder, RoundedCornerShape(999.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text("Pair", style = MaterialTheme.typography.labelSmall, color = colors.accent)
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
    val connected = activeConn as? HostConnectionState.Connected
    val routeBadge = when {
        computer.isTurnedOff -> "Off"
        connected != null -> RouteControlProjector.shortLabel(connected.route)
        computer.activeRoute != null -> RouteControlProjector.shortLabel(computer.activeRoute)
        computer.online && computer.relayConfigured -> "Relay"
        else -> null
    }
    val subtitle = when {
        computer.isTurnedOff -> "Turned off"
        connected != null -> {
            val rtt = connected.rttMs ?: computer.activeRttMs
            if (rtt != null) "Connected · $rtt ms" else "Connected"
        }
        activeConn is HostConnectionState.Revoked -> "Access revoked · Re-pair"
        activeConn is HostConnectionState.Connecting -> "Connecting…"
        computer.online && computer.activeRoute != null && computer.activeRoute != RouteKind.Relay ->
            "Standby · Direct ready"
        computer.online -> "Online · Standby"
        else -> "Offline"
    }
    val isOffline = !computer.online && connected == null && !isActive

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
                text = if (computer.online) "Online · Runner relay" else "Offline · Runner relay",
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
            )
        }
        Text(
            text = "Pair with PIN",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.accent,
        )
    }
}
