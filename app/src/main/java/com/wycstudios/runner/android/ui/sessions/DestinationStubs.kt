package com.wycstudios.runner.android.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wycstudios.runner.android.models.companion.Checkout
import com.wycstudios.runner.android.models.companion.Mission
import com.wycstudios.runner.android.models.companion.MissionState
import com.wycstudios.runner.android.models.companion.Session
import com.wycstudios.runner.android.models.companion.SessionKind
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.models.companion.Tab
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.ui.components.RoleAvatar
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.RuntimeMark
import com.wycstudios.runner.android.ui.components.StatusGlyph
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

internal data class SessionStubPresentation(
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
        ): SessionStubPresentation {
            val hasSeenLive = lastKnownSession != null
            val isEnded = overviewLoaded && session == null && (hasSeenLive || confirmedAbsent)
            val isLoading = session == null && !isEnded && !refreshFailed
            val effective = session ?: lastKnownSession
            val title = tab?.name?.ifBlank { null }
                ?: session?.title?.ifBlank { null }
                ?: lastKnownTabName?.ifBlank { null }
                ?: lastKnownSession?.title?.ifBlank { null }
                ?: when {
                    isEnded -> "Ended session"
                    isLoading -> "Loading session…"
                    else -> "Session unavailable"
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
            return SessionStubPresentation(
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

internal data class MissionStubPresentation(
    val title: String,
    val stateLabel: String?,
    val isEnded: Boolean,
    val isLoading: Boolean,
    val isRunning: Boolean,
    val canToggleRunning: Boolean,
) {
    companion object {
        fun project(
            overviewLoaded: Boolean,
            missionId: String,
            mission: Mission?,
            lastKnownMission: Mission? = null,
            confirmedAbsent: Boolean = false,
            refreshFailed: Boolean = false,
        ): MissionStubPresentation {
            val hasSeenLive = lastKnownMission != null
            val isEnded = overviewLoaded && mission == null && (hasSeenLive || confirmedAbsent)
            val isLoading = mission == null && !isEnded && !refreshFailed
            val title = mission?.title?.ifBlank { null }
                ?: lastKnownMission?.title?.ifBlank { null }
                ?: when {
                    isEnded -> "Ended mission"
                    isLoading -> "Loading mission…"
                    else -> "Mission unavailable"
                }
            val stateLabel = when {
                isEnded -> "ended"
                isLoading -> "loading"
                mission == null -> "unavailable"
                else -> mission.state.wireValue
            }
            return MissionStubPresentation(
                title = title,
                stateLabel = stateLabel,
                isEnded = isEnded,
                isLoading = isLoading,
                isRunning = mission?.state?.effective() == MissionState.Running,
                canToggleRunning = mission != null,
            )
        }
    }
}

private class SessionStubMetadataCache {
    var session: Session? = null
    var tabName: String? = null
}

private class MissionStubMetadataCache {
    var mission: Mission? = null
}

@Composable
fun SessionStubScreen(
    hostName: String,
    hostStore: HostStore,
    sessionId: String,
    tabId: String?,
    onBack: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val overview by hostStore.overview.collectAsState()
    val terminals by hostStore.terminals.collectAsState()
    val session = overview?.sessions?.get(sessionId)
    val tab = tabId?.let { id -> overview?.tabs?.firstOrNull { it.id == id } }
    val terminalState = terminals[sessionId]
    var actionError by remember(sessionId) { mutableStateOf<String?>(null) }
    var actionPending by remember(sessionId) { mutableStateOf(false) }
    var confirmedAbsent by remember(sessionId) { mutableStateOf(false) }
    var refreshFailed by remember(sessionId) { mutableStateOf(false) }

    val cache = remember(sessionId, tabId) { SessionStubMetadataCache() }
    if (session != null) {
        cache.session = session
    }
    tab?.name?.ifBlank { null }?.let { cache.tabName = it }

    LaunchedEffect(sessionId) {
        if (hostStore.overview.value?.sessions?.containsKey(sessionId) != true && cache.session == null) {
            val res = hostStore.refreshOverview()
            if (res.isSuccess) {
                if (hostStore.overview.value?.sessions?.containsKey(sessionId) != true) {
                    confirmedAbsent = true
                }
            } else {
                refreshFailed = true
            }
        }
    }

    val presentation = SessionStubPresentation.project(
        overviewLoaded = overview != null,
        sessionId = sessionId,
        session = session,
        tab = tab,
        lastKnownSession = cache.session,
        lastKnownTabName = cache.tabName,
        confirmedAbsent = confirmedAbsent,
        refreshFailed = refreshFailed,
    )

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact 50 dp single-row header aligned with mobile terminal design.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(RunnerIcons.ArrowLeft, "Back", tint = colors.fg, modifier = Modifier.size(20.dp))
            }
            when {
                !presentation.roleHandle.isNullOrBlank() -> RoleAvatar(seed = presentation.roleHandle, size = 22.dp)
                presentation.kind?.effective() == SessionKind.Shell -> Icon(
                    RunnerIcons.Terminal,
                    null,
                    tint = if (presentation.isEnded) colors.fg3 else colors.accent,
                    modifier = Modifier.size(18.dp),
                )
                else -> RuntimeMark(runtime = presentation.runtime, size = 18.dp)
            }
            Text(
                text = presentation.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (session != null || presentation.isEnded) {
                StatusGlyph(status = presentation.status, unread = presentation.unread, size = 18.dp)
            }
            if (presentation.canToggleRunning) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.raised)
                        .clickable(enabled = !actionPending) {
                            actionPending = true
                            actionError = null
                            scope.launch {
                                try {
                                    val res = if (presentation.isStopped) {
                                        hostStore.resumeSession(sessionId)
                                    } else {
                                        hostStore.stopSession(sessionId)
                                    }
                                    res.onFailure { actionError = it.message }
                                    res.onSuccess { hostStore.refreshOverview() }
                                } finally {
                                    actionPending = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (presentation.isStopped) RunnerIcons.Play else RunnerIcons.StopSquare,
                        contentDescription = if (presentation.isStopped) "Resume session" else "Stop session",
                        tint = if (presentation.isStopped) colors.accent else colors.fg2,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.line)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (presentation.isEnded) {
                RunnerCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Session ended",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = "This session is no longer running on $hostName.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                        )
                        RunnerSecondaryButton(
                            text = "Back",
                            onClick = onBack,
                        )
                    }
                }
            }

            RunnerSectionLabel(text = if (session != null) "Live session metadata" else "Session metadata")
            RunnerCard {
                MetadataRow("Computer", hostName)
                RunnerDivider()
                MetadataRow("Session ID", sessionId, mono = true)
                if (presentation.kindLabel != null) {
                    RunnerDivider()
                    MetadataRow("Kind", presentation.kindLabel)
                }
                if (!presentation.runtime.isNullOrBlank()) {
                    RunnerDivider()
                    MetadataRow("Runtime", presentation.runtime)
                }
                if (!presentation.model.isNullOrBlank()) {
                    RunnerDivider()
                    MetadataRow("Model", presentation.model)
                }
                RunnerDivider()
                MetadataRow("Status", presentation.statusLabel)
                if (!presentation.branch.isNullOrBlank()) {
                    RunnerDivider()
                    MetadataRow("Branch", presentation.branch, mono = true)
                }
                if (!presentation.cwd.isNullOrBlank()) {
                    RunnerDivider()
                    MetadataRow("Folder", presentation.cwd, mono = true)
                }
            }

            if (session != null) {
                RunnerSectionLabel(text = "Draft continuity (retained in HostStore)")
                RunnerCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = terminalState?.draftText.orEmpty(),
                            onValueChange = { hostStore.updateDraft(sessionId, it) },
                            placeholder = {
                                Text(
                                    text = "Unsent draft stays intact across rotation & host switches…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.fg3,
                                )
                            },
                            textStyle = MaterialTheme.typography.bodySmall.copy(color = colors.fg),
                            minLines = 2,
                            maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.accent,
                                unfocusedBorderColor = colors.lineStrong,
                                focusedContainerColor = colors.raised,
                                unfocusedContainerColor = colors.raised,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Live Ghostty VT terminal rendering and key-bar input land in M3.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg3,
                        )
                    }
                }
            }

            if (actionError != null) {
                Text(actionError!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
            }
        }
    }
}

