package com.wycstudios.runner.android.services.keepalive

import android.content.Context
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.connection.HostConnectionState
import com.wycstudios.runner.android.stores.AppPreferences

data class KeepAliveStrings(
    val connectedTitle: (String) -> String = { "Connected to $it" },
    val connectingTitle: (String) -> String = { "Connecting to $it…" },
    val reconnectingTitle: (String) -> String = { "Reconnecting to $it…" },
    val bodyRouteRtt: (String, Int) -> String = { route, rtt -> "$route · $rtt ms · End-to-end encrypted · Tap to open" },
    val bodyRoute: (String) -> String = { route -> "$route · End-to-end encrypted · Tap to open" },
    val bodyKeepingWarm: String = "Keeping host channel ready · Tap to open",
    val routeLan: String = "LAN",
    val routeTailscale: String = "Tailscale",
    val routeRelay: String = "Relay",
) {
    companion object {
        fun fromContext(context: Context): KeepAliveStrings = KeepAliveStrings(
            connectedTitle = { host -> context.getString(R.string.notif_keepalive_connected_title, host) },
            connectingTitle = { host -> context.getString(R.string.notif_keepalive_connecting_title, host) },
            reconnectingTitle = { host -> context.getString(R.string.notif_keepalive_reconnecting_title, host) },
            bodyRouteRtt = { route, rtt -> context.getString(R.string.notif_keepalive_body_route_rtt, route, rtt) },
            bodyRoute = { route -> context.getString(R.string.notif_keepalive_body_route, route) },
            bodyKeepingWarm = context.getString(R.string.notif_keepalive_body_keeping_warm),
            routeLan = context.getString(R.string.route_lan),
            routeTailscale = context.getString(R.string.route_tailscale),
            routeRelay = context.getString(R.string.route_relay),
        )
    }
}

data class KeepAliveSnapshot(
    val keepAliveEnabled: Boolean,
    val idleAutoSleepMinutes: Int,
    val openHostFingerprint: String?,
    val openHostName: String?,
    val openHostTurnedOff: Boolean,
    val connectionState: HostConnectionState,
    val appInForeground: Boolean,
    val userDisconnected: Boolean,
    val sleptByIdle: Boolean,
    val serviceCurrentlyRunning: Boolean,
    val lastActivityAtMs: Long,
    val nowMs: Long,
)

sealed interface KeepAliveStatus {
    data class Active(
        val hostName: String,
        val route: RouteKind?,
        val rttMs: Int?,
        val connecting: Boolean,
        val reconnecting: Boolean = false,
    ) : KeepAliveStatus

    data object IdleSlept : KeepAliveStatus
    data object DisconnectedByUser : KeepAliveStatus
    data object WaitingForHost : KeepAliveStatus
    data object Disabled : KeepAliveStatus
}

data class KeepAliveDecision(
    val shouldRunService: Boolean,
    val shouldTriggerIdleSleep: Boolean,
    val nextIdleCheckDelayMs: Long?,
    val status: KeepAliveStatus,
    val notificationTitle: String,
    val notificationBody: String,
)

/**
 * Pure state machine governing [ConnectionForegroundService] lifecycle and idle auto-sleep.
 */
object KeepAlivePolicy {

