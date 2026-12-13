package com.vyomyn.ai.feature.projects

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.vyomyn.ai.app.di.AppContainer
import com.vyomyn.ai.core.common.FormatUtils
import com.vyomyn.ai.core.designsystem.ObsidianBottomNavBar
import com.vyomyn.ai.core.designsystem.ObsidianCard
import com.vyomyn.ai.core.designsystem.ObsidianColors
import com.vyomyn.ai.core.designsystem.ObsidianDimensions
import com.vyomyn.ai.core.designsystem.ObsidianFilterPill
import com.vyomyn.ai.core.designsystem.ObsidianNavTab
import com.vyomyn.ai.core.designsystem.ObsidianScreenBackground
import com.vyomyn.ai.core.designsystem.ObsidianSecondaryButton
import com.vyomyn.ai.core.designsystem.ObsidianTopBar
import com.vyomyn.ai.core.designsystem.obsidianPressable
import com.vyomyn.ai.data.database.ProjectEntity
import com.vyomyn.ai.domain.model.ProjectDocument
import com.vyomyn.ai.domain.model.ProjectStatus
import com.vyomyn.ai.domain.model.ProjectType
import com.vyomyn.ai.ghost.api.GhostAvailabilityState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class ProjectFilterTab(val label: String) {
    ALL("All"),
    MONTAGE("Montage"),
    EDIT("Edit"),
    DRAFTS("Drafts")
}

