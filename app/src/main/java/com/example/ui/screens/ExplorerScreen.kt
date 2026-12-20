package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.ApkShareHelper
import com.example.data.ExplorerPreview
import com.example.data.ProjectEntry
import com.example.data.ProjectInspector
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioBottomBar
import com.example.ui.components.StudioCard
import com.example.ui.components.StudioTab
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState
import java.io.File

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
    val context = LocalContext.current
    val project = uiState.inspectedProject
    var query by remember { mutableStateOf("") }

    val filtered = remember(project?.entries, query) {
        val list = project?.entries.orEmpty()
        val q = query.trim().lowercase()
        if (q.isEmpty()) list else list.filter { it.path.lowercase().contains(q) }
    }

    val preview = uiState.explorerPreview
    if (preview != null) {
        Dialog(
            onDismissRequest = onDismissPreview,
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth(0.94f)
                    .fillMaxHeight(0.84f),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = when (preview) {
                                is ExplorerPreview.Code -> Icons.Filled.Code
                                is ExplorerPreview.Image -> Icons.Filled.Image
                                is ExplorerPreview.Binary -> Icons.AutoMirrored.Filled.InsertDriveFile
                            },
                            contentDescription = null,
                            tint = when (preview) {
                                is ExplorerPreview.Code -> MaterialTheme.colorScheme.primary
                                is ExplorerPreview.Image -> MaterialTheme.colorScheme.secondary
                                is ExplorerPreview.Binary -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = preview.name,
                                style = MaterialTheme.typography.titleMedium.copy(fontFamily = JetBrainsMono),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = preview.path,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (preview is ExplorerPreview.Code) {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText(preview.name, preview.content))
                                    Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.testTag("copy_code_button")
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy code")
                            }
                        }
                        IconButton(
                            onClick = onDismissPreview,
                            modifier = Modifier.testTag("close_preview_button")
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "Close preview")
                        }
                    }

                    // Metadata Pills
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            text = ApkShareHelper.formatFileSize(preview.sizeBytes),
                            color = MaterialTheme.colorScheme.primary
                        )
                        when (preview) {
                            is ExplorerPreview.Code -> {
                                StatusPill(
                                    text = "${preview.lineCount} lines",
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                if (preview.truncated) {
                                    StatusPill(
                                        text = "First 256 KB",
                                        color = MaterialTheme.colorScheme.tertiary
                                    )
                                }
                            }
                            is ExplorerPreview.Image -> {
                                if (preview.widthPx > 0 && preview.heightPx > 0) {
                                    StatusPill(
                                        text = "${preview.widthPx} × ${preview.heightPx} px",
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            is ExplorerPreview.Binary -> Unit
                        }
                    }

                    // Preview Body
                    when (preview) {
                        is ExplorerPreview.Code -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 14.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF06090F))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(14.dp)
                            ) {
                                Text(
                                    text = preview.content.ifEmpty { "(Empty file)" },
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                                    color = Color(0xFFE2E8F0)
                                )
                            }
                        }

                        is ExplorerPreview.Image -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 14.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF0B101A))
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                AsyncImage(
                                    model = File(preview.filePath),
                                    contentDescription = preview.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(10.dp))
                                )
                            }
                        }

                        is ExplorerPreview.Binary -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(48.dp)
                                    )
                                    Text(
                                        text = preview.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    // Footer Close Button
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            onClick = onDismissPreview,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        }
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
                            "Upload a ZIP archive, HTML file, or select a GitHub repository to inspect its real code and images here.",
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
            val canOpenFiles = project.extractedDirPath != null || project.sourceUri != null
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
                        placeholder = { Text("Search code, HTML, images...") },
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
                        val lowerName = file.name.lowercase()
                        val isImage = !file.isDirectory && ProjectInspector.isImageFile(lowerName)
                        val isCode = !file.isDirectory && ProjectInspector.isTextOrCodeFile(lowerName)
                        val icon = when {
                            file.isDirectory -> Icons.Filled.Folder
                            isImage -> Icons.Filled.Image
                            isCode -> Icons.Filled.Code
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
                                .clickable(enabled = !file.isDirectory && canOpenFiles) {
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
                                        isImage -> MaterialTheme.colorScheme.secondary
                                        file.isHighlight -> MaterialTheme.colorScheme.primary
                                        isCode -> MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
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