    fun evaluate(
        snapshot: KeepAliveSnapshot,
        strings: KeepAliveStrings = KeepAliveStrings(),
    ): KeepAliveDecision {
        if (!snapshot.keepAliveEnabled) {
            return stopped(KeepAliveStatus.Disabled)
        }
        val fp = snapshot.openHostFingerprint
        if (fp == null || snapshot.openHostTurnedOff) {
            return stopped(KeepAliveStatus.WaitingForHost)
        }
        if (snapshot.userDisconnected) {
            return stopped(KeepAliveStatus.DisconnectedByUser)
        }
        if (snapshot.sleptByIdle) {
            return stopped(KeepAliveStatus.IdleSlept)
        }

        val hostName = snapshot.openHostName?.ifBlank { null } ?: fp.take(9)
        val conn = snapshot.connectionState
        val isTerminalStop = conn is HostConnectionState.Revoked ||
            conn is HostConnectionState.Paused ||
            conn is HostConnectionState.RelaySignedOut ||
            conn is HostConnectionState.RouteDisabled
        if (isTerminalStop) {
            return stopped(KeepAliveStatus.WaitingForHost)
        }

        val isConnected = conn is HostConnectionState.Connected
        val isConnecting = conn is HostConnectionState.Connecting
        val canHoldAcrossBlip = snapshot.serviceCurrentlyRunning &&
            (conn is HostConnectionState.Disconnected || conn is HostConnectionState.Error)

        if (!isConnected && !isConnecting && !canHoldAcrossBlip) {
            return stopped(KeepAliveStatus.WaitingForHost)
        }

        val idleMinutes = AppPreferences.normalizeIdleAutoSleepMinutes(snapshot.idleAutoSleepMinutes)
        if (!snapshot.appInForeground && idleMinutes > 0) {
            val budgetMs = idleMinutes * 60_000L
            val elapsedMs = (snapshot.nowMs - snapshot.lastActivityAtMs).coerceAtLeast(0L)
            if (elapsedMs >= budgetMs) {
                return KeepAliveDecision(
                    shouldRunService = false,
                    shouldTriggerIdleSleep = true,
                    nextIdleCheckDelayMs = null,
                    status = KeepAliveStatus.IdleSlept,
                    notificationTitle = "",
                    notificationBody = "",
                )
            }
            val remainingMs = budgetMs - elapsedMs
            return runningDecision(
                hostName = hostName,
                conn = conn,
                nextIdleCheckDelayMs = remainingMs,
                strings = strings,
            )
        }

        return runningDecision(
            hostName = hostName,
            conn = conn,
            nextIdleCheckDelayMs = null,
            strings = strings,
        )
    }

    private fun runningDecision(
        hostName: String,
        conn: HostConnectionState,
        nextIdleCheckDelayMs: Long?,
        strings: KeepAliveStrings,
    ): KeepAliveDecision {
        val connected = conn as? HostConnectionState.Connected
        val route = connected?.route
        val rtt = connected?.rttMs
        val connecting = conn is HostConnectionState.Connecting
        val reconnecting = connected == null && !connecting

        val title = when {
            connected != null -> strings.connectedTitle(hostName)
            connecting -> strings.connectingTitle(hostName)
            else -> strings.reconnectingTitle(hostName)
        }
        val body = when {
            route != null && rtt != null -> strings.bodyRouteRtt(routeLabel(route, strings), rtt)
            route != null -> strings.bodyRoute(routeLabel(route, strings))
            else -> strings.bodyKeepingWarm
        }
        return KeepAliveDecision(
            shouldRunService = true,
            shouldTriggerIdleSleep = false,
            nextIdleCheckDelayMs = nextIdleCheckDelayMs,
            status = KeepAliveStatus.Active(
                hostName = hostName,
                route = route,
                rttMs = rtt,
                connecting = connecting,
                reconnecting = reconnecting,
            ),
            notificationTitle = title,
            notificationBody = body,
        )
    }

    private fun stopped(status: KeepAliveStatus): KeepAliveDecision = KeepAliveDecision(
        shouldRunService = false,
        shouldTriggerIdleSleep = false,
        nextIdleCheckDelayMs = null,
        status = status,
        notificationTitle = "",
        notificationBody = "",
    )

    fun routeLabel(
        route: RouteKind,
        strings: KeepAliveStrings = KeepAliveStrings(),
    ): String = when (route) {
        RouteKind.Lan -> strings.routeLan
        RouteKind.Tailscale -> strings.routeTailscale
        RouteKind.Relay -> strings.routeRelay
    }
}
