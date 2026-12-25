package com.wycstudios.runner.android.ui.computers

import android.content.Context
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.Computer
import com.wycstudios.runner.android.models.DirectEndpoint
import com.wycstudios.runner.android.models.DirectProbeFailureKind
import com.wycstudios.runner.android.models.DirectRouteDiagnostic
import com.wycstudios.runner.android.models.RouteKind
import com.wycstudios.runner.android.services.connection.HostConnectionState

enum class MapNodeRole { Active, Standby, Unpaired }

data class MapComputerNode(
    val computer: Computer,
    val role: MapNodeRole,
    val route: RouteKind?,
    val rttMs: Int?,
)

data class ComputersMapProjection(
    val reachableNodes: List<MapComputerNode>,
    val offlineComputers: List<Computer>,
    val activeNode: MapComputerNode?,
    val standbyCount: Int,
    val unpairedOnlineCount: Int,
)

object ComputersMapProjector {
    /**
     * Classifies paired and unpaired computers by actual connectivity rather than selection:
     * - Actively connected host -> [MapNodeRole.Active] with its connected route/RTT
     * - Online, non-turned-off paired hosts -> [MapNodeRole.Standby] using ONLY verified reachable
     *   route (`activeRoute`) or Relay fallback when Relay-configured (never claiming a failed LAN/TS route)
     * - Turned off or offline paired hosts -> [offlineComputers] tray
     * - Online unpaired Hub hosts -> [MapNodeRole.Unpaired]
     */
    fun project(
        computers: List<Computer>,
        openHostFingerprint: String?,
        activeConnection: HostConnectionState?,
    ): ComputersMapProjection {
        val connected = activeConnection as? HostConnectionState.Connected
        val reachable = ArrayList<MapComputerNode>()
        val offline = ArrayList<Computer>()
        var activeNode: MapComputerNode? = null
        var standbyCount = 0
        var unpairedOnline = 0

        val paired = computers.filter { it.paired }
        val unpaired = computers.filter { !it.paired }

        // Place active connected computer first when genuinely connected.
        val activeComp = paired.firstOrNull { it.fingerprint == openHostFingerprint }
        if (activeComp != null) {
            if (!activeComp.isTurnedOff && connected != null) {
                val node = MapComputerNode(
                    computer = activeComp,
                    role = MapNodeRole.Active,
                    route = connected.route,
                    rttMs = connected.rttMs,
                )
                activeNode = node
                reachable.add(node)
            } else if (!activeComp.isTurnedOff && activeComp.online) {
                val route = verifiedStandbyRoute(activeComp)
                reachable.add(
                    MapComputerNode(
                        computer = activeComp,
                        role = MapNodeRole.Standby,
                        route = route,
                        rttMs = if (route != null && route != RouteKind.Relay) activeComp.activeRttMs else null,
                    ),
                )
                standbyCount++
            } else {
                offline.add(activeComp)
            }
        }

        for (comp in paired) {
            if (comp.fingerprint == openHostFingerprint) continue
            if (!comp.isTurnedOff && comp.online) {
                val route = verifiedStandbyRoute(comp)
                reachable.add(
                    MapComputerNode(
                        computer = comp,
                        role = MapNodeRole.Standby,
                        route = route,
                        rttMs = if (route != null && route != RouteKind.Relay) comp.activeRttMs else null,
                    ),
                )
                standbyCount++
            } else {
                offline.add(comp)
            }
        }

        for (comp in unpaired) {
            if (comp.online) {
                reachable.add(
                    MapComputerNode(
                        computer = comp,
                        role = MapNodeRole.Unpaired,
                        route = if (comp.relayConfigured) RouteKind.Relay else null,
                        rttMs = null,
                    ),
                )
                unpairedOnline++
            }
        }

        return ComputersMapProjection(
            reachableNodes = reachable,
            offlineComputers = offline,
            activeNode = activeNode,
            standbyCount = standbyCount,
            unpairedOnlineCount = unpairedOnline,
        )
    }

    fun verifiedStandbyRoute(computer: Computer): RouteKind? {
        if (computer.activeRoute != null) return computer.activeRoute
        val disabled = computer.routeOverride?.disabled.orEmpty()
        return if (computer.relayConfigured && RouteKind.Relay !in disabled) RouteKind.Relay else null
    }
}

data class RouteRowModel(
    val kind: RouteKind,
    val title: String,
    val subtitle: String,
    val badgeText: String,
    val badgeActive: Boolean,
    val badgeWarning: Boolean,
    val enabled: Boolean,
    val configured: Boolean,
    val editable: Boolean,
    val endpoint: DirectEndpoint?,
)

