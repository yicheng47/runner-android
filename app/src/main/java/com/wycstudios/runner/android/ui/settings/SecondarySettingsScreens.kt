package com.wycstudios.runner.android.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.BuildConfig
import com.wycstudios.runner.android.stores.AccountState
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.components.BannerTone
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerPrimaryButton
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerStatusBanner
import com.wycstudios.runner.android.ui.components.RunnerSwitch
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.onboarding.ExternalLinks
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

@Composable
fun SettingsAccountScreen(
    accountStore: AccountStore,
    hosts: Hosts,
    onBack: () -> Unit,
    onSignIn: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val accountState by accountStore.state.collectAsState()
    var syncing by remember { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = "Account", onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (val state = accountState) {
                is AccountState.SignedIn -> {
                    item {
                        RunnerCard {
                            InfoRow("Display name", state.account.displayName.ifBlank { state.account.username.ifBlank { "Runner User" } })
                            RunnerDivider()
                            InfoRow("Username", state.account.username.ifBlank { "—" })
                            RunnerDivider()
                            InfoRow("Origin", state.origin)
                            RunnerDivider()
                            InfoRow("Account computers", state.hosts.size.toString())
                        }
                    }
                    item {
                        RunnerSecondaryButton(
                            text = if (syncing || state.syncing) "Syncing computers…" else "Sync computers",
                            icon = RunnerIcons.Refresh,
                            enabled = !syncing && !state.syncing,
                            onClick = {
                                syncing = true
                                statusMessage = null
                                scope.launch {
                                    val res = hosts.syncAccountHosts()
                                    syncing = false
                                    statusMessage = res.fold(
                                        onSuccess = { "Synced ${it.size} account computers." },
                                        onFailure = { it.message ?: "Sync failed." },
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
                                    text = "Sign out of Runner Hub",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.danger,
                                )
                            }
                        }
                    }
                    item {
                        Text(
                            text = "Signing out stops Runner Relay fallback while keeping all paired direct LAN and Tailscale computers intact.",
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
                                    text = "Account-free mode",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.fg,
                                )
                                Text(
                                    text = "Direct LAN and Tailscale pairing work without an account. Sign in to Runner Hub only if you want Runner Relay fallback and 6-digit PIN pairing.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg2,
                                )
                                RunnerPrimaryButton(
                                    text = "Sign in to Runner Hub",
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
            title = { Text("Sign out of Runner Hub?") },
            text = {
                Text("Relay routes will be disabled until you sign in again. Paired direct LAN and Tailscale computers are preserved.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmSignOut = false
                        scope.launch {
                            val res = accountStore.signOut()
                            statusMessage = res.exceptionOrNull()?.message
                        }
                    },
                ) {
                    Text("Sign out", color = colors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmSignOut = false }) {
                    Text("Cancel", color = colors.fg2)
                }
            },
        )
    }
}

@Composable
fun SettingsBackgroundPreviewScreen(
    preferencesStore: PreferencesStore,
    onBack: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val prefs by preferencesStore.preferences.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = "Background & Alerts", onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                RunnerStatusBanner(
                    title = "Preview preferences for M4",
                    body = "Your keep-alive and alert preferences are saved now. Android Foreground Service keep-alive and local notification channels activate in M4.",
                    tone = BannerTone.Neutral,
                    icon = RunnerIcons.Bell,
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RunnerSectionLabel(text = "Keep-alive")
                    RunnerCard {
                        ToggleRow(
                            title = "Background keep-alive",
                            subtitle = "Posts a silent ongoing notification so Android won't suspend your active host.",
                            checked = prefs.keepAliveEnabled,
                            onCheckedChange = { preferencesStore.setKeepAliveEnabled(it) },
                        )
                        RunnerDivider()
                        InfoRow("Idle auto-sleep", "${prefs.idleAutoSleepMinutes} min")
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RunnerSectionLabel(text = "Local notifications")
                    RunnerCard {
                        ToggleRow(
                            title = "Agent needs approval",
                            subtitle = "Alert immediately when a chat or mission agent waits for confirmation.",
                            checked = prefs.notifyNeedsYou,
                            onCheckedChange = { preferencesStore.setNotifyNeedsYou(it) },
                        )
                        RunnerDivider()
                        ToggleRow(
                            title = "Mission ask & reply",
                            subtitle = "Notify when a crew posts an ask card or mentions you.",
                            checked = prefs.notifyMissionAsk,
                            onCheckedChange = { preferencesStore.setNotifyMissionAsk(it) },
                        )
                        RunnerDivider()
                        ToggleRow(
                            title = "Mission finished",
                            subtitle = "Notify when all mission agents reach idle or complete.",
                            checked = prefs.notifyMissionFinished,
                            onCheckedChange = { preferencesStore.setNotifyMissionFinished(it) },
                        )
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
fun SettingsAboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = "About", onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                RunnerCard {
                    InfoRow("Application", "Runner Android")
                    RunnerDivider()
                    InfoRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    RunnerDivider()
                    InfoRow("Companion protocol", "v1 (Noise + CPace)")
                    RunnerDivider()
                    InfoRow("License", "MIT Open Source")
                }
            }
            item {
                RunnerCard {
                    LinkRow("Runner Android on GitHub") {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_ANDROID_URL)
                    }
                    RunnerDivider()
                    LinkRow("Runner Desktop on GitHub") {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_DESKTOP_URL)
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsHelpScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val colors = RunnerThemeTokens.colors
    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = "Help & Feedback", onBack = onBack)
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
                            text = "Pairing troubleshooting",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = "Make sure Remote access is enabled in Runner desktop Settings and that your phone and computer share the same LAN or Tailscale tailnet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                        )
                    }
                }
            }
            item {
                RunnerCard {
                    LinkRow("Report an issue or send feedback") {
                        ExternalLinks.openInCustomTab(context, ExternalLinks.RUNNER_ANDROID_ISSUES_URL)
                    }
                    RunnerDivider()
                    LinkRow("Get Runner for your computer") {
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
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.fg2)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = colors.fg)
    }
}

@Composable
private fun ToggleRow(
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
private fun LinkRow(title: String, onClick: () -> Unit) {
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