/**
 * Projects Library matching 03_projects.png Panel 2 + Action Bottom Sheet Panel 4:
 * - Zero main-thread thumbnail decoding (P5)
 * - Direct Export action routing to ProStudioExportRoute (V3)
 * - Truthful duplicateProject / shareExportedVideo Result handling (C2, X5)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsListScreen(
    container: AppContainer,
    onOpenProjectDetails: (String) -> Unit,
    onOpenInProStudio: (String) -> Unit,
    onOpenExport: (String) -> Unit,
    onCreateNewProject: () -> Unit,
    onSelectNavTab: (ObsidianNavTab) -> Unit
) {
    val allProjects by container.projectRepository.allProjects.collectAsStateWithLifecycle(initialValue = emptyList())
    val folders by container.projectRepository.folders.collectAsStateWithLifecycle(initialValue = emptyList())
    val ghostAvailability by container.ghostGateway.availabilityProvider.availability.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedFilter by remember { mutableStateOf(ProjectFilterTab.ALL) }
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    var sheetProject by remember { mutableStateOf<ProjectEntity?>(null) }
    var renameTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var folderTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<ProjectEntity?>(null) }
    var infoBanner by remember { mutableStateOf<String?>(null) }

    val filteredProjects = remember(allProjects, selectedFilter, selectedFolder, searchQuery) {
        allProjects.filter { p ->
            val matchesFilter = when (selectedFilter) {
                ProjectFilterTab.ALL -> true
                ProjectFilterTab.MONTAGE -> p.type == ProjectType.MONTAGE.name
                ProjectFilterTab.EDIT -> p.type == ProjectType.EDIT.name
                ProjectFilterTab.DRAFTS -> p.status == ProjectStatus.DRAFT.name || p.status == ProjectStatus.INTERRUPTED.name
            }
            val matchesFolder = selectedFolder == null || p.folderName == selectedFolder
            val matchesSearch = searchQuery.isBlank() || p.name.contains(searchQuery.trim(), ignoreCase = true)
            matchesFilter && matchesFolder && matchesSearch
        }
    }

    ObsidianScreenBackground {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                ObsidianBottomNavBar(
                    selectedTab = ObsidianNavTab.PROJECTS,
                    onSelectTab = onSelectNavTab
                )
            },
            floatingActionButton = {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(ObsidianColors.SurfaceElevated)
                        .border(1.2.dp, ObsidianColors.OrangeBorderSoft, RoundedCornerShape(16.dp))
                        .testTag("projects_add_fab")
                        .obsidianPressable(onClick = onCreateNewProject),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = "New project",
                        tint = ObsidianColors.OrangeCore,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = ObsidianDimensions.MaxContentWidth)
                        .statusBarsPadding()
                        .padding(horizontal = ObsidianDimensions.ScreenHorizontalPadding)
                ) {
                    ObsidianTopBar(
                        title = "Projects",
                        actions = {
                            IconButton(
                                onClick = {
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("projects_search_toggle")
                            ) {
                                Icon(
                                    imageVector = if (searchOpen) Icons.Outlined.Close else Icons.Outlined.Search,
                                    contentDescription = "Search projects",
                                    tint = ObsidianColors.IconPrimary
                                )
                            }
                        }
                    )

                    if (searchOpen) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianColors.SurfaceInput)
                                .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (searchQuery.isEmpty()) {
                                Text("Search projects by name...", style = MaterialTheme.typography.bodyMedium, color = ObsidianColors.TextMuted)
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = ObsidianColors.TextPrimary),
                                cursorBrush = SolidColor(ObsidianColors.OrangeCore),
                                modifier = Modifier.fillMaxWidth().testTag("projects_search_input")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProjectFilterTab.entries.forEach { tab ->
                            ObsidianFilterPill(
                                text = tab.label,
                                selected = selectedFilter == tab,
                                onClick = { selectedFilter = tab },
                                testTag = "projects_filter_${tab.name.lowercase()}",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    if (folders.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ObsidianFilterPill(
                                text = "All Folders",
                                selected = selectedFolder == null,
                                onClick = { selectedFolder = null }
                            )
                            folders.forEach { folder ->
                                ObsidianFilterPill(
                                    text = folder.name,
                                    selected = selectedFolder == folder.name,
                                    onClick = { selectedFolder = folder.name }
                                )
                            }
                        }
                    }

                    infoBanner?.let { msg ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.OrangeBright)
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    if (filteredProjects.isEmpty()) {
                        ObsidianCard(
                            modifier = Modifier.fillMaxWidth().testTag("projects_empty_card"),
                            contentPadding = PaddingValues(22.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("No matching projects", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "Tap '+' to create a new Pro Studio edit or import clips in Auto Studio.",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(bottom = 84.dp)
                        ) {
                            items(filteredProjects, key = { it.id }) { project ->
                                ProjectLibraryRowCard(
                                    project = project,
                                    onClick = { onOpenProjectDetails(project.id) },
                                    onMoreClick = { sheetProject = project }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    sheetProject?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { sheetProject = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = ObsidianColors.SurfaceCardMid,
            contentColor = ObsidianColors.TextPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(bottom = 14.dp)
                ) {
                    ProjectThumbBox(thumbPath = target.thumbnailPath, durationUs = target.durationUs, widthDp = 76)
                    Column {
                        Text(target.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${FormatUtils.formatDurationUs(target.durationUs)} • ${FormatUtils.formatFileSize(target.estimatedSizeBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                HorizontalDivider(color = ObsidianColors.Divider)
                SheetActionRow(Icons.Outlined.ContentCut, "Open in Pro Studio") {
                    sheetProject = null
                    onOpenInProStudio(target.id)
                }
                SheetActionRow(Icons.Outlined.AutoAwesome, "Re-Edit with GHOST") {
                    sheetProject = null
                    infoBanner = if (ghostAvailability is GhostAvailabilityState.Available) {
                        "Opening GHOST re-edit..."
                    } else {
                        "GHOST Intelligence Engine is not installed. Use 'Open in Pro Studio' for manual editing."
                    }
                }
                SheetActionRow(Icons.Outlined.ContentCopy, "Duplicate") {
                    sheetProject = null
                    scope.launch {
                        val res = container.projectRepository.duplicateProject(target.id)
                        infoBanner = if (res.isSuccess) {
                            "Duplicated '${target.name}' with isolated local copies."
                        } else {
                            "Duplicate failed: ${res.exceptionOrNull()?.message ?: "Unknown error"}"
                        }
                    }
                }
                SheetActionRow(Icons.Outlined.Share, "Share") {
                    sheetProject = null
                    val path = target.lastExportedPath
                    if (path != null && File(path).exists()) {
                        val res = FormatUtils.shareExportedVideo(context, path, target.name)
                        if (res.isFailure) {
                            infoBanner = res.exceptionOrNull()?.message ?: "Unable to share exported video."
                        }
                    } else {
                        infoBanner = "Export this project first before sharing."
                    }
                }
                SheetActionRow(Icons.Outlined.Download, "Export") {
                    sheetProject = null
                    onOpenExport(target.id)
                }
                SheetActionRow(Icons.Outlined.Folder, "Move to Folder") {
                    sheetProject = null
                    folderTarget = target
                }
                SheetActionRow(Icons.Outlined.DriveFileRenameOutline, "Rename") {
                    sheetProject = null
                    renameTarget = target
                }
                SheetActionRow(Icons.Outlined.DeleteOutline, "Delete", destructive = true) {
                    sheetProject = null
                    deleteTarget = target
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    renameTarget?.let { target ->
        RenameProjectDialog(
            currentName = target.name,
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                renameTarget = null
                scope.launch { container.projectRepository.renameProject(target.id, newName) }
            }
        )
    }

    folderTarget?.let { target ->
        MoveToFolderDialog(
            currentFolder = target.folderName,
            existingFolders = folders.map { it.name },
            onDismiss = { folderTarget = null },
            onConfirm = { chosen ->
                folderTarget = null
                scope.launch { container.projectRepository.moveProjectToFolder(target.id, chosen) }
            }
        )
    }

    deleteTarget?.let { target ->
        ConfirmDeleteProjectDialog(
            projectName = target.name,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                scope.launch {
                    val res = runCatching { container.projectRepository.deleteProject(target.id) }
                    if (res.isFailure) {
                        infoBanner = "Delete failed: ${res.exceptionOrNull()?.message}"
                    }
                }
            }
        )
    }
}

/**
 * Project Details Screen matching 03_projects.png Panel 3:
 * - In-place playable ExoPlayer video preview (V3)
 * - Direct Change Output / Export navigation (V3)
 * - Interrupted export recovery restart button (D3)
 * - Revision-labeled export history (C1, D6)
 */
