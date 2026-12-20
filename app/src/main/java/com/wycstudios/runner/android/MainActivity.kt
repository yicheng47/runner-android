package com.wycstudios.runner.android

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.wycstudios.runner.android.services.keepalive.NotificationDeepLink
import com.wycstudios.runner.android.ui.RunnerShell
import com.wycstudios.runner.android.ui.theme.RunnerTheme
import com.wycstudios.runner.android.ui.theme.RunnerThemes

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as RunnerApp).container
        if (savedInstanceState == null) {
            dispatchIncomingIntent(intent, container)
        }

        setContent {
            val prefs by container.preferencesStore.preferences.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val resolvedSpec = RunnerThemes.resolve(
                mode = prefs.appearanceMode,
                systemDark = systemDark,
                darkThemeId = prefs.darkThemeId,
                lightThemeId = prefs.lightThemeId,
            )

            LaunchedEffect(resolvedSpec.isLight) {
                val barStyle = if (resolvedSpec.isLight) {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            RunnerTheme(
                spec = resolvedSpec,
                uiTextSizeSp = prefs.uiTextSizeSp,
            ) {
                RunnerShell(container = container)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val container = (application as RunnerApp).container
        dispatchIncomingIntent(intent, container)
    }

    private fun dispatchIncomingIntent(intent: Intent?, container: RunnerContainer) {
        if (intent == null || (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
        if (dispatchNotificationIntent(intent, container)) return
        dispatchPairingIntent(intent, container)
    }

    private fun dispatchNotificationIntent(intent: Intent?, container: RunnerContainer): Boolean {
        val (target, intentKey) = NotificationDeepLink.fromIntent(intent) ?: return false
        val targetHostFp = when (target) {
            is NotificationDeepLink.Terminal -> target.hostFingerprint
            is NotificationDeepLink.Mission -> target.hostFingerprint
            NotificationDeepLink.Sessions -> null
        }
        if (targetHostFp != null && container.localComputerStore.get(targetHostFp) == null) {
            // Stale notification for a forgotten computer: ignore rather than pushing an unavailable screen.
            return true
        }
        val routed = container.router.handleNotificationDeepLink(target = target, intentKey = intentKey)
        if (routed && targetHostFp != null) {
            container.keepAliveController.onUserInitiatedConnect()
            container.hosts.requestOpenHost(targetHostFp)
        }
        return true
    }

    private fun dispatchPairingIntent(intent: Intent?, container: RunnerContainer) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (!data.scheme.equals("runner", ignoreCase = true) || !data.host.equals("pair", ignoreCase = true)) {
            return
        }
        val raw = data.toString()
        val intentKey = "${System.identityHashCode(intent)}:${raw.hashCode()}"
        container.router.handlePairingDeepLink(rawUri = raw, intentKey = intentKey)
    }
}