data class RouteControlProjection(
    val orderedRoutes: List<RouteKind>,
    val rows: List<RouteRowModel>,
    val isTurnedOff: Boolean,
    val hasCustomPolicy: Boolean,
)

data class RouteControlStrings(
    val titleLan: String = "Local network",
    val titleTailscale: String = "Tailscale",
    val titleRelay: String = "Runner relay",
    val shortLan: String = "LAN",
    val shortTailscale: String = "Tailscale",
    val shortRelay: String = "Relay",
    val badgeOff: String = "Off",
    val badgeSignIn: String = "Sign in",
    val badgeNotSet: String = "Not set",
    val badgeActive: String = "Active",
    val badgeReady: String = "Ready",
    val badgePermission: String = "Permission",
    val badgeRttMs: (Int) -> String = { "$it ms" },
    val subtitleRelaySignIn: String = "Sign in to Runner Hub for fallback",
    val subtitleRelayNotLinked: String = "Not linked to Runner relay",
    val subtitleRelayFallback: String = "Cloud fallback",
    val subtitleTapToAdd: String = "Tap to add address",
    val diagTimedOut: String = "Timed out",
    val diagRefused: String = "Refused",
    val diagKeyMismatch: String = "Key mismatch",
    val diagUnreachable: String = "Unreachable",
) {
    companion object {
        fun fromContext(context: Context): RouteControlStrings = RouteControlStrings(
            titleLan = context.getString(R.string.route_local_network),
            titleTailscale = context.getString(R.string.route_tailscale),
            titleRelay = context.getString(R.string.route_runner_relay),
            shortLan = context.getString(R.string.route_lan),
            shortTailscale = context.getString(R.string.route_tailscale),
            shortRelay = context.getString(R.string.route_relay),
            badgeOff = context.getString(R.string.route_badge_off),
            badgeSignIn = context.getString(R.string.route_badge_sign_in),
            badgeNotSet = context.getString(R.string.route_badge_not_set),
            badgeActive = context.getString(R.string.route_badge_active),
            badgeReady = context.getString(R.string.route_badge_ready),
            badgePermission = context.getString(R.string.route_badge_permission),
            badgeRttMs = { rtt -> context.getString(R.string.common_ms, rtt) },
            subtitleRelaySignIn = context.getString(R.string.route_relay_sign_in_hint),
            subtitleRelayNotLinked = context.getString(R.string.route_relay_not_linked),
            subtitleRelayFallback = context.getString(R.string.route_relay_cloud_fallback),
            subtitleTapToAdd = context.getString(R.string.route_tap_to_add_address),
            diagTimedOut = context.getString(R.string.route_diag_timed_out),
            diagRefused = context.getString(R.string.route_diag_refused),
            diagKeyMismatch = context.getString(R.string.route_diag_key_mismatch),
            diagUnreachable = context.getString(R.string.route_diag_unreachable),
        )
    }
}