@Composable
fun ProjectDetailsScreen(
    projectId: String,
    container: AppContainer,
    onBack: () -> Unit,
    onOpenInProStudio: (String) -> Unit,
    onOpenExport: (String) -> Unit,
    onOpenGhostManagement: () -> Unit
) {
    val entity by container.projectRepository.observeProject(projectId).collectAsStateWithLifecycle(initialValue = null)
    val folders by container.projectRepository.folders.collectAsStateWithLifecycle(initialValue = emptyList())
    val exportHistory by container.projectRepository.observeExportsForProject(projectId).collectAsStateWithLifecycle(initialValue = emptyList())
    val ghostAvailability by container.ghostGateway.availabilityProvider.availability.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var loadedDoc by remember { mutableStateOf<ProjectDocument?>(null) }
    var showRename by remember { mutableStateOf(false) }
    var showFolder by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }
    var isInlinePlaying by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(projectId, entity?.revision) {
        loadedDoc = container.projectRepository.loadProjectDocument(projectId)
    }

    val playableUri = remember(entity?.lastExportedPath, loadedDoc) {
        val exported = entity?.lastExportedPath?.takeIf { File(it).exists() }
        if (exported != null) {
            Uri.fromFile(File(exported))
        } else {
            val firstAsset = loadedDoc?.videoClips?.firstOrNull()?.let { clip ->
                loadedDoc?.assets?.find { it.id == clip.assetId }
            }
            val managed = firstAsset?.managedCopyPath?.takeIf { File(it).exists() }
            if (managed != null) Uri.fromFile(File(managed)) else firstAsset?.uriString?.let(Uri::parse)
        }
    }

    val inlinePlayer = remember(context, isInlinePlaying, playableUri) {
        if (isInlinePlaying && playableUri != null) {
            runCatching {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(playableUri))
                    prepare()
                    playWhenReady = true
                }
            }.getOrNull()
        } else {
            null
        }
    }

    DisposableEffect(inlinePlayer) {
        onDispose { inlinePlayer?.release() }
    }

    ObsidianScreenBackground {
        val project = entity
        if (project == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Project not found", style = MaterialTheme.typography.bodyMedium)
            }
            return@ObsidianScreenBackground
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = ObsidianDimensions.MaxContentWidth)
                .align(Alignment.Center)
                .padding(horizontal = ObsidianDimensions.ScreenHorizontalPadding)
        ) {
            ObsidianTopBar(title = "Project Details", onBack = onBack)

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    // Playable Video Cover Preview Card (V3)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.Black)
                            .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(18.dp))
                            .obsidianPressable(onClick = {
                                if (playableUri != null) {
                                    isInlinePlaying = !isInlinePlaying
                                } else {
                                    onOpenInProStudio(project.id)
                                }
                            }),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isInlinePlaying && inlinePlayer != null) {
                            AndroidView(
                                factory = { ctx ->
                                    PlayerView(ctx).apply {
                                        useController = true
                                        player = inlinePlayer
                                    }
                                },
                                update = { pv -> pv.player = inlinePlayer },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            val bmp by produceState<Bitmap?>(initialValue = null, key1 = project.thumbnailPath) {
                                value = withContext(Dispatchers.IO) {
                                    project.thumbnailPath?.takeIf { File(it).exists() }?.let { BitmapFactory.decodeFile(it) }
                                }
                            }
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp!!.asImageBitmap(),
                                    contentDescription = "Project preview thumbnail",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(58.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x990B0B0D))
                                    .border(1.5.dp, ObsidianColors.BevelLight, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isInlinePlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = "Play preview",
                                    tint = Color.White,
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                            Text(
                                text = FormatUtils.formatDurationUs(project.durationUs),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xAA000000))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = project.name,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showRename = true }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Outlined.DriveFileRenameOutline, contentDescription = "Rename project", tint = ObsidianColors.IconPrimary)
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Outlined.CalendarToday, contentDescription = null, tint = ObsidianColors.IconMuted, modifier = Modifier.size(14.dp))
                            Text(FormatUtils.formatDateMs(project.updatedAtMs), style = MaterialTheme.typography.bodySmall)
                        }
                        Text("|", color = ObsidianColors.TextMuted)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Outlined.Folder, contentDescription = null, tint = ObsidianColors.IconMuted, modifier = Modifier.size(14.dp))
                            Text(
                                "${project.folderName ?: "Unfiled"} • ${FormatUtils.formatFileSize(project.estimatedSizeBytes)} • ${project.status}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    notice?.let { msg ->
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = ObsidianColors.OrangeBright)
                    }
                }

                if (project.status == ProjectStatus.INTERRUPTED.name) {
                    item {
                        ObsidianCard(modifier = Modifier.fillMaxWidth(), accentGlow = true) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "Previous Export Interrupted",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = ObsidianColors.StatusWarning
                                )
                                Text(
                                    text = "The prior export was safely reconciled after interruption. Your project data is intact.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ObsidianColors.TextSecondary
                                )
                                ObsidianSecondaryButton(
                                    text = "Open Export to Retry",
                                    onClick = { onOpenExport(project.id) },
                                    modifier = Modifier.fillMaxWidth(),
                                    leadingContent = { Icon(Icons.Outlined.Refresh, contentDescription = null, tint = ObsidianColors.IconPrimary, modifier = Modifier.size(16.dp)) }
                                )
                            }
                        }
                    }
                }

                item {
                    DetailsActionRowCard(
                        icon = Icons.Outlined.ContentCut,
                        title = "Open in Pro Studio",
                        accentGlow = true,
                        onClick = { onOpenInProStudio(project.id) }
                    )
                }
                item {
                    DetailsActionRowCard(
                        icon = Icons.Outlined.AutoAwesome,
                        title = "Re-Edit with GHOST",
                        subtitle = if (ghostAvailability is GhostAvailabilityState.Available) "Available" else "GHOST runtime not installed",
                        onClick = {
                            if (ghostAvailability is GhostAvailabilityState.Available) {
                                onOpenInProStudio(project.id)
                            } else {
                                onOpenGhostManagement()
                            }
                        }
                    )
                }
                item {
                    val exp = loadedDoc?.exportSettings
                    val outputSub = if (exp != null) "${exp.resolution.label} ${exp.frameRate}fps • ${exp.codec.label}" else project.aspectRatio
                    DetailsActionRowCard(
                        icon = Icons.Outlined.Settings,
                        title = "Change Output & Export",
                        subtitle = outputSub,
                        onClick = { onOpenExport(project.id) }
                    )
                }
                item {
                    DetailsActionRowCard(
                        icon = Icons.Outlined.DriveFileRenameOutline,
                        title = "Rename",
                        onClick = { showRename = true }
                    )
                }
                item {
                    DetailsActionRowCard(
                        icon = Icons.Outlined.CreateNewFolder,
                        title = "Move to Folder",
                        subtitle = project.folderName ?: "None",
                        onClick = { showFolder = true }
                    )
                }
                item {
                    DetailsActionRowCard(
                        icon = Icons.Outlined.DeleteOutline,
                        title = "Delete",
                        destructive = true,
                        onClick = { showDelete = true }
                    )
                }

                if (exportHistory.isNotEmpty()) {
                    item {
                        Text("Exported Revisions", style = MaterialTheme.typography.titleMedium)
                    }
                    items(exportHistory.take(5), key = { it.exportId }) { record ->
                        ObsidianCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Rev ${record.pinnedRevision} • ${record.width}×${record.height} • ${record.fps}fps",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ObsidianColors.TextPrimary
                                    )
                                    Text(
                                        text = "${FormatUtils.formatDateMs(record.createdAtMs)} • ${FormatUtils.formatFileSize(record.fileSizeBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ObsidianColors.TextSecondary
                                    )
                                }
                                ObsidianSecondaryButton(
                                    text = "Share",
                                    onClick = {
                                        val res = FormatUtils.shareExportedVideo(context, record.outputPath, "${project.name}_rev${record.pinnedRevision}")
                                        if (res.isFailure) {
                                            notice = res.exceptionOrNull()?.message
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (showRename) {
            RenameProjectDialog(
                currentName = project.name,
                onDismiss = { showRename = false },
                onConfirm = { name ->
                    showRename = false
                    scope.launch { container.projectRepository.renameProject(project.id, name) }
                }
            )
        }
        if (showFolder) {
            MoveToFolderDialog(
                currentFolder = project.folderName,
                existingFolders = folders.map { it.name },
                onDismiss = { showFolder = false },
                onConfirm = { folder ->
                    showFolder = false
                    scope.launch { container.projectRepository.moveProjectToFolder(project.id, folder) }
                }
            )
        }
        if (showDelete) {
            ConfirmDeleteProjectDialog(
                projectName = project.name,
                onDismiss = { showDelete = false },
                onConfirm = {
                    showDelete = false
                    scope.launch {
                        container.projectRepository.deleteProject(project.id)
                        onBack()
                    }
                }
            )
        }
    }
}

@Composable
private fun ProjectLibraryRowCard(
    project: ProjectEntity,
    onClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    ObsidianCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("project_row_${project.id}"),
        accentGlow = project.status == ProjectStatus.EXPORTED.name,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProjectThumbBox(thumbPath = project.thumbnailPath, durationUs = project.durationUs, widthDp = 88)
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = project.name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${FormatUtils.formatDurationUs(project.durationUs)} • ${FormatUtils.formatFileSize(project.estimatedSizeBytes)} • ${project.status}",
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        project.hasMissingAssets -> ObsidianColors.StatusWarning
                        project.status == ProjectStatus.INTERRUPTED.name -> ObsidianColors.StatusWarning
                        else -> ObsidianColors.TextSecondary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onMoreClick, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Outlined.MoreVert, contentDescription = "Project options", tint = ObsidianColors.IconMuted)
            }
        }
    }
}

