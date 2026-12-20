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
import com.wycstudios.runner.android.models.companion.Status
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.ui.components.RoleAvatar
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RunnerSecondaryButton
import com.wycstudios.runner.android.ui.components.RunnerSectionLabel
import com.wycstudios.runner.android.ui.components.StatusGlyph
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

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

private class MissionStubMetadataCache {
    var mission: Mission? = null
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
