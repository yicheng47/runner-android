package com.wycstudios.runner.android.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.wycstudios.runner.android.models.companion.Catalog
import com.wycstudios.runner.android.models.companion.FolderPage
import com.wycstudios.runner.android.models.companion.Overview
import com.wycstudios.runner.android.stores.HostStore
import com.wycstudios.runner.android.ui.components.CrewAvatarGrid
import com.wycstudios.runner.android.ui.components.RoleAvatar
import com.wycstudios.runner.android.ui.components.RunnerCard
import com.wycstudios.runner.android.ui.components.RunnerDivider
import com.wycstudios.runner.android.ui.components.RunnerIcons
import com.wycstudios.runner.android.ui.components.RuntimeMark
import com.wycstudios.runner.android.ui.theme.RunnerThemeTokens
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatSheet(
    hostName: String,
    hostStore: HostStore,
    catalog: Catalog?,
    overview: Overview?,
    initialRoleId: String? = null,
    onDismiss: () -> Unit,
    onCreated: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val availableRuntimes = remember(catalog) {
        catalog?.runtimes?.filter { it.available && it.enabled }.orEmpty()
    }
    val initialRole = remember(catalog, initialRoleId) {
        initialRoleId?.let { id -> catalog?.roles?.firstOrNull { it.id == id } }
    }
    var selectedRoleId by remember { mutableStateOf(initialRoleId) }
    var selectedRuntime by remember { mutableStateOf(initialRole?.runtime ?: availableRuntimes.firstOrNull()?.name) }
    val runtimeObj = availableRuntimes.firstOrNull { it.name == selectedRuntime }
    var selectedModel by remember {
        mutableStateOf(initialRole?.model ?: runtimeObj?.defaultModel ?: runtimeObj?.models?.firstOrNull()?.value)
    }
    var selectedEffort by remember {
        mutableStateOf(initialRole?.effort ?: runtimeObj?.defaultEffort ?: runtimeObj?.efforts?.firstOrNull()?.value)
    }

    val projectOptions = remember(catalog, overview) {
        val fromCat = catalog?.projects.orEmpty()
        if (fromCat.isNotEmpty()) fromCat else overview?.projects?.map {
            com.wycstudios.runner.android.models.companion.CatalogProject(it.id, it.name, null)
        }.orEmpty()
    }
    var selectedProjectId by remember { mutableStateOf(projectOptions.firstOrNull()?.id) }
    var selectedFolder by remember {
        mutableStateOf(
            projectOptions.firstOrNull { it.id == selectedProjectId }?.path
                ?: catalog?.recentFolders?.firstOrNull()
                ?: "",
        )
    }

    LaunchedEffect(availableRuntimes, projectOptions) {
        if (selectedRuntime == null && availableRuntimes.isNotEmpty()) {
            val first = availableRuntimes.first()
            selectedRuntime = first.name
            selectedModel = first.defaultModel ?: first.models.firstOrNull()?.value
            selectedEffort = first.defaultEffort ?: first.efforts.firstOrNull()?.value
        }
        if (selectedProjectId == null && projectOptions.isNotEmpty()) {
            val first = projectOptions.first()
            selectedProjectId = first.id
            if (selectedFolder.isBlank() && !first.path.isNullOrBlank()) {
                selectedFolder = first.path
            }
        }
    }

    var runtimeMenu by remember { mutableStateOf(false) }
    var roleMenu by remember { mutableStateOf(false) }
    var modelMenu by remember { mutableStateOf(false) }
    var effortMenu by remember { mutableStateOf(false) }
    var projectMenu by remember { mutableStateOf(false) }
    var browsingFolders by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(catalog == null) {
        if (catalog == null) hostStore.refreshCatalog()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        if (browsingFolders) {
            HostFolderPickerPanel(
                hostStore = hostStore,
                initialPath = selectedFolder.takeIf { it.isNotBlank() },
                recentFolders = catalog?.recentFolders.orEmpty(),
                onBack = { browsingFolders = false },
                onSelect = { path ->
                    selectedFolder = path
                    browsingFolders = false
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SheetHeaderBar(
                    title = "New chat",
                    subtitle = "on $hostName",
                    actionLabel = if (busy) "Starting…" else "Start",
                    actionEnabled = !busy && (selectedRuntime != null || selectedRoleId != null),
                    onCancel = onDismiss,
                    onAction = {
                        busy = true
                        error = null
                        scope.launch {
                            val res = hostStore.startChat(
                                role = selectedRoleId,
                                runtime = selectedRuntime,
                                model = selectedModel,
                                effort = selectedEffort,
                                project = selectedProjectId,
                                cwd = selectedFolder.trim().takeIf { it.isNotEmpty() },
                            )
                            busy = false
                            res.fold(
                                onSuccess = { onCreated(it.session) },
                                onFailure = { error = it.message ?: "Failed to start chat." },
                            )
                        }
                    },
                )

                RunnerCard(backgroundColor = colors.bg) {
                    Box {
                        SheetFormRow(
                            label = "Agent",
                            value = runtimeObj?.label ?: selectedRuntime ?: "Default",
                            leading = { RuntimeMark(runtime = selectedRuntime, size = 16.dp) },
                            onClick = { if (availableRuntimes.isNotEmpty()) runtimeMenu = true },
                        )
                        DropdownMenu(
                            expanded = runtimeMenu,
                            onDismissRequest = { runtimeMenu = false },
                            containerColor = colors.panel,
                        ) {
                            for (rt in availableRuntimes) {
                                DropdownMenuItem(
                                    leadingIcon = { RuntimeMark(runtime = rt.name, size = 16.dp) },
                                    text = { Text(rt.label, color = colors.fg) },
                                    trailingIcon = {
                                        if (rt.name == selectedRuntime) {
                                            Icon(RunnerIcons.Check, null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                        }
                                    },
                                    onClick = {
                                        selectedRuntime = rt.name
                                        selectedModel = rt.defaultModel ?: rt.models.firstOrNull()?.value
                                        selectedEffort = rt.defaultEffort ?: rt.efforts.firstOrNull()?.value
                                        runtimeMenu = false
                                    },
                                )
                            }
                        }
                    }

                    RunnerDivider()

                    val roles = catalog?.roles.orEmpty()
                    val roleObj = roles.firstOrNull { it.id == selectedRoleId }
                    Box {
                        SheetFormRow(
                            label = "Role",
                            value = roleObj?.name ?: "None",
                            leading = roleObj?.let { r -> { RoleAvatar(seed = r.handle.ifBlank { r.name }, size = 18.dp) } },
                            onClick = { roleMenu = true },
                        )
                        DropdownMenu(
                            expanded = roleMenu,
                            onDismissRequest = { roleMenu = false },
                            containerColor = colors.panel,
                        ) {
                            DropdownMenuItem(
                                text = { Text("None", color = colors.fg2) },
                                onClick = {
                                    selectedRoleId = null
                                    roleMenu = false
                                },
                            )
                            for (r in roles) {
                                DropdownMenuItem(
                                    leadingIcon = { RoleAvatar(seed = r.handle.ifBlank { r.name }, size = 18.dp) },
                                    text = { Text(r.name, color = colors.fg) },
                                    onClick = {
                                        selectedRoleId = r.id
                                        if (r.runtime.isNotBlank()) selectedRuntime = r.runtime
                                        if (!r.model.isNullOrBlank()) selectedModel = r.model
                                        if (!r.effort.isNullOrBlank()) selectedEffort = r.effort
                                        roleMenu = false
                                    },
                                )
                            }
                        }
                    }

                    if (!runtimeObj?.models.isNullOrEmpty()) {
                        RunnerDivider()
                        val modelLabel = runtimeObj!!.models.firstOrNull { it.value == selectedModel }?.label ?: selectedModel ?: "Default"
                        Box {
                            SheetFormRow(
                                label = "Model",
                                value = modelLabel,
                                onClick = { modelMenu = true },
                            )
                            DropdownMenu(
                                expanded = modelMenu,
                                onDismissRequest = { modelMenu = false },
                                containerColor = colors.panel,
                            ) {
                                for (opt in runtimeObj.models) {
                                    DropdownMenuItem(
                                        text = { Text(opt.label, color = colors.fg) },
                                        onClick = {
                                            selectedModel = opt.value
                                            modelMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (!runtimeObj?.efforts.isNullOrEmpty()) {
                        RunnerDivider()
                        val effortLabel = runtimeObj!!.efforts.firstOrNull { it.value == selectedEffort }?.label ?: selectedEffort ?: "Default"
                        Box {
                            SheetFormRow(
                                label = "Effort",
                                value = effortLabel,
                                onClick = { effortMenu = true },
                            )
                            DropdownMenu(
                                expanded = effortMenu,
                                onDismissRequest = { effortMenu = false },
                                containerColor = colors.panel,
                            ) {
                                for (opt in runtimeObj.efforts) {
                                    DropdownMenuItem(
                                        text = { Text(opt.label, color = colors.fg) },
                                        onClick = {
                                            selectedEffort = opt.value
                                            effortMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                RunnerCard(backgroundColor = colors.bg) {
                    val projectObj = projectOptions.firstOrNull { it.id == selectedProjectId }
                    Box {
                        SheetFormRow(
                            label = "Project",
                            value = projectObj?.name ?: "None",
                            onClick = { projectMenu = true },
                        )
                        DropdownMenu(
                            expanded = projectMenu,
                            onDismissRequest = { projectMenu = false },
                            containerColor = colors.panel,
                        ) {
                            DropdownMenuItem(
                                text = { Text("None", color = colors.fg2) },
                                onClick = {
                                    selectedProjectId = null
                                    projectMenu = false
                                },
                            )
                            for (p in projectOptions) {
                                DropdownMenuItem(
                                    text = { Text(p.name, color = colors.fg) },
                                    onClick = {
                                        selectedProjectId = p.id
                                        if (!p.path.isNullOrBlank()) selectedFolder = p.path
                                        projectMenu = false
                                    },
                                )
                            }
                        }
                    }
                    RunnerDivider()
                    SheetFormRow(
                        label = "Folder",
                        value = selectedFolder.ifBlank { "Choose folder…" },
                        onClick = { browsingFolders = true },
                    )
                }

                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewMissionSheet(
    hostName: String,
    hostStore: HostStore,
    catalog: Catalog?,
    overview: Overview?,
    initialCrewId: String? = null,
    onDismiss: () -> Unit,
    onCreated: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val crews = catalog?.crews.orEmpty()
    val projectOptions = remember(catalog, overview) {
        val fromCat = catalog?.projects.orEmpty()
        if (fromCat.isNotEmpty()) fromCat else overview?.projects?.map {
            com.wycstudios.runner.android.models.companion.CatalogProject(it.id, it.name, null)
        }.orEmpty()
    }

    var selectedCrewId by remember { mutableStateOf(initialCrewId ?: crews.firstOrNull()?.id) }
    var title by remember { mutableStateOf("") }
    var goal by remember { mutableStateOf("") }
    var selectedProjectId by remember { mutableStateOf(projectOptions.firstOrNull()?.id) }
    var selectedFolder by remember {
        mutableStateOf(
            projectOptions.firstOrNull { it.id == selectedProjectId }?.path
                ?: catalog?.recentFolders?.firstOrNull()
                ?: "",
        )
    }

    LaunchedEffect(crews, projectOptions) {
        if (selectedCrewId == null && crews.isNotEmpty()) {
            selectedCrewId = crews.first().id
        }
        if (selectedProjectId == null && projectOptions.isNotEmpty()) {
            val first = projectOptions.first()
            selectedProjectId = first.id
            if (selectedFolder.isBlank() && !first.path.isNullOrBlank()) {
                selectedFolder = first.path
            }
        }
    }
    var crewMenu by remember { mutableStateOf(false) }
    var projectMenu by remember { mutableStateOf(false) }
    var browsingFolders by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(catalog == null) {
        if (catalog == null) hostStore.refreshCatalog()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        if (browsingFolders) {
            HostFolderPickerPanel(
                hostStore = hostStore,
                initialPath = selectedFolder.takeIf { it.isNotBlank() },
                recentFolders = catalog?.recentFolders.orEmpty(),
                onBack = { browsingFolders = false },
                onSelect = {
                    selectedFolder = it
                    browsingFolders = false
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SheetHeaderBar(
                    title = "New mission",
                    subtitle = "on $hostName",
                    actionLabel = if (busy) "Starting…" else "Start",
                    actionEnabled = !busy && selectedCrewId != null && title.isNotBlank(),
                    onCancel = onDismiss,
                    onAction = {
                        val crew = selectedCrewId ?: return@SheetHeaderBar
                        busy = true
                        error = null
                        scope.launch {
                            val res = hostStore.startMission(
                                crew = crew,
                                title = title.trim(),
                                goal = goal.trim().takeIf { it.isNotEmpty() },
                                project = selectedProjectId,
                                cwd = selectedFolder.trim().takeIf { it.isNotEmpty() },
                            )
                            busy = false
                            res.fold(
                                onSuccess = { onCreated(it.mission) },
                                onFailure = { error = it.message ?: "Failed to start mission." },
                            )
                        }
                    },
                )

                val crewObj = crews.firstOrNull { it.id == selectedCrewId }
                RunnerCard(backgroundColor = colors.bg) {
                    Box {
                        SheetFormRow(
                            label = "Crew",
                            value = crewObj?.name ?: "Select crew",
                            leading = crewObj?.let { c ->
                                { CrewAvatarGrid(seeds = c.slots.map { it.handle.ifBlank { it.role } }, size = 22.dp) }
                            },
                            onClick = { if (crews.isNotEmpty()) crewMenu = true },
                        )
                        DropdownMenu(
                            expanded = crewMenu,
                            onDismissRequest = { crewMenu = false },
                            containerColor = colors.panel,
                        ) {
                            for (c in crews) {
                                DropdownMenuItem(
                                    leadingIcon = {
                                        CrewAvatarGrid(seeds = c.slots.map { it.handle.ifBlank { it.role } }, size = 22.dp)
                                    },
                                    text = { Text(c.name, color = colors.fg) },
                                    onClick = {
                                        selectedCrewId = c.id
                                        crewMenu = false
                                    },
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Mission title") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.lineStrong,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = goal,
                    onValueChange = { goal = it },
                    label = { Text("Goal (optional)") },
                    minLines = 2,
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.lineStrong,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                RunnerCard(backgroundColor = colors.bg) {
                    val projectObj = projectOptions.firstOrNull { it.id == selectedProjectId }
                    Box {
                        SheetFormRow(
                            label = "Project",
                            value = projectObj?.name ?: "None",
                            onClick = { projectMenu = true },
                        )
                        DropdownMenu(
                            expanded = projectMenu,
                            onDismissRequest = { projectMenu = false },
                            containerColor = colors.panel,
                        ) {
                            DropdownMenuItem(
                                text = { Text("None", color = colors.fg2) },
                                onClick = {
                                    selectedProjectId = null
                                    projectMenu = false
                                },
                            )
                            for (p in projectOptions) {
                                DropdownMenuItem(
                                    text = { Text(p.name, color = colors.fg) },
                                    onClick = {
                                        selectedProjectId = p.id
                                        if (!p.path.isNullOrBlank()) selectedFolder = p.path
                                        projectMenu = false
                                    },
                                )
                            }
                        }
                    }
                    RunnerDivider()
                    SheetFormRow(
                        label = "Folder",
                        value = selectedFolder.ifBlank { "Choose folder…" },
                        onClick = { browsingFolders = true },
                    )
                }

                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewTerminalSheet(
    hostName: String,
    hostStore: HostStore,
    catalog: Catalog?,
    overview: Overview?,
    onDismiss: () -> Unit,
    onCreated: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    val projectOptions = remember(catalog, overview) {
        val fromCat = catalog?.projects.orEmpty()
        if (fromCat.isNotEmpty()) fromCat else overview?.projects?.map {
            com.wycstudios.runner.android.models.companion.CatalogProject(it.id, it.name, null)
        }.orEmpty()
    }
    var selectedProjectId by remember { mutableStateOf(projectOptions.firstOrNull()?.id) }
    var selectedFolder by remember {
        mutableStateOf(
            projectOptions.firstOrNull { it.id == selectedProjectId }?.path
                ?: catalog?.recentFolders?.firstOrNull()
                ?: "",
        )
    }
    LaunchedEffect(projectOptions) {
        if (selectedProjectId == null && projectOptions.isNotEmpty()) {
            val first = projectOptions.first()
            selectedProjectId = first.id
            if (selectedFolder.isBlank() && !first.path.isNullOrBlank()) {
                selectedFolder = first.path
            }
        }
    }
    var projectMenu by remember { mutableStateOf(false) }
    var browsingFolders by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        if (browsingFolders) {
            HostFolderPickerPanel(
                hostStore = hostStore,
                initialPath = selectedFolder.takeIf { it.isNotBlank() },
                recentFolders = catalog?.recentFolders.orEmpty(),
                onBack = { browsingFolders = false },
                onSelect = {
                    selectedFolder = it
                    browsingFolders = false
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SheetHeaderBar(
                    title = "New terminal",
                    subtitle = "on $hostName",
                    actionLabel = if (busy) "Starting…" else "Start",
                    actionEnabled = !busy,
                    onCancel = onDismiss,
                    onAction = {
                        busy = true
                        error = null
                        scope.launch {
                            val res = hostStore.startShell(
                                project = selectedProjectId,
                                cwd = selectedFolder.trim().takeIf { it.isNotEmpty() },
                            )
                            busy = false
                            res.fold(
                                onSuccess = { onCreated(it.session) },
                                onFailure = { error = it.message ?: "Failed to start terminal." },
                            )
                        }
                    },
                )

                RunnerCard(backgroundColor = colors.bg) {
                    val projectObj = projectOptions.firstOrNull { it.id == selectedProjectId }
                    Box {
                        SheetFormRow(
                            label = "Project",
                            value = projectObj?.name ?: "None",
                            onClick = { projectMenu = true },
                        )
                        DropdownMenu(
                            expanded = projectMenu,
                            onDismissRequest = { projectMenu = false },
                            containerColor = colors.panel,
                        ) {
                            DropdownMenuItem(
                                text = { Text("None", color = colors.fg2) },
                                onClick = {
                                    selectedProjectId = null
                                    projectMenu = false
                                },
                            )
                            for (p in projectOptions) {
                                DropdownMenuItem(
                                    text = { Text(p.name, color = colors.fg) },
                                    onClick = {
                                        selectedProjectId = p.id
                                        if (!p.path.isNullOrBlank()) selectedFolder = p.path
                                        projectMenu = false
                                    },
                                )
                            }
                        }
                    }
                    RunnerDivider()
                    SheetFormRow(
                        label = "Folder",
                        value = selectedFolder.ifBlank { "Host default" },
                        onClick = { browsingFolders = true },
                    )
                }

                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewProjectSheet(
    hostName: String,
    hostStore: HostStore,
    catalog: Catalog?,
    onDismiss: () -> Unit,
    onCreated: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var selectedFolder by remember { mutableStateOf("") }
    var browsingFolders by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.panel,
        contentColor = colors.fg,
    ) {
        if (browsingFolders) {
            HostFolderPickerPanel(
                hostStore = hostStore,
                initialPath = selectedFolder.takeIf { it.isNotBlank() },
                recentFolders = catalog?.recentFolders.orEmpty(),
                onBack = { browsingFolders = false },
                onSelect = { path ->
                    selectedFolder = path
                    if (name.isBlank()) {
                        name = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
                    }
                    browsingFolders = false
                },
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SheetHeaderBar(
                    title = "New project",
                    subtitle = "on $hostName",
                    actionLabel = if (busy) "Creating…" else "Create",
                    actionEnabled = !busy && name.trim().isNotEmpty(),
                    onCancel = onDismiss,
                    onAction = {
                        busy = true
                        error = null
                        scope.launch {
                            val res = hostStore.createProject(
                                name = name.trim(),
                                path = selectedFolder.trim().takeIf { it.isNotEmpty() },
                            )
                            busy = false
                            res.fold(
                                onSuccess = { onCreated(it.project) },
                                onFailure = { error = it.message ?: "Failed to create project." },
                            )
                        }
                    },
                )

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.lineStrong,
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )

                RunnerCard(backgroundColor = colors.bg) {
                    SheetFormRow(
                        label = "Folder",
                        value = selectedFolder.ifBlank { "Choose host folder…" },
                        onClick = { browsingFolders = true },
                    )
                }

                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun HostFolderPickerPanel(
    hostStore: HostStore,
    initialPath: String?,
    recentFolders: List<String>,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<FolderPage?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    fun load(path: String?) {
        loading = true
        error = null
        scope.launch {
            val res = hostStore.listFolders(path)
            loading = false
            res.fold(
                onSuccess = { page = it },
                onFailure = { error = it.message ?: "Unable to list host folders." },
            )
        }
    }

    LaunchedEffect(initialPath) {
        load(initialPath)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeaderBar(
            title = "Choose folder",
            subtitle = page?.path ?: "Loading…",
            actionLabel = "Use",
            actionEnabled = page != null,
            onCancel = onBack,
            onAction = { page?.path?.let(onSelect) },
        )

        if (error != null) {
            Text(error!!, style = MaterialTheme.typography.bodySmall, color = colors.danger)
        }

        if (recentFolders.isNotEmpty()) {
            Text("RECENT", style = MaterialTheme.typography.labelSmall, color = colors.fg3)
            for (recent in recentFolders.take(3)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.bg)
                        .border(1.dp, colors.line, RoundedCornerShape(10.dp))
                        .clickable { onSelect(recent) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(RunnerIcons.Folder, null, tint = colors.accent, modifier = Modifier.size(16.dp))
                    Text(
                        text = recent,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = colors.fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        val curPage = page
        if (curPage != null) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.bg)
                    .border(1.dp, colors.line, RoundedCornerShape(14.dp)),
            ) {
                val parentPath = curPage.parent
                if (parentPath != null) {
                    item(key = "parent") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { load(parentPath) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(RunnerIcons.ArrowLeft, null, tint = colors.fg2, modifier = Modifier.size(16.dp))
                            Text("..", style = MaterialTheme.typography.bodyMedium, color = colors.fg2)
                        }
                    }
                }
                items(curPage.folders, key = { it }) { folder ->
                    val childPath = if (curPage.path.endsWith('/') || curPage.path.endsWith('\\')) {
                        curPage.path + folder
                    } else {
                        "${curPage.path}/$folder"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { load(childPath) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(RunnerIcons.Folder, null, tint = colors.fg2, modifier = Modifier.size(16.dp))
                        Text(
                            text = folder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.fg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(RunnerIcons.ChevronRight, null, tint = colors.fg3, modifier = Modifier.size(15.dp))
                    }
                }
            }
        } else if (loading) {
            Text("Listing folders…", style = MaterialTheme.typography.bodySmall, color = colors.fg2)
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SheetHeaderBar(
    title: String,
    subtitle: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onCancel: () -> Unit,
    onAction: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "Cancel",
            style = MaterialTheme.typography.titleSmall,
            color = colors.fg2,
            modifier = Modifier
                .clickable(onClick = onCancel)
                .padding(vertical = 6.dp, horizontal = 4.dp),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.fg,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.fg3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = actionLabel,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (actionEnabled) colors.accent else colors.fg3,
            modifier = Modifier
                .clickable(enabled = actionEnabled, onClick = onAction)
                .padding(vertical = 6.dp, horizontal = 4.dp),
        )
    }
}

@Composable
private fun SheetFormRow(
    label: String,
    value: String,
    leading: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = RunnerThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.fg2,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (leading != null) leading()
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = RunnerIcons.ChevronRight,
                contentDescription = null,
                tint = colors.fg3,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}