@Composable
private fun ProjectThumbBox(thumbPath: String?, durationUs: Long, widthDp: Int) {
    // Async thumbnail decoding strictly off the UI thread (P5)
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = thumbPath) {
        value = withContext(Dispatchers.IO) {
            thumbPath?.takeIf { File(it).exists() }?.let { BitmapFactory.decodeFile(it) }
        }
    }
    Box(
        modifier = Modifier
            .width(widthDp.dp)
            .height((widthDp * 0.62f).dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1A1C22))
            .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp!!.asImageBitmap(),
                contentDescription = "Project thumbnail",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(Icons.Outlined.Movie, contentDescription = null, tint = ObsidianColors.IconMuted, modifier = Modifier.size(24.dp))
        }
        Text(
            text = FormatUtils.formatDurationUs(durationUs),
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontSize = 9.sp),
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xBB000000))
                .padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun DetailsActionRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    accentGlow: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    ObsidianCard(
        modifier = Modifier.fillMaxWidth(),
        accentGlow = accentGlow,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (destructive) ObsidianColors.StatusError else ObsidianColors.IconPrimary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (destructive) ObsidianColors.StatusError else ObsidianColors.TextPrimary
                )
                if (subtitle != null) {
                    Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = ObsidianColors.IconMuted
            )
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 50.dp)
            .obsidianPressable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (destructive) ObsidianColors.StatusError else ObsidianColors.IconPrimary,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = if (destructive) ObsidianColors.StatusError else ObsidianColors.TextPrimary
        )
    }
}

