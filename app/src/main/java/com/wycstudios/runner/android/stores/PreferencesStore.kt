package com.wycstudios.runner.android.stores

import com.wycstudios.runner.android.models.RouteKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class AppPreferences(
    val deviceName: String = "Android",
    val defaultRoutePriority: List<RouteKind> = RouteKind.defaultPriority(),
    val keepAliveEnabled: Boolean = false,
)

/**
 * Process-scoped atomic preferences store (`preferences.json`).
 */
class PreferencesStore(
    private val rootDir: File,
    private val defaultDeviceName: String = "Android",
) {
    private val lock = Any()
    private val file = File(rootDir, FILE_NAME)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _preferences = MutableStateFlow(loadInternal())
    val preferences: StateFlow<AppPreferences> = _preferences.asStateFlow()

    val current: AppPreferences
        get() = _preferences.value

    fun setDefaultRoutePriority(order: List<RouteKind>) = update {
        it.copy(defaultRoutePriority = RouteKind.normalizePriority(order))
    }

    fun setDeviceName(name: String) = update {
        it.copy(deviceName = name.trim().ifEmpty { defaultDeviceName }.take(64))
    }

    fun setKeepAliveEnabled(enabled: Boolean) = update {
        it.copy(keepAliveEnabled = enabled)
    }

    private fun update(transform: (AppPreferences) -> AppPreferences) = synchronized(lock) {
        val next = transform(_preferences.value)
        if (next == _preferences.value) return
        saveAtomic(next)
        _preferences.value = next
    }

    private fun loadInternal(): AppPreferences {
        if (!file.exists()) return AppPreferences(deviceName = defaultDeviceName)
        return try {
            val loaded = json.decodeFromString(AppPreferences.serializer(), file.readText(Charsets.UTF_8))
            loaded.copy(defaultRoutePriority = RouteKind.normalizePriority(loaded.defaultRoutePriority))
        } catch (_: Exception) {
            AppPreferences(deviceName = defaultDeviceName)
        }
    }

    private fun saveAtomic(prefs: AppPreferences) {
        if (!rootDir.exists()) rootDir.mkdirs()
        val bytes = json.encodeToString(AppPreferences.serializer(), prefs).toByteArray(Charsets.UTF_8)
        val tmp = File.createTempFile("preferences-", ".tmp", rootDir)
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (err: Throwable) {
            tmp.delete()
            throw err
        }
    }

    companion object {
        const val FILE_NAME: String = "preferences.json"
    }
}
