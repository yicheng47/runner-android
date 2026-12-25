package com.wycstudios.runner.android.ui.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.compose.runtime.staticCompositionLocalOf
import com.wycstudios.runner.android.stores.AppLanguage
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class SupportedLanguage(
    val bcp47Tag: String,
    val androidLocale: Locale,
    val nativeDisplayName: String,
) {
    English(
        bcp47Tag = "en",
        androidLocale = Locale.ENGLISH,
        nativeDisplayName = "English",
    ),
    SimplifiedChinese(
        bcp47Tag = "zh-Hans",
        androidLocale = Locale.Builder()
            .setLanguage("zh")
            .setScript("Hans")
            .setRegion("CN")
            .build(),
        nativeDisplayName = "简体中文",
    ),
}

val LocalAppLocale = staticCompositionLocalOf { SupportedLanguage.English }

private class LocalizedContextWrapper(
    base: Context,
    private val configContext: Context,
) : ContextWrapper(base) {
    val rawBaseContext: Context get() = baseContext
    override fun getResources(): Resources = configContext.resources
}

object AppLocale {

    private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")
    private val SIMPLIFIED_CHINESE_REGIONS = setOf("CN", "SG")

    private val TIME_24H_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("H:mm", Locale.ROOT)
    private val TIME_12H_EN_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val TIME_12H_NUM_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm", Locale.ROOT)
    private val PAIRED_DATE_EN_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH)
    private val PAIRED_DATE_ZH_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.SIMPLIFIED_CHINESE)

    fun resolveLocale(locale: Locale?): SupportedLanguage {
        if (locale == null) return SupportedLanguage.English
        val lang = locale.language.lowercase(Locale.ROOT)
        if (lang != "zh") return SupportedLanguage.English

        val script = locale.script
        if (script.equals("Hans", ignoreCase = true)) return SupportedLanguage.SimplifiedChinese
        if (script.equals("Hant", ignoreCase = true)) return SupportedLanguage.English
        if (script.isNotEmpty()) return SupportedLanguage.English

        val country = locale.country.uppercase(Locale.ROOT)
        if (country in TRADITIONAL_CHINESE_REGIONS) return SupportedLanguage.English
        if (country.isEmpty() || country in SIMPLIFIED_CHINESE_REGIONS) return SupportedLanguage.SimplifiedChinese
        return SupportedLanguage.English
    }

    fun resolveSystemLanguage(locales: List<Locale>): SupportedLanguage =
        resolveLocale(locales.firstOrNull())

    fun resolveLanguage(
        appLanguage: AppLanguage,
        systemLocales: List<Locale>,
    ): SupportedLanguage = when (appLanguage) {
        AppLanguage.English -> SupportedLanguage.English
        AppLanguage.SimplifiedChinese -> SupportedLanguage.SimplifiedChinese
        AppLanguage.System -> resolveSystemLanguage(systemLocales)
    }

    fun systemLocales(context: Context, configurationOverride: Configuration? = null): List<Locale> {
        val raw = unwrapLocalizedContext(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val perApp = runCatching {
                raw.getSystemService(LocaleManager::class.java)?.applicationLocales
            }.getOrNull()
            if (perApp != null && !perApp.isEmpty) {
                return List(perApp.size()) { idx -> perApp[idx] }
            }
        }
        val overrideLocales = configurationOverride?.locales
        if (overrideLocales != null && !overrideLocales.isEmpty) {
            return List(overrideLocales.size()) { idx -> overrideLocales[idx] }
        }
        val configLocales = raw.resources.configuration.locales
        if (!configLocales.isEmpty) {
            return List(configLocales.size()) { idx -> configLocales[idx] }
        }
        return listOf(Locale.getDefault())
    }

    fun resolveSystemLanguage(context: Context, configurationOverride: Configuration? = null): SupportedLanguage =
        resolveSystemLanguage(systemLocales(context, configurationOverride))

    fun resolveLanguage(
        context: Context,
        language: AppLanguage,
        configurationOverride: Configuration? = null,
    ): SupportedLanguage =
        resolveLanguage(language, systemLocales(context, configurationOverride))

    fun localizedContext(
        base: Context,
        language: AppLanguage,
        baseConfiguration: Configuration? = null,
    ): Context {
        val raw = unwrapLocalizedContext(base)
        val resolved = resolveLanguage(raw, language, baseConfiguration)
        val config = Configuration(baseConfiguration ?: raw.resources.configuration).apply {
            setLocales(LocaleList(resolved.androidLocale))
        }
        val configContext = raw.createConfigurationContext(config)
        return LocalizedContextWrapper(raw, configContext)
    }

    private tailrec fun unwrapLocalizedContext(context: Context): Context = when (context) {
        is LocalizedContextWrapper -> unwrapLocalizedContext(context.rawBaseContext)
        else -> context
    }

    /**
     * Parses strict ISO 8601 timestamps (including fractional seconds and explicit offsets) and
     * formats the wall-clock time in [zoneId] respecting [is24Hour] and [language].
     * Malformed timestamps return `""` rather than throwing.
     */
    fun formatFeedTime(
        isoTimestamp: String,
        language: SupportedLanguage = SupportedLanguage.English,
        zoneId: ZoneId = ZoneId.systemDefault(),
        is24Hour: Boolean = true,
    ): String {
        val instant = parseIsoInstant(isoTimestamp) ?: return ""
        val zoned = instant.atZone(zoneId)
        if (is24Hour) {
            return zoned.format(TIME_24H_FORMATTER)
        }
        return when (language) {
            SupportedLanguage.English -> zoned.format(TIME_12H_EN_FORMATTER)
            SupportedLanguage.SimplifiedChinese -> {
                val period = if (zoned.hour < 12) "上午" else "下午"
                "$period${zoned.format(TIME_12H_NUM_FORMATTER)}"
            }
        }
    }

    /**
     * Formats an elapsed duration since [sinceEpochMs] as a localized relative age.
     * Thresholds: `< 60 s` (just now / 刚刚), `< 60 min`, `< 24 h`, `>= 24 h`.
     */
    fun formatRelativeAge(
        sinceEpochMs: Long,
        nowEpochMs: Long,
        language: SupportedLanguage = SupportedLanguage.English,
        compact: Boolean = false,
    ): String {
        val elapsedSec = ((nowEpochMs - sinceEpochMs) / 1_000L).coerceAtLeast(0L)
        return when {
            elapsedSec < 60L -> when (language) {
                SupportedLanguage.English -> if (compact) "now" else "just now"
                SupportedLanguage.SimplifiedChinese -> "刚刚"
            }
            elapsedSec < 3_600L -> {
                val mins = elapsedSec / 60L
                when (language) {
                    SupportedLanguage.English -> if (compact) "${mins}m" else "$mins min ago"
                    SupportedLanguage.SimplifiedChinese -> if (compact) "${mins}分钟" else "$mins 分钟前"
                }
            }
            elapsedSec < 86_400L -> {
                val hours = elapsedSec / 3_600L
                when (language) {
                    SupportedLanguage.English -> if (compact) "${hours}h" else "$hours h ago"
                    SupportedLanguage.SimplifiedChinese -> if (compact) "${hours}小时" else "$hours 小时前"
                }
            }
            else -> {
                val days = elapsedSec / 86_400L
                when (language) {
                    SupportedLanguage.English -> if (compact) "${days}d" else "$days d ago"
                    SupportedLanguage.SimplifiedChinese -> if (compact) "${days}天" else "$days 天前"
                }
            }
        }
    }

    fun formatRelativeOfflineAge(
        isoTimestamp: String?,
        nowEpochMs: Long = System.currentTimeMillis(),
        language: SupportedLanguage = SupportedLanguage.English,
        compact: Boolean = false,
    ): String? {
        val instant = parseIsoInstant(isoTimestamp ?: return null) ?: return null
        return formatRelativeAge(
            sinceEpochMs = instant.toEpochMilli(),
            nowEpochMs = nowEpochMs,
            language = language,
            compact = compact,
        )
    }

    fun formatPairedDate(
        isoTimestamp: String?,
        language: SupportedLanguage = SupportedLanguage.English,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String? {
        val instant = parseIsoInstant(isoTimestamp ?: return null) ?: return null
        val zoned = instant.atZone(zoneId)
        return when (language) {
            SupportedLanguage.English -> zoned.format(PAIRED_DATE_EN_FORMATTER)
            SupportedLanguage.SimplifiedChinese -> zoned.format(PAIRED_DATE_ZH_FORMATTER)
        }
    }

    fun parseIsoInstant(raw: String): Instant? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return runCatching { OffsetDateTime.parse(trimmed).toInstant() }.getOrNull()
    }
}
