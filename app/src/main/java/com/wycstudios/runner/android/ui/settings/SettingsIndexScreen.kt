package com.wycstudios.runner.android.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.stores.AccountState
import com.wycstudios.runner.android.stores.AccountStore
import com.wycstudios.runner.android.stores.AppLanguage
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.navigation.Destination
import com.wycstudios.runner.android.ui.theme.AppearanceMode
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import com.wycstudios.runner.android.ui.theme.RunnerThemes

@Composable
fun SettingsIndexScreen(
    accountStore: AccountStore,
    hosts: Hosts,
    preferencesStore: PreferencesStore,
    isDevBuild: Boolean,
    aboutSubtitle: String,
    updateBadgeVersion: String? = null,
    onBack: () -> Unit,
    onNavigate: (Destination) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val accountState by accountStore.state.collectAsState()
    val computers by hosts.computers.collectAsState()
    val prefs by preferencesStore.preferences.collectAsState()
    val systemDark = isSystemInDarkTheme()
    val systemResolvedLanguage = AppLocale.resolveSystemLanguage(context)

    val pairedCount = computers.count { it.paired }
    val unpairedCount = computers.count { !it.paired }
    val computersSubtitle = buildList {
        add(pluralStringResource(R.plurals.settings_computers_paired_count, pairedCount, pairedCount))
        if (unpairedCount > 0) {
            add(pluralStringResource(R.plurals.settings_computers_unpaired_count, unpairedCount, unpairedCount))
        }
    }.joinToString(" · ")

    val resolvedTheme = RunnerThemes.resolve(
        mode = prefs.appearanceMode,
        systemDark = systemDark,
        darkThemeId = prefs.darkThemeId,
        lightThemeId = prefs.lightThemeId,
    )
    val modeLabel = when (prefs.appearanceMode) {
        AppearanceMode.Auto -> stringResource(R.string.appearance_mode_auto)
        AppearanceMode.Light -> stringResource(R.string.appearance_mode_light)
        AppearanceMode.Dark -> stringResource(R.string.appearance_mode_dark)
    }
    val appearanceSubtitle = "$modeLabel · ${resolvedTheme.label} · ${stringResource(R.string.common_sp, prefs.uiTextSizeSp)}"
    val terminalSubtitle = "${prefs.terminalFontName} · ${stringResource(R.string.common_sp, prefs.terminalFontSizeSp)}"
    val languageSubtitle = when (prefs.appLanguage) {
        AppLanguage.System -> stringResource(R.string.language_index_system_subtitle, systemResolvedLanguage.nativeDisplayName)
        AppLanguage.English -> stringResource(R.string.language_option_en_name)
        AppLanguage.SimplifiedChinese -> stringResource(R.string.language_option_zh_name)
    }
    val bgSubtitle = buildString {
        append(
            if (prefs.keepAliveEnabled) stringResource(R.string.settings_bg_keepalive_on)
            else stringResource(R.string.settings_bg_keepalive_off),
        )
        append(" · ")
        append(
            if (prefs.notifyNeedsYou) stringResource(R.string.settings_bg_alerts_on)
            else stringResource(R.string.settings_bg_alerts_muted),
        )
    }

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = stringResource(R.string.settings_title), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "account_card") {
                RunnerCard {
                    val signedIn = accountState as? AccountState.SignedIn
                    val displayName = signedIn?.account?.displayName?.ifBlank { signedIn.account.username }
                        ?: stringResource(R.string.settings_hub_account_title)
                    val originSubtitle = signedIn?.origin?.removePrefix("https://")?.removePrefix("http://")
                        ?: stringResource(R.string.settings_account_free_subtitle)
                    val initial = (signedIn?.account?.displayName?.firstOrNull()
                        ?: signedIn?.account?.username?.firstOrNull()
                        ?: 'R').uppercaseChar().toString()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onNavigate(Destination.SettingsAccount) }
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(colors.raised),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (signedIn != null) {
                                Text(
                                    text = initial,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.fg,
                                )
                            } else {
                                Icon(RunnerIcons.User, null, tint = colors.fg2, modifier = Modifier.size(20.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.fg,
                            )
                            Text(
                                text = originSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.fg2,
                            )
                        }
                        Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
                    }
                }
            }

            item(key = "primary_group") {
                RunnerCard {
                    SettingsNavRow(
                        icon = RunnerIcons.Monitor,
                        title = stringResource(R.string.computers_title),
                        subtitle = computersSubtitle,
                        onClick = { onNavigate(Destination.Computers) },
                    )
                    RunnerDivider()
                    SettingsNavRow(
                        icon = RunnerIcons.Sparkles,
                        title = stringResource(R.string.settings_appearance_title),
                        subtitle = appearanceSubtitle,
                        onClick = { onNavigate(Destination.SettingsAppearance) },
                    )
                    RunnerDivider()
                    SettingsNavRow(
                        icon = RunnerIcons.Terminal,
                        title = stringResource(R.string.settings_terminal_title),
                        subtitle = terminalSubtitle,
                        onClick = { onNavigate(Destination.SettingsTerminal) },
                    )
                    RunnerDivider()
                    SettingsNavRow(
                        icon = RunnerIcons.Globe,
                        title = stringResource(R.string.settings_language_title),
                        subtitle = languageSubtitle,
                        onClick = { onNavigate(Destination.SettingsLanguage) },
                    )
                    RunnerDivider()
                    SettingsNavRow(
                        icon = RunnerIcons.Bell,
                        title = stringResource(R.string.settings_background_title),
                        subtitle = bgSubtitle,
                        iconBg = colors.accentTint,
                        iconTint = colors.accent,
                        onClick = { onNavigate(Destination.SettingsBackground) },
                    )
                }
            }

            item(key = "secondary_group") {
                RunnerCard {
                    SettingsNavRow(
                        icon = RunnerIcons.Shield,
                        title = stringResource(R.string.settings_privacy_title),
                        subtitle = when {
                            !prefs.telemetryEnabled -> stringResource(R.string.settings_privacy_heartbeat_off)
                            isDevBuild -> stringResource(R.string.settings_privacy_dev_build)
                            else -> stringResource(R.string.settings_privacy_heartbeat_on)
                        },
                        onClick = { onNavigate(Destination.SettingsPrivacy) },
                    )
                    RunnerDivider()
                    SettingsNavRow(
                        icon = RunnerIcons.Info,
                        title = stringResource(R.string.settings_about_title),
                        subtitle = aboutSubtitle,
                        trailingBadge = updateBadgeVersion,
                        onClick = { onNavigate(Destination.SettingsAbout) },
                    )
                    RunnerDivider()
                    SettingsNavRow(
                        icon = RunnerIcons.LifeBuoy,
                        title = stringResource(R.string.settings_help_title),
                        subtitle = null,
                        onClick = { onNavigate(Destination.SettingsHelp) },
                    )
                }
            }

            item(key = "pad") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    iconBg: Color = RunnerThemeTokens.colors.raised,
    iconTint: Color = RunnerThemeTokens.colors.fg,
    trailingBadge: String? = null,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = iconTint, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!trailingBadge.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentTint)
                        .border(1.dp, colors.accentBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = trailingBadge,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = colors.accentText,
                        maxLines = 1,
                    )
                }
            }
            Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(16.dp))
        }
    }
}