@Composable
private fun RenameProjectDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCardMid,
        title = { Text("Rename Project", color = ObsidianColors.TextPrimary) },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ObsidianColors.SurfaceInput)
                    .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(10.dp))
                    .padding(12.dp)
            ) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it.take(48) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = ObsidianColors.TextPrimary),
                    cursorBrush = SolidColor(ObsidianColors.OrangeCore),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (name.isNotBlank()) onConfirm(name) }) {
                Text("Save", color = ObsidianColors.OrangeCore)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = ObsidianColors.TextSecondary) }
        }
    )
}

@Composable
private fun MoveToFolderDialog(
    currentFolder: String?,
    existingFolders: List<String>,
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit
) {
    var folderInput by remember { mutableStateOf(currentFolder ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCardMid,
        title = { Text("Organize into Folder", color = ObsidianColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianColors.SurfaceInput)
                        .border(1.dp, ObsidianColors.BevelMid, RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    if (folderInput.isEmpty()) {
                        Text("New or existing folder name (blank to unfile)", style = MaterialTheme.typography.bodySmall, color = ObsidianColors.TextMuted)
                    }
                    BasicTextField(
                        value = folderInput,
                        onValueChange = { folderInput = it.take(32) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = ObsidianColors.TextPrimary),
                        cursorBrush = SolidColor(ObsidianColors.OrangeCore),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (existingFolders.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        existingFolders.take(3).forEach { f ->
                            ObsidianFilterPill(text = f, selected = folderInput == f, onClick = { folderInput = f })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(folderInput.trim().takeIf { it.isNotEmpty() }) }) {
                Text("Move", color = ObsidianColors.OrangeCore)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = ObsidianColors.TextSecondary) }
        }
    )
}

@Composable
private fun ConfirmDeleteProjectDialog(
    projectName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ObsidianColors.SurfaceCardMid,
        title = { Text("Delete '$projectName'?", color = ObsidianColors.TextPrimary) },
        text = {
            Text(
                text = "This removes the project timeline and its app-private draft snapshots. Your original recordings in Gallery/Files and all other projects will NOT be deleted.",
                style = MaterialTheme.typography.bodyMedium,
                color = ObsidianColors.TextSecondary
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete Project", color = ObsidianColors.StatusError)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = ObsidianColors.TextSecondary) }
        }
    )
}
