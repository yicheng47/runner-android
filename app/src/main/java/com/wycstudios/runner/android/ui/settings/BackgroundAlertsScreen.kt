package com.wycstudios.runner.android.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.keepalive.KeepAliveController
import com.wycstudios.runner.android.services.keepalive.KeepAliveStatus
import com.wycstudios.runner.android.services.keepalive.NotificationDispatcher
import com.wycstudios.runner.android.services.keepalive.SystemNotificationHelpers
import com.wycstudios.runner.android.stores.AppPreferences
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.components.BannerTone
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerStatusBanner
import com.wycstudios.runner.android.ui.components.RunnerSwitch
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens

@Composable
fun BackgroundAlertsScreen(
    preferencesStore: PreferencesStore,
    hosts: Hosts,
    keepAliveController: KeepAliveController,
    notificationDispatcher: NotificationDispatcher,
    onBack: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val prefs by preferencesStore.preferences.collectAsState()
    val keepAliveStatus by keepAliveController.status.collectAsState()
    val mutedHosts by notificationDispatcher.mutedHosts.collectAsState()
    val computers by hosts.computers.collectAsState()

    var hasNotifPermission by remember {
        mutableStateOf(SystemNotificationHelpers.hasNotificationPermission(context))
    }
    var askedNotifPermission by remember { mutableStateOf(false) }
    var ignoringBatteryOpt by remember {
        mutableStateOf(SystemNotificationHelpers.isIgnoringBatteryOptimizations(context))
    }
    var idleDialogOpen by remember { mutableStateOf(false) }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        askedNotifPermission = true
        val wasGranted = hasNotifPermission
        hasNotifPermission = granted
        if (!wasGranted && granted) {
            keepAliveController.onNotificationPermissionGranted()
        }
    }

    LifecycleResumeEffect(Unit) {
        val prevPerm = hasNotifPermission
        val nowPerm = SystemNotificationHelpers.hasNotificationPermission(context)
        hasNotifPermission = nowPerm
        if (!prevPerm && nowPerm) {
            keepAliveController.onNotificationPermissionGranted()
        }
        ignoringBatteryOpt = SystemNotificationHelpers.isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }

    fun maybeRequestNotificationPermission() {
        if (!SystemNotificationHelpers.requiresRuntimeNotificationPermission || hasNotifPermission) return
        if (askedNotifPermission && !SystemNotificationHelpers.shouldShowNotificationRationale(context)) {
            SystemNotificationHelpers.openAppNotificationSettings(context)
        } else {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = stringResource(R.string.settings_background_title), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "status_card") {
                KeepAliveStatusHeroCard(status = keepAliveStatus)
            }

            if (SystemNotificationHelpers.requiresRuntimeNotificationPermission && !hasNotifPermission) {
                item(key = "notif_perm_banner") {
                    val settingsFallback = askedNotifPermission &&
                        !SystemNotificationHelpers.shouldShowNotificationRationale(context)
                    RunnerStatusBanner(
                        title = stringResource(R.string.bg_notif_perm_title),
                        body = stringResource(R.string.bg_notif_perm_body),
                        tone = BannerTone.Warning,
                        icon = RunnerIcons.Bell,
                        primaryActionLabel = if (settingsFallback) {
                            stringResource(R.string.bg_open_notif_settings)
                        } else {
                            stringResource(R.string.bg_allow_notifications)
                        },
                        onPrimaryAction = {
                            if (settingsFallback) {
                                SystemNotificationHelpers.openAppNotificationSettings(context)
                            } else {
                                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                    )
                }
            }

            if (mutedHosts.isNotEmpty()) {
                item(key = "muted_hosts") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        RunnerSectionLabel(text = stringResource(R.string.bg_muted_computers))
                        RunnerCard {
                            val mutedList = mutedHosts.toList()
                            mutedList.forEachIndexed { idx, fp ->
                                if (idx > 0) RunnerDivider()
                                val name = computers.firstOrNull { it.fingerprint == fp }?.name ?: fp.take(9)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(name, style = MaterialTheme.typography.bodyMedium, color = colors.fg)
                                    TextButton(onClick = { notificationDispatcher.unmuteHost(fp) }) {
                                        Text(stringResource(R.string.bg_unmute), color = colors.accent)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "keepalive_group") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RunnerSectionLabel(text = stringResource(R.string.bg_section_keepalive))
                    RunnerCard {
                        BackgroundToggleRow(
                            title = stringResource(R.string.bg_keepalive_title),
                            subtitle = stringResource(R.string.bg_keepalive_subtitle),
                            checked = prefs.keepAliveEnabled,
                            onCheckedChange = { enabled ->
                                keepAliveController.onKeepAliveToggled(enabled)
                                if (enabled) maybeRequestNotificationPermission()
                            },
                        )
                        RunnerDivider()
                        BackgroundValueRow(
                            title = stringResource(R.string.bg_idle_sleep_title),
                            subtitle = stringResource(R.string.bg_idle_sleep_subtitle),
                            value = localizedIdleAutoSleepLabel(prefs.idleAutoSleepMinutes),
                            valueColor = colors.fg2,
                            onClick = { idleDialogOpen = true },
                        )
                        RunnerDivider()
                        BackgroundValueRow(
                            title = stringResource(R.string.bg_battery_title),
                            subtitle = stringResource(R.string.bg_battery_subtitle),
                            value = if (ignoringBatteryOpt) {
                                stringResource(R.string.bg_battery_unrestricted)
                            } else {
                                stringResource(R.string.bg_battery_optimized)
                            },
                            valueColor = if (ignoringBatteryOpt) colors.accent else colors.warn,
                            onClick = { SystemNotificationHelpers.openBatteryOptimizationSettings(context) },
                        )
                    }
                }
            }

            item(key = "notifications_group") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RunnerSectionLabel(text = stringResource(R.string.bg_section_notifications))
                    RunnerCard {
                        BackgroundToggleRow(
                            title = stringResource(R.string.bg_notify_approval_title),
                            subtitle = stringResource(R.string.bg_notify_approval_subtitle),
                            checked = prefs.notifyNeedsYou,
                            onCheckedChange = { enabled ->
                                preferencesStore.setNotifyNeedsYou(enabled)
                                if (enabled) maybeRequestNotificationPermission()
                            },
                        )
                        RunnerDivider()
                        BackgroundToggleRow(
                            title = stringResource(R.string.bg_notify_ask_title),
                            subtitle = stringResource(R.string.bg_notify_ask_subtitle),
                            checked = prefs.notifyMissionAsk,
                            onCheckedChange = { enabled ->
                                preferencesStore.setNotifyMissionAsk(enabled)
                                if (enabled) maybeRequestNotificationPermission()
                            },
                        )
                        RunnerDivider()
                        BackgroundToggleRow(
                            title = stringResource(R.string.bg_notify_finished_title),
                            subtitle = stringResource(R.string.bg_notify_finished_subtitle),
                            checked = prefs.notifyMissionFinished,
                            onCheckedChange = { enabled ->
                                preferencesStore.setNotifyMissionFinished(enabled)
                                if (enabled) maybeRequestNotificationPermission()
                            },
                        )
                        RunnerDivider()
                        BackgroundValueRow(
                            title = stringResource(R.string.bg_channels_title),
                            subtitle = stringResource(R.string.bg_channels_subtitle),
                            value = stringResource(R.string.common_system),
                            valueColor = colors.fg2,
                            onClick = { SystemNotificationHelpers.openAppNotificationSettings(context) },
                        )
                    }
                }
            }

            item(key = "bottom_pad") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }

    if (idleDialogOpen) {
        AlertDialog(
            onDismissRequest = { idleDialogOpen = false },
            containerColor = colors.panel,
            titleContentColor = colors.fg,
            textContentColor = colors.fg2,
            title = { Text(stringResource(R.string.bg_idle_sleep_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    for (option in AppPreferences.IDLE_AUTO_SLEEP_OPTIONS_MINUTES) {
                        val selected = prefs.idleAutoSleepMinutes == option
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    preferencesStore.setIdleAutoSleepMinutes(option)
                                    idleDialogOpen = false
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    preferencesStore.setIdleAutoSleepMinutes(option)
                                    idleDialogOpen = false
                                },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = colors.accent,
                                    unselectedColor = colors.fg3,
                                ),
                            )
                            Text(
                                text = localizedIdleAutoSleepLabel(option),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.fg,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { idleDialogOpen = false }) {
                    Text(stringResource(R.string.common_close), color = colors.fg2)
                }
            },
        )
    }
}