object RouteControlProjector {
    fun project(
        computer: Computer,
        activeConnectionState: HostConnectionState?,
        globalDefaultPriority: List<RouteKind>,
        isSignedIn: Boolean,
        hasLanPermission: Boolean = true,
        strings: RouteControlStrings = RouteControlStrings(),
    ): RouteControlProjection {
        val policy = computer.routeOverride
        val ordered = if (policy != null && !policy.useDefault && policy.order.isNotEmpty()) {
            RouteKind.normalizePriority(policy.order)
        } else {
            RouteKind.normalizePriority(globalDefaultPriority)
        }
        val disabled = policy?.disabled.orEmpty()
        val turnedOff = computer.isTurnedOff
        val connected = activeConnectionState as? HostConnectionState.Connected

        val rows = ordered.map { kind ->
            val enabled = !turnedOff && kind !in disabled
            when (kind) {
                RouteKind.Lan -> buildDirectRow(
                    kind = RouteKind.Lan,
                    title = strings.titleLan,
                    endpoint = computer.lanEndpoint,
                    diagnostic = computer.lanDiagnostic,
                    enabled = enabled,
                    isActiveConnected = connected?.route == RouteKind.Lan,
                    activeRttMs = if (connected?.route == RouteKind.Lan) connected.rttMs
                    else if (connected == null && computer.activeRoute == RouteKind.Lan) computer.activeRttMs else null,
                    turnedOff = turnedOff,
                    permissionBlocked = !hasLanPermission,
                    strings = strings,
                )
                RouteKind.Tailscale -> buildDirectRow(
                    kind = RouteKind.Tailscale,
                    title = strings.titleTailscale,
                    endpoint = computer.tailscaleEndpoint,
                    diagnostic = computer.tailscaleDiagnostic,
                    enabled = enabled,
                    isActiveConnected = connected?.route == RouteKind.Tailscale,
                    activeRttMs = if (connected?.route == RouteKind.Tailscale) connected.rttMs
                    else if (connected == null && computer.activeRoute == RouteKind.Tailscale) computer.activeRttMs else null,
                    turnedOff = turnedOff,
                    permissionBlocked = false,
                    strings = strings,
                )
                RouteKind.Relay -> {
                    val configured = computer.relayConfigured
                    val activeRelay = connected?.route == RouteKind.Relay
                    val badgeText = when {
                        turnedOff || !enabled -> strings.badgeOff
                        !isSignedIn -> strings.badgeSignIn
                        !configured -> strings.badgeNotSet
                        activeRelay -> connected?.rttMs?.let { strings.badgeRttMs(it) } ?: strings.badgeActive
                        else -> strings.badgeReady
                    }
                    val subtitle = when {
                        !isSignedIn -> strings.subtitleRelaySignIn
                        !configured -> strings.subtitleRelayNotLinked
                        else -> strings.subtitleRelayFallback
                    }
                    RouteRowModel(
                        kind = RouteKind.Relay,
                        title = strings.titleRelay,
                        subtitle = subtitle,
                        badgeText = badgeText,
                        badgeActive = enabled && activeRelay,
                        badgeWarning = false,
                        enabled = enabled,
                        configured = configured && isSignedIn,
                        editable = false,
                        endpoint = null,
                    )
                }
            }
        }

        val hasCustom = policy != null && !policy.isDefault
        return RouteControlProjection(
            orderedRoutes = ordered,
            rows = rows,
            isTurnedOff = turnedOff,
            hasCustomPolicy = hasCustom,
        )
    }

    fun moveRoute(order: List<RouteKind>, fromIndex: Int, toIndex: Int): List<RouteKind> {
        val normalized = RouteKind.normalizePriority(order)
        if (fromIndex !in normalized.indices || toIndex !in normalized.indices || fromIndex == toIndex) {
            return normalized
        }
        val mutable = normalized.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    fun shortLabel(kind: RouteKind, strings: RouteControlStrings = RouteControlStrings()): String = when (kind) {
        RouteKind.Lan -> strings.shortLan
        RouteKind.Tailscale -> strings.shortTailscale
        RouteKind.Relay -> strings.shortRelay
    }

    private fun buildDirectRow(
        kind: RouteKind,
        title: String,
        endpoint: DirectEndpoint?,
        diagnostic: DirectRouteDiagnostic?,
        enabled: Boolean,
        isActiveConnected: Boolean,
        activeRttMs: Int?,
        turnedOff: Boolean,
        permissionBlocked: Boolean,
        strings: RouteControlStrings,
    ): RouteRowModel {
        val configured = endpoint != null
        val diagLabel = diagnostic?.let { diagnosticText(it.kind, strings) }
        val badgeText = when {
            turnedOff || !enabled -> strings.badgeOff
            !configured -> strings.badgeNotSet
            permissionBlocked -> strings.badgePermission
            isActiveConnected -> activeRttMs?.let { strings.badgeRttMs(it) } ?: strings.badgeActive
            activeRttMs != null -> strings.badgeRttMs(activeRttMs)
            diagLabel != null -> diagLabel
            else -> strings.badgeReady
        }
        return RouteRowModel(
            kind = kind,
            title = title,
            subtitle = endpoint?.formatHostPort() ?: strings.subtitleTapToAdd,
            badgeText = badgeText,
            badgeActive = enabled && !permissionBlocked && (isActiveConnected || activeRttMs != null),
            badgeWarning = enabled && (permissionBlocked || (diagLabel != null && !isActiveConnected && activeRttMs == null)),
            enabled = enabled,
            configured = configured,
            editable = true,
            endpoint = endpoint,
        )
    }

    private fun diagnosticText(kind: DirectProbeFailureKind, strings: RouteControlStrings): String = when (kind) {
        DirectProbeFailureKind.TimedOut -> strings.diagTimedOut
        DirectProbeFailureKind.ConnectionRefused -> strings.diagRefused
        DirectProbeFailureKind.HostMismatch -> strings.diagKeyMismatch
        DirectProbeFailureKind.Unreachable -> strings.diagUnreachable
    }
}