@Composable
fun MissionStubScreen(
    hostName: String,
    hostStore: HostStore,
    missionId: String,
    onBack: () -> Unit,
    onOpenAgentSession: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val overview by hostStore.overview.collectAsState()
    val mission = overview?.missions?.firstOrNull { it.id == missionId }
    var actionError by remember(missionId) { mutableStateOf<String?>(null) }
    var actionPending by remember(missionId) { mutableStateOf(false) }
    var confirmedAbsent by remember(missionId) { mutableStateOf(false) }
    var refreshFailed by remember(missionId) { mutableStateOf(false) }

    val cache = remember(missionId) { MissionStubMetadataCache() }
    if (mission != null) {
        cache.mission = mission
    }

    LaunchedEffect(missionId) {
        val present = hostStore.overview.value?.missions?.any { it.id == missionId } == true
        if (!present && cache.mission == null) {
            val res = hostStore.refreshOverview()
            if (res.isSuccess) {
                if (hostStore.overview.value?.missions?.any { it.id == missionId } != true) {
                    confirmedAbsent = true
                }
            } else {
                refreshFailed = true
            }
        }
    }

    val presentation = MissionStubPresentation.project(
        overviewLoaded = overview != null,
        missionId = missionId,
        mission = mission,
        lastKnownMission = cache.mission,
        confirmedAbsent = confirmedAbsent,
        refreshFailed = refreshFailed,
    )

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Icon(RunnerIcons.ArrowLeft, "Back", tint = colors.fg, modifier = Modifier.size(20.dp))
            }
            Icon(
                RunnerIcons.Flag,
                null,
                tint = if (presentation.isEnded) colors.fg3 else colors.accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = presentation.title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (presentation.canToggleRunning) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.raised)
                        .clickable(enabled = !actionPending) {
                            actionPending = true
                            actionError = null
                            scope.launch {
                                try {
                                    val res = if (presentation.isRunning) {
                                        hostStore.stopMission(missionId)
                                    } else {
                                        hostStore.resumeMission(missionId).map { }
                                    }
                                    res.onFailure { actionError = it.message }
                                    res.onSuccess { hostStore.refreshOverview() }
                                } finally {
                                    actionPending = false
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (presentation.isRunning) RunnerIcons.StopSquare else RunnerIcons.Play,
                        contentDescription = if (presentation.isRunning) "Stop mission" else "Resume mission",
                        tint = if (presentation.isRunning) colors.fg2 else colors.accent,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
        HorizontalDivider(thickness = 1.dp, color = colors.line)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (presentation.isEnded) {
                RunnerCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Mission ended",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.fg,
                        )
                        Text(
                            text = "This mission is no longer present on $hostName.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.fg2,
                        )
                        RunnerSecondaryButton(
                            text = "Back",
                            onClick = onBack,
                        )
                    }
                }
            }

            RunnerSectionLabel(text = "Mission overview")
            RunnerCard {
                MetadataRow("Computer", hostName)
                RunnerDivider()
                MetadataRow("Mission ID", missionId, mono = true)
                if (mission == null && presentation.stateLabel != null) {
                    RunnerDivider()
                    MetadataRow("State", presentation.stateLabel)
                } else if (mission != null) {
                    RunnerDivider()
                    MetadataRow("Crew", mission.crew)
                    RunnerDivider()
                    MetadataRow("State", mission.state.wireValue)
                    mission.phase?.let { phase ->
                        RunnerDivider()
                        MetadataRow("Phase", phase.wireValue)
                    }
                    val branch = (mission.checkout as? Checkout.Git)?.branch
                    if (!branch.isNullOrBlank()) {
                        RunnerDivider()
                        MetadataRow("Branch", branch, mono = true)
                    }
                }
            }

            if (mission != null && mission.members.isNotEmpty()) {
                RunnerSectionLabel(text = "Crew members (${mission.members.size})")
                RunnerCard {
                    mission.members.forEachIndexed { idx, member ->
                        if (idx > 0) RunnerDivider()
                        val memberSession = overview?.sessions?.get(member.session)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenAgentSession(member.session) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RoleAvatar(seed = member.handle, size = 26.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "@${member.handle}",
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.fg,
                                    )
                                    if (member.lead) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.accentTint)
                                                .border(1.dp, colors.accentBorder, RoundedCornerShape(6.dp))
                                                .padding(horizontal = 6.dp, vertical = 1.dp),
                                        ) {
                                            Text("lead", style = MaterialTheme.typography.labelSmall, color = colors.accent)
                                        }
                                    }
                                }
                                if (!memberSession?.runtime.isNullOrBlank()) {
                                    Text(
                                        text = listOfNotNull(memberSession?.runtime, memberSession?.model).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.fg2,
                                    )
                                }
                            }
                            StatusGlyph(
                                status = memberSession?.status?.status ?: Status.Idle,
                                unread = memberSession?.status?.unread ?: false,
                                size = 17.dp,
                            )
                            Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

            if (mission != null && mission.asks.isNotEmpty()) {
                RunnerSectionLabel(text = "Pending asks (${mission.asks.size})")
                RunnerCard(backgroundColor = colors.warnTint, borderColor = colors.warnBorder) {
                    mission.asks.forEachIndexed { idx, ask ->
                        if (idx > 0) RunnerDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "From @${ask.from}",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.warn,
                            )
                            Text(
                                text = ask.prompt,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.fg,
                            )
                        }
                    }
                }
            }

            Text(
                text = "Full Markdown Mission Feed, docked Ask cards, and targeted @agent replies land in M4.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg3,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            if (actionError != null) {
                Text(actionError!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
    mono: Boolean = false,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.fg2,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            ),
            color = colors.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