@Composable
private fun localizedIdleAutoSleepLabel(minutes: Int): String =
    if (minutes <= 0) stringResource(R.string.common_never)
    else stringResource(R.string.common_minutes_short, minutes)

@Composable
private fun KeepAliveStatusHeroCard(status: KeepAliveStatus) {
    val colors = RunnerThemeTokens.colors
    val active = status as? KeepAliveStatus.Active
    val isActive = active != null
    val shape = RoundedCornerShape(18.dp)

    val bg = if (isActive) colors.accentTint else colors.panel
    val border = if (isActive) colors.accentBorder else colors.line
    val iconBoxBg = if (isActive) colors.bg.copy(alpha = 0.55f) else colors.raised
    val iconTint = if (isActive) colors.accent else colors.fg2

    val title = when (status) {
        is KeepAliveStatus.Active -> stringResource(R.string.bg_hero_active_title)
        KeepAliveStatus.IdleSlept -> stringResource(R.string.bg_hero_idle_title)
        KeepAliveStatus.DisconnectedByUser -> stringResource(R.string.bg_hero_disconnected_title)
        KeepAliveStatus.WaitingForHost -> stringResource(R.string.bg_hero_waiting_title)
        KeepAliveStatus.Disabled -> stringResource(R.string.bg_hero_disabled_title)
    }
    val subtitle = when (status) {
        is KeepAliveStatus.Active -> {
            val detail = when {
                status.route != null -> {
                    val routeName = when (status.route) {
                        RouteKind.Lan -> stringResource(R.string.route_lan)
                        RouteKind.Tailscale -> stringResource(R.string.route_tailscale)
                        RouteKind.Relay -> stringResource(R.string.route_relay)
                    }
                    if (status.rttMs != null) {
                        stringResource(R.string.conn_route_rtt, routeName, status.rttMs)
                    } else {
                        routeName
                    }
                }
                status.reconnecting -> stringResource(R.string.bg_hero_state_reconnecting)
                else -> stringResource(R.string.bg_hero_state_connecting)
            }
            stringResource(R.string.bg_hero_active_body, status.hostName, detail)
        }
        KeepAliveStatus.IdleSlept -> stringResource(R.string.bg_hero_idle_body)
        KeepAliveStatus.DisconnectedByUser -> stringResource(R.string.bg_hero_disconnected_body)
        KeepAliveStatus.WaitingForHost -> stringResource(R.string.bg_hero_waiting_body)
        KeepAliveStatus.Disabled -> stringResource(R.string.bg_hero_disabled_body)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(iconBoxBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isActive) RunnerIcons.Radio else RunnerIcons.Bell,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg2,
            )
        }
    }
}

@Composable
private fun BackgroundToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.fg,
            )
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = colors.fg2)
        }
        RunnerSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun BackgroundValueRow(
    title: String,
    subtitle: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = colors.fg,
            )
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = colors.fg2)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                color = valueColor,
            )
            Icon(
                imageVector = RunnerIcons.ChevronRight,
                contentDescription = null,
                tint = colors.fg3,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}
