package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.ApkShareHelper
import com.example.data.ProjectEntry
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioBottomBar
import com.example.ui.components.StudioCard
import com.example.ui.components.StudioTab
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplorerScreen(
    uiState: BuilderUiState,
    onInspectEntry: (ProjectEntry) -> Unit,
    onDismissPreview: () -> Unit,
    onOpenConfig: () -> Unit,
    onOpenHome: () -> Unit,
    onOpenGitHub: () -> Unit,
    onOpenLogs: () -> Unit
) {
    val project = uiState.inspectedProject
    var query by remember { mutableStateOf("") }

    val filtered = remember(project?.entries, query) {
        val list = project?.entries.orEmpty()
        val q = query.trim().lowercase()
        if (q.isEmpty()) list else list.filter { it.path.lowercase().contains(q) }
    }

    if (uiState.previewEntryTitle != null && uiState.previewEntryContent != null) {
        AlertDialog(
            onDismissRequest = onDismissPreview,
            title = {
                Text(
                    uiState.previewEntryTitle,
                    style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMono),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.background)
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = uiState.previewEntryContent,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissPreview) {
                    Text("Close")
                }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Project Explorer", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = project?.sourceName ?: "No file loaded",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        floatingActionButton = {
            if (project != null) {
                ExtendedFloatingActionButton(
                    onClick = onOpenConfig,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    icon = { Icon(Icons.Filled.Build, contentDescription = null) },
                    text = { Text("Configure APK") },
                    modifier = Modifier.testTag("explorer_configure_fab")
                )
            }
        },
        bottomBar = {
            StudioBottomBar(
                currentTab = StudioTab.EXPLORER,
                hasProject = project != null,
                repoCount = uiState.githubRepos.size,
                onSelectTab = { tab ->
                    when (tab) {
                        StudioTab.HOME -> onOpenHome()
                        StudioTab.GITHUB -> onOpenGitHub()
                        StudioTab.EXPLORER -> Unit
                        StudioTab.LOGS -> onOpenLogs()
                    }
                }
            )
        }
    ) { paddingValues ->
        if (project == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                StudioCard {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("No Project Loaded", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Upload a ZIP archive, HTML file, or select a GitHub repository to inspect its real files here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Button(onClick = onOpenHome) {
                            Text("Go to Studio")
                        }
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusPill("${project.totalFiles} Files", MaterialTheme.colorScheme.primary)
                        if (project.hasAndroidManifest) StatusPill("Manifest", MaterialTheme.colorScheme.secondary)
                        if (project.hasGradleBuild) StatusPill("Gradle", MaterialTheme.colorScheme.secondary)
                        if (project.hasIndexHtml) StatusPill("HTML", MaterialTheme.colorScheme.tertiary)
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Filter project files...") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filtered, key = { it.path }) { file ->
                        val icon = when {
                            file.isDirectory -> Icons.Filled.Folder
                            file.name.endsWith(".kt") || file.name.endsWith(".java") ||
                                file.name.endsWith(".xml") || file.name.endsWith(".html") ||
                                file.name.endsWith(".js") || file.name.endsWith(".css") ||
                                file.name.endsWith(".kts") || file.name.endsWith(".gradle") -> Icons.Filled.Code
                            file.name.endsWith(".png") || file.name.endsWith(".jpg") || file.name.endsWith(".webp") -> Icons.Filled.Image
                            else -> Icons.AutoMirrored.Filled.InsertDriveFile
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (file.isHighlight) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !file.isDirectory && project.sourceUri != null) {
                                    onInspectEntry(file)
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = when {
                                        file.isHighlight -> MaterialTheme.colorScheme.primary
                                        file.isDirectory -> MaterialTheme.colorScheme.secondary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = file.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = file.path,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!file.isDirectory && file.sizeBytes > 0L) {
                                    Text(
                                        text = ApkShareHelper.formatFileSize(file.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    item { Spacer(modifier = Modifier.height(80.dp)) }
                }
            }
        }
    }
}
