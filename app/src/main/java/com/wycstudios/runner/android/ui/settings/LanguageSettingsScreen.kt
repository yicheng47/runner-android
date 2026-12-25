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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.stores.AppLanguage
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RunnerTopBar
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens

@Composable
fun LanguageSettingsScreen(
    preferencesStore: PreferencesStore,
    onBack: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val context = LocalContext.current
    val prefs by preferencesStore.preferences.collectAsState()
    val systemResolved = AppLocale.resolveSystemLanguage(context)

    Column(modifier = Modifier.fillMaxSize()) {
        RunnerTopBar(title = stringResource(R.string.settings_language_title), onBack = onBack)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "language_options") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RunnerSectionLabel(text = stringResource(R.string.language_section_header))
                    RunnerCard {
                        LanguageOptionRow(
                            title = stringResource(R.string.language_option_system),
                            subtitle = stringResource(R.string.language_system_subtitle, systemResolved.nativeDisplayName),
                            isSelected = prefs.appLanguage == AppLanguage.System,
                            onClick = { preferencesStore.setAppLanguage(AppLanguage.System) },
                        )
                        RunnerDivider()
                        LanguageOptionRow(
                            title = stringResource(R.string.language_option_en_name),
                            subtitle = stringResource(R.string.language_option_en_subtitle),
                            isSelected = prefs.appLanguage == AppLanguage.English,
                            onClick = { preferencesStore.setAppLanguage(AppLanguage.English) },
                        )
                        RunnerDivider()
                        LanguageOptionRow(
                            title = stringResource(R.string.language_option_zh_name),
                            subtitle = stringResource(R.string.language_option_zh_subtitle),
                            isSelected = prefs.appLanguage == AppLanguage.SimplifiedChinese,
                            onClick = { preferencesStore.setAppLanguage(AppLanguage.SimplifiedChinese) },
                        )
                    }
                }
            }

            item(key = "language_footer") {
                Text(
                    text = stringResource(R.string.language_footer_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.fg3,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            item(key = "bottom_pad") { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun LanguageOptionRow(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { selected = isSelected }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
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
        if (isSelected) {
            Icon(
                imageVector = RunnerIcons.Check,
                contentDescription = stringResource(R.string.common_selected),
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
