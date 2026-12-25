package com.wycstudios.runner.android.services.keepalive

import android.content.Context
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.AppLanguage
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.i18n.SupportedLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates [ConnectionForegroundService], idle auto-sleep, and foreground/background activity
 * tracking across [Hosts] and [PreferencesStore].
 */
class KeepAliveController(
    private val context: Context?,
    private val scope: CoroutineScope,
    private val hosts: Hosts,
    private val preferencesStore: PreferencesStore,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val stateLock = Any()
    private val _appInForeground = MutableStateFlow(false)
    val appInForeground: StateFlow<Boolean> = _appInForeground.asStateFlow()

    private val _status = MutableStateFlow<KeepAliveStatus>(KeepAliveStatus.Disabled)
    val status: StateFlow<KeepAliveStatus> = _status.asStateFlow()

    private val reconcileTrigger = MutableStateFlow(0L)

    @Volatile
    private var lastActivityAtMs: Long = clockMs()

    @Volatile
    private var userDisconnected: Boolean = false

    @Volatile
    private var awaitingDisconnectSettle: Boolean = false

    @Volatile
    private var disconnectedAtGeneration: Long = 0L

    @Volatile
    private var sleptByIdle: Boolean = false

    @Volatile
    private var serviceRunning: Boolean = false

    private var lastNotificationContent: Triple<SupportedLanguage?, String, String>? = null
    private var lastChannelLanguage: SupportedLanguage? = null
    private var idleTimerJob: Job? = null

    val allowNetworkAutoReconnect: Boolean
        get() = allowForegroundAutoReconnect && !sleptByIdle &&
            (_appInForeground.value || preferencesStore.current.keepAliveEnabled)

    val allowForegroundAutoReconnect: Boolean
        get() = synchronized(stateLock) {
            !userDisconnected || hosts.connectAttemptGeneration.value > disconnectedAtGeneration
        }

    fun start() {
        context?.let { appContext ->
            val lang = preferencesStore.current.appLanguage
            val localizedCtx = AppLocale.localizedContext(appContext, lang)
            NotificationChannels.ensureCreated(localizedCtx)
            lastChannelLanguage = AppLocale.resolveLanguage(appContext, lang)
        }
        scope.launch {
            combine(
                preferencesStore.preferences,
                hosts.openSessionsHost,
                hosts.activeConnectionState,
                hosts.computers,
                combine(_appInForeground, reconcileTrigger, hosts.connectAttemptGeneration) { fg, trig, gen ->
                    Triple(fg, trig, gen)
                },
            ) { prefs, openFp, activeConn, computers, (inFg, _, connectGen) ->
                val activeComp = openFp?.let { fp -> computers.firstOrNull { it.fingerprint == fp } }
                val connState = if (openFp != null && activeConn.first == openFp) {
                    activeConn.second
                } else {
                    HostConnectionState.Disconnected
                }
                val isUserDisconnected = synchronized(stateLock) {
                    if (userDisconnected) {
                        if (connState !is HostConnectionState.Connected && connState !is HostConnectionState.Connecting) {
                            awaitingDisconnectSettle = false
                        }
                        val explicitUserConnect = connectGen > disconnectedAtGeneration
                        val freshConnectionAfterSettle = !awaitingDisconnectSettle &&
                            (connState is HostConnectionState.Connected || connState is HostConnectionState.Connecting)
                        if (explicitUserConnect || freshConnectionAfterSettle) {
                            userDisconnected = false
                            awaitingDisconnectSettle = false
                        }
                    }
                    userDisconnected
                }
                KeepAliveSnapshot(
                    keepAliveEnabled = prefs.keepAliveEnabled,
                    idleAutoSleepMinutes = prefs.idleAutoSleepMinutes,
                    openHostFingerprint = openFp,
                    openHostName = activeComp?.name,
                    openHostTurnedOff = activeComp?.routeOverride?.turnedOff == true,
                    connectionState = connState,
                    appInForeground = inFg,
                    userDisconnected = isUserDisconnected,
                    sleptByIdle = sleptByIdle,
                    serviceCurrentlyRunning = serviceRunning,
                    lastActivityAtMs = lastActivityAtMs,
                    nowMs = clockMs(),
                ) to prefs.appLanguage
            }.collect { (snapshot, appLanguage) ->
                applyDecision(snapshot, appLanguage)
            }
        }
    }

    fun onForegroundChanged(inForeground: Boolean) {
        _appInForeground.value = inForeground
        lastActivityAtMs = clockMs()
        hosts.setForeground(inForeground)
        if (inForeground) {
            val shouldRecover = synchronized(stateLock) {
                val allowed = !userDisconnected || hosts.connectAttemptGeneration.value > disconnectedAtGeneration
                if (allowed) {
                    userDisconnected = false
                    awaitingDisconnectSettle = false
                    sleptByIdle = false
                }
                allowed
            }
            hosts.resumeBackgroundSuspendedTerminals()
            if (shouldRecover) {
                hosts.requestHandleNetworkTransition(forceReconnect = false)
            }
        } else if (preferencesStore.current.keepAliveEnabled) {
            hosts.suspendTerminalsForBackground()
        } else {
            hosts.beginBackgroundSuspend()
        }
        bumpReconcile()
    }

    fun touchActivity() {
        lastActivityAtMs = clockMs()
        if (!_appInForeground.value && serviceRunning) {
            bumpReconcile()
        }
    }

    fun onUserInitiatedConnect() {
        synchronized(stateLock) {
            userDisconnected = false
            awaitingDisconnectSettle = false
            sleptByIdle = false
        }
        lastActivityAtMs = clockMs()
        bumpReconcile()
    }

    fun onKeepAliveToggled(enabled: Boolean) {
        if (enabled) {
            synchronized(stateLock) {
                userDisconnected = false
                awaitingDisconnectSettle = false
                sleptByIdle = false
            }
            lastActivityAtMs = clockMs()
        }
        preferencesStore.setKeepAliveEnabled(enabled)
        bumpReconcile()
    }

    fun onNotificationDisconnect() {
        synchronized(stateLock) {
            disconnectedAtGeneration = hosts.connectAttemptGeneration.value
            val cur = hosts.activeConnectionState.value.second
            awaitingDisconnectSettle = cur is HostConnectionState.Connected || cur is HostConnectionState.Connecting
            userDisconnected = true
            sleptByIdle = false
            idleTimerJob?.cancel()
            idleTimerJob = null
        }
        hosts.requestDisconnectActiveHost()
        lastNotificationContent = null
        stopServiceIfRunning()
        bumpReconcile()
    }

    fun onNotificationPermissionGranted() {
        lastNotificationContent = null
        bumpReconcile()
    }

    fun onLocaleChanged() {
        lastChannelLanguage = null
        lastNotificationContent = null
        context?.let { appContext ->
            val lang = preferencesStore.current.appLanguage
            val localizedCtx = AppLocale.localizedContext(appContext, lang)
            NotificationChannels.ensureCreated(localizedCtx)
            lastChannelLanguage = AppLocale.resolveLanguage(appContext, lang)
        }
        bumpReconcile()
    }

    internal fun onServiceRunningChanged(running: Boolean) {
        serviceRunning = running
        if (!running) {
            lastNotificationContent = null
        }
    }

    private fun applyDecision(snapshot: KeepAliveSnapshot, appLanguage: AppLanguage) {
        val appContext = context
        val resolvedLang = appContext?.let { AppLocale.resolveLanguage(it, appLanguage) }
        val localizedCtx = appContext?.let { AppLocale.localizedContext(it, appLanguage) }
        if (localizedCtx != null && resolvedLang != lastChannelLanguage) {
            NotificationChannels.ensureCreated(localizedCtx)
            lastChannelLanguage = resolvedLang
        }
        val strings = localizedCtx?.let { KeepAliveStrings.fromContext(it) } ?: KeepAliveStrings()
        val decision = KeepAlivePolicy.evaluate(snapshot, strings)
        _status.value = decision.status

        if (decision.shouldTriggerIdleSleep) {
            idleTimerJob?.cancel()
            idleTimerJob = null
            sleptByIdle = true
            hosts.requestDisconnectActiveHost()
            stopServiceIfRunning()
            return
        }

        if (decision.shouldRunService) {
            val content = Triple(resolvedLang, decision.notificationTitle, decision.notificationBody)
            if (!serviceRunning) {
                if (snapshot.appInForeground && localizedCtx != null) {
                    val started = ConnectionForegroundService.startForeground(
                        context = localizedCtx,
                        title = decision.notificationTitle,
                        body = decision.notificationBody,
                    )
                    if (started) {
                        serviceRunning = true
                        lastNotificationContent = content
                    }
                }
            } else if (lastNotificationContent != content && localizedCtx != null) {
                // Update the already-running FGS notification in place without re-calling
                // startForegroundService() from the background on every 30s ping RTT update.
                if (ConnectionForegroundService.updateNotificationInPlace(
                        context = localizedCtx,
                        title = decision.notificationTitle,
                        body = decision.notificationBody,
                    )
                ) {
                    lastNotificationContent = content
                }
            }
            scheduleIdleTimer(decision.nextIdleCheckDelayMs)
        } else {
            idleTimerJob?.cancel()
            idleTimerJob = null
            stopServiceIfRunning()
        }
    }

    private fun stopServiceIfRunning() {
        if (serviceRunning || lastNotificationContent != null) {
            serviceRunning = false
            lastNotificationContent = null
            context?.let { ConnectionForegroundService.stop(it) }
        }
    }

    private fun scheduleIdleTimer(delayMs: Long?) {
        synchronized(stateLock) {
            idleTimerJob?.cancel()
            idleTimerJob = null
            if (delayMs != null) {
                idleTimerJob = scope.launch {
                    delay(delayMs.coerceAtLeast(250L))
                    bumpReconcile()
                }
            }
        }
    }

    private fun bumpReconcile() {
        reconcileTrigger.update { it + 1L }
    }
}
