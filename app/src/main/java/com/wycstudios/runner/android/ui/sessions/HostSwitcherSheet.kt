package com.wycstudios.runner.android.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.platformIcon
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.i18n.LocalAppLocale
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch
import java.util.Locale

internal fun stablePairedHostOrder(computers: List<Computer>): List<Computer> =
    computers
        .filter { it.paired }
        .sortedWith(
            compareBy<Computer>(
                { it.name.lowercase(Locale.ROOT) },
                { it.fingerprint },
            ),
        )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostSwitcherSheet(
    computers: List<Computer>,
    openHostFingerprint: String?,
    activeConnectionState: HostConnectionState,
    onDismiss: () -> Unit,
    onSelectComputer: (String) -> Unit,
    onOpenRoutesAndPairing: () -> Unit,
    onScanQr: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var dismissing by remember { mutableStateOf(false) }
    val paired = remember(computers) { stablePairedHostOrder(computers) }

    fun dismissAnimated(
        immediateAction: () -> Unit = {},
        afterHideAction: () -> Unit = {},
    ) {
        if (dismissing) return
        dismissing = true
        immediateAction()
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                onDismiss()
                afterHideAction()
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!dismissing) {
                dismissing = true
                onDismiss()
            }
        },
        sheetState = sheetState,
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.computers_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.fg,
                )
                Text(
                    text = stringResource(R.string.host_switcher_routes_pairing),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                    modifier = Modifier
                        .clickable(enabled = !dismissing) {
                            dismissAnimated(afterHideAction = onOpenRoutesAndPairing)
                        }
                        .padding(vertical = 4.dp, horizontal = 6.dp),
                )
            }

            for (comp in paired) {
                val isActive = comp.fingerprint == openHostFingerprint
                HostSwitcherRow(
                    computer = comp,
                    isActive = isActive,
                    activeConnectionState = if (isActive) activeConnectionState else null,
                    onClick = {
                        dismissAnimated(immediateAction = { onSelectComputer(comp.fingerprint) })
                    },
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            RunnerSecondaryButton(
                text = stringResource(R.string.pair_pin_scan_instead),
                icon = RunnerIcons.QrCode,
                iconTint = colors.accent,
                onClick = {
                    dismissAnimated(afterHideAction = onScanQr)
                },
            )
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun HostSwitcherRow(
    computer: Computer,
    isActive: Boolean,
    activeConnectionState: HostConnectionState?,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val appLocale = LocalAppLocale.current
    val connected = activeConnectionState as? HostConnectionState.Connected
    val lanLabel = stringResource(R.string.route_lan)
    val tailscaleLabel = stringResource(R.string.route_tailscale)
    val relayLabel = stringResource(R.string.route_relay)
    val routeName: (RouteKind) -> String = { kind ->
        when (kind) {
            RouteKind.Lan -> lanLabel
            RouteKind.Tailscale -> tailscaleLabel
            RouteKind.Relay -> relayLabel
        }
    }
    val subtitle = when {
        computer.isTurnedOff -> stringResource(R.string.conn_turned_off)
        isActive && connected != null -> {
            val rtt = connected.rttMs
            if (rtt != null) {
                stringResource(R.string.conn_route_rtt, routeName(connected.route), rtt)
            } else {
                routeName(connected.route)
            }
        }
        isActive && activeConnectionState is HostConnectionState.Connecting -> stringResource(R.string.conn_connecting)
        isActive && activeConnectionState is HostConnectionState.Revoked -> stringResource(R.string.conn_access_revoked)
        computer.online -> {
            val route = com.wycstudios.runner.android.ui.computers.ComputersMapProjector.verifiedStandbyRoute(computer)
            if (route != null) {
                stringResource(R.string.conn_route_standby, routeName(route))
            } else {
                stringResource(R.string.conn_standby)
            }
        }
        else -> {
            val age = AppLocale.formatRelativeOfflineAge(computer.lastSeenAt, language = appLocale)
            if (age != null) stringResource(R.string.conn_offline_seen, age) else stringResource(R.string.conn_offline)
        }
    }
    val dotColor = when {
        isActive && connected != null -> colors.accent
        !isActive && computer.online && computer.activeRoute != null && computer.activeRoute != RouteKind.Relay -> colors.accent
        computer.online -> colors.fg2
        else -> null
    }
    val isOffline = !isActive && (!computer.online || computer.isTurnedOff)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (isActive) colors.raised else colors.panel)
            .border(
                width = if (isActive) 1.dp else 0.dp,
                color = if (isActive) colors.lineStrong else androidx.compose.ui.graphics.Color.Transparent,
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (isActive) colors.panel else colors.raised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = platformIcon(computer.info.platform),
                contentDescription = null,
                tint = if (isOffline) colors.fg3 else colors.fg,
                modifier = Modifier.size(19.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = computer.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (isOffline) colors.fg3 else colors.fg,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (dotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isOffline) colors.fg3 else colors.fg2,
                )
            }
        }
        if (isActive) {
            Icon(
                imageVector = RunnerIcons.Check,
                contentDescription = stringResource(R.string.host_switcher_active_cd),
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
