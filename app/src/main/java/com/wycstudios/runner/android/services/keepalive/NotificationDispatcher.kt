package com.wycstudios.runner.android.services.keepalive

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.stores.Hosts
import com.wycstudios.runner.android.stores.PreferencesStore
import com.wycstudios.runner.android.ui.i18n.AppLocale
import com.wycstudios.runner.android.ui.navigation.AppRouter
import com.wycstudios.runner.android.ui.navigation.Destination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Observes the active [HostStore]'s overview and mission feed events and posts deduplicated,
 * foreground-suppressed Android local notifications with deep-linking [PendingIntent]s.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationDispatcher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val hosts: Hosts,
    private val preferencesStore: PreferencesStore,
    private val router: AppRouter,
) {
    private val engine = LocalNotificationEngine()
    private val activityResumed = MutableStateFlow(false)
    private val activeMissionAgentId = MutableStateFlow<String?>(null)
    private val _mutedHosts = MutableStateFlow<Set<String>>(emptySet())
    val mutedHosts: StateFlow<Set<String>> = _mutedHosts.asStateFlow()

    fun setActivityResumed(resumed: Boolean) {
        activityResumed.value = resumed
    }

    fun setActiveMissionAgentSessionId(sessionId: String?) {
        activeMissionAgentId.value = sessionId
    }

    private fun currentForegroundView(): ForegroundView = computeForegroundView(
        activityResumed = activityResumed.value,
        destination = router.state.value.current,
        activeMissionAgentSessionId = activeMissionAgentId.value,
    )

    fun muteHost(hostFingerprint: String) {
        engine.muteHost(hostFingerprint)
        _mutedHosts.value = engine.mutedHostFingerprints()
    }

    fun unmuteHost(hostFingerprint: String) {
        engine.unmuteHost(hostFingerprint)
        _mutedHosts.value = engine.mutedHostFingerprints()
    }

    fun onLocaleChanged() {
        NotificationChannels.ensureCreated(localizedContext())
    }

    private fun localizedContext(): Context =
        AppLocale.localizedContext(context, preferencesStore.current.appLanguage)

    fun start() {
        NotificationChannels.ensureCreated(localizedContext())

        // Refresh localized notification channel titles/descriptions when in-app language changes.
        scope.launch {
            preferencesStore.preferences
                .map { it.appLanguage }
                .distinctUntilChanged()
                .collect { lang ->
                    NotificationChannels.ensureCreated(AppLocale.localizedContext(context, lang))
                }
        }

        // Clear matching shade notifications whenever the user actively views a session or mission.
        scope.launch {
            combine(
                activityResumed,
                router.state.map { it.current }.distinctUntilChanged(),
                activeMissionAgentId,
            ) { resumed, dest, activeAgentSid ->
                computeForegroundView(
                    activityResumed = resumed,
                    destination = dest,
                    activeMissionAgentSessionId = activeAgentSid,
                )
            }.distinctUntilChanged().collect { fg ->
                val toCancel = engine.notificationIdsToCancelFor(fg)
                if (toCancel.isNotEmpty()) {
                    val manager = NotificationManagerCompat.from(context)
                    for (id in toCancel) {
                        runCatching { manager.cancel(id) }
                    }
                }
            }
        }

        // Observe overview changes for the active open host.
        scope.launch {
            hosts.openSessionsHost
                .flatMapLatest { fp ->
                    if (fp == null) {
                        emptyFlow()
                    } else {
                        hosts.hostStoreFor(fp).overview.map { ov -> fp to ov }
                    }
                }
                .collect { (fp, overview) ->
                    if (overview == null) return@collect
                    val hostName = hosts.computers.value.firstOrNull { it.fingerprint == fp }?.name ?: fp
                    val localizedCtx = localizedContext()
                    val events = engine.onOverview(
                        hostFingerprint = fp,
                        hostName = hostName,
                        overview = overview,
                        prefs = preferencesStore.current,
                        foreground = currentForegroundView(),
                        strings = NotificationStrings.fromContext(localizedCtx),
                    )
                    events.forEach { dispatchNotification(it, localizedCtx) }
                }
        }

        // Observe live mission feed appends for the active open host.
        scope.launch {
            hosts.openSessionsHost
                .flatMapLatest { fp ->
                    if (fp == null) {
                        emptyFlow()
                    } else {
                        hosts.hostStoreFor(fp).feedEvents.map { appended -> fp to appended }
                    }
                }
                .collect { (fp, appended) ->
                    val store = hosts.hostStoreFor(fp)
                    val mission = store.overview.value?.missions?.firstOrNull { it.id == appended.mission }
                    val hostName = hosts.computers.value.firstOrNull { it.fingerprint == fp }?.name ?: fp
                    val localizedCtx = localizedContext()
                    val events = engine.onFeedAppended(
                        hostFingerprint = fp,
                        hostName = hostName,
                        mission = mission,
                        appended = appended,
                        prefs = preferencesStore.current,
                        foreground = currentForegroundView(),
                        strings = NotificationStrings.fromContext(localizedCtx),
                    )
                    events.forEach { dispatchNotification(it, localizedCtx) }
                }
        }
    }

    @SuppressLint("MissingPermission")
    private fun dispatchNotification(event: LocalNotificationEvent, localizedCtx: Context) {
        if (!SystemNotificationHelpers.hasNotificationPermission(context)) return
        NotificationChannels.ensureCreated(localizedCtx)

        val deepLinkIntent = NotificationDeepLink.toIntent(
            context = context,
            target = event.deepLink,
            intentKey = "${event.dedupKey}:${System.currentTimeMillis()}",
        )
        val contentPending = PendingIntent.getActivity(
            context,
            event.notificationId,
            deepLinkIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val mutePending = NotificationActionReceiver.muteHostPendingIntent(
            context = context,
            hostFingerprint = event.hostFingerprint,
            notificationId = event.notificationId,
        )

        val notification = NotificationCompat.Builder(localizedCtx, event.channelId)
            .setSmallIcon(R.drawable.ic_stat_runner)
            .setSubText(event.categoryLabel)
            .setContentTitle(event.title)
            .setContentText(event.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(event.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(contentPending)
            .addAction(0, event.primaryActionLabel, contentPending)
            .addAction(0, localizedCtx.getString(R.string.notif_action_mute_host), mutePending)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(event.notificationId, notification)
        }
    }

    companion object {
        internal fun computeForegroundView(
            activityResumed: Boolean,
            destination: Destination,
            activeMissionAgentSessionId: String?,
        ): ForegroundView = when (destination) {
            is Destination.Terminal -> ForegroundView(
                appInForeground = activityResumed,
                hostFingerprint = destination.hostFingerprint,
                terminalSessionId = destination.sessionId,
            )
            is Destination.Mission -> ForegroundView(
                appInForeground = activityResumed,
                hostFingerprint = destination.hostFingerprint,
                missionId = destination.missionId,
                missionAgentSessionId = activeMissionAgentSessionId,
            )
            else -> ForegroundView(appInForeground = activityResumed)
        }
    }
}
