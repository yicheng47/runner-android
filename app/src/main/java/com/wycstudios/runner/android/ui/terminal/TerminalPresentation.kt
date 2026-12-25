package com.wycstudios.runner.android.ui.terminal

import android.content.Context
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.companion.ActionPane
import com.wycstudios.runner.android.models.companion.Checkout
import com.wycstudios.runner.android.models.companion.ClosedReason
import com.wycstudios.runner.android.models.companion.Pane
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.SplitDirection
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.services.connection.HostConnectionState

internal data class TerminalStrings(
    val endedSession: String = "Ended session",
    val loadingSession: String = "Loading session…",
    val sessionUnavailable: String = "Session unavailable",
    val unknownTabLayout: String = "This tab layout needs a newer version of Runner",
) {
    companion object {
        fun fromContext(context: Context): TerminalStrings = TerminalStrings(
            endedSession = context.getString(R.string.terminal_ended_session),
            loadingSession = context.getString(R.string.terminal_loading_session),
            sessionUnavailable = context.getString(R.string.terminal_session_unavailable),
            unknownTabLayout = context.getString(R.string.terminal_pane_unknown_layout),
        )
    }
}

internal data class TerminalPresentation(
    val title: String,
    val kindLabel: String?,
    val status: Status,
    val statusLabel: String,
    val unread: Boolean,
    val isEnded: Boolean,
    val isLoading: Boolean,
    val isStopped: Boolean,
    val canToggleRunning: Boolean,
    val roleHandle: String?,
    val runtime: String?,
    val model: String?,
    val kind: SessionKind?,
    val branch: String?,
    val cwd: String?,
) {
    companion object {
        fun project(
            overviewLoaded: Boolean,
            sessionId: String,
            session: Session?,
            tab: Tab?,
            lastKnownSession: Session? = null,
            lastKnownTabName: String? = null,
            confirmedAbsent: Boolean = false,
            refreshFailed: Boolean = false,
            strings: TerminalStrings = TerminalStrings(),
        ): TerminalPresentation {
            val hasSeenLive = lastKnownSession != null
            val isEnded = overviewLoaded && session == null && (hasSeenLive || confirmedAbsent)
            val isLoading = session == null && !isEnded && !refreshFailed
            val effective = session ?: lastKnownSession
            val title = tab?.name?.ifBlank { null }
                ?: session?.title?.ifBlank { null }
                ?: lastKnownTabName?.ifBlank { null }
                ?: lastKnownSession?.title?.ifBlank { null }
                ?: when {
                    isEnded -> strings.endedSession
                    isLoading -> strings.loadingSession
                    else -> strings.sessionUnavailable
                }
            val status = when {
                isEnded -> Status.Stopped
                session != null -> session.status.status
                else -> Status.Idle
            }
            val statusLabel = when {
                isEnded -> "ended"
                isLoading -> "loading"
                session == null -> "unavailable"
                else -> status.wireValue
            }
            return TerminalPresentation(
                title = title,
                kindLabel = effective?.kind?.wireValue,
                status = status,
                statusLabel = statusLabel,
                unread = if (session == null) false else session.status.unread,
                isEnded = isEnded,
                isLoading = isLoading,
                isStopped = session != null && status.effective() == Status.Stopped,
                canToggleRunning = session != null,
                roleHandle = effective?.roleHandle?.ifBlank { null },
                runtime = effective?.runtime?.ifBlank { null },
                model = effective?.model?.ifBlank { null },
                kind = effective?.kind,
                branch = (effective?.checkout as? Checkout.Git)?.branch?.ifBlank { null },
                cwd = effective?.cwd?.ifBlank { null },
            )
        }
    }
}

internal enum class TerminalOverlay { Stopped, Ended }

internal fun HostConnectionState.canReconnectTerminal() =
    this is HostConnectionState.Disconnected || this is HostConnectionState.Error

internal fun TerminalPresentation.overlay(reason: ClosedReason?): TerminalOverlay? = when {
    isEnded || reason == ClosedReason.Archived -> TerminalOverlay.Ended
    !isStopped && reason == null -> null
    kind == SessionKind.Chat || kind == SessionKind.Agent -> TerminalOverlay.Stopped
    else -> TerminalOverlay.Ended
}

internal fun Pane.splitWith(
    selected: String,
    shell: String,
    id: String = "root",
    unknownLayoutMessage: String = "This tab layout needs a newer version of Runner",
): ActionPane = when (this) {
    is Pane.Leaf -> if (session == selected) {
        ActionPane.Split(id, SplitDirection.Row, listOf(50.0, 50.0),
            ActionPane.Leaf("${id}a", session), ActionPane.Leaf("${id}b", shell))
    } else ActionPane.Leaf(id, session)
    is Pane.Split -> ActionPane.Split(id, split, sizes,
        a.splitWith(selected, shell, "${id}a", unknownLayoutMessage),
        b.splitWith(selected, shell, "${id}b", unknownLayoutMessage))
    is Pane.Unknown -> error(unknownLayoutMessage)
}
