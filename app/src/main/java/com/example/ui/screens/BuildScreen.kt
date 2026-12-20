package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.BuildEngineMode
import com.example.data.BuildStatus
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioCard
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BuildScreen(
    uiState: BuilderUiState,
    onNavigateBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenGitHub: () -> Unit,
    onSwitchToExportBundle: () -> Unit,
    onRetryBuild: () -> Unit
) {
    val logScrollState = rememberScrollState()
    LaunchedEffect(uiState.buildLogs.size) {
        logScrollState.animateScrollTo(logScrollState.maxValue)
    }

    val statusColor = when (uiState.buildStatus) {
        BuildStatus.SUCCESS, BuildStatus.BUNDLE_READY -> MaterialTheme.colorScheme.primary
        BuildStatus.FAILED -> MaterialTheme.colorScheme.error
        BuildStatus.RUNNING -> MaterialTheme.colorScheme.secondary
        BuildStatus.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Build Console", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = uiState.selectedEngineMode.label,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Progress Card
            StudioCard(borderColor = statusColor.copy(alpha = 0.45f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        when (uiState.buildStatus) {
                            BuildStatus.RUNNING -> CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = statusColor
                            )
                            BuildStatus.FAILED -> Icon(Icons.Filled.Error, contentDescription = null, tint = statusColor)
                            BuildStatus.SUCCESS, BuildStatus.BUNDLE_READY -> Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = statusColor
                            )
                            BuildStatus.IDLE -> Icon(Icons.Filled.Terminal, contentDescription = null, tint = statusColor)
                        }
                        Text(
                            text = uiState.buildStatusText,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    StatusPill(
                        text = "${(uiState.buildProgress * 100).toInt()}%",
                        color = statusColor
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                LinearProgressIndicator(
                    progress = { uiState.buildProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = statusColor,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }

            // Live Terminal Log Output
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF06090F))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF101622))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Filled.Terminal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "COMPILER OUTPUT",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                            color = Color(0xFF94A3B8)
                        )
                    }
                    Text(
                        text = "${uiState.buildLogs.size} lines",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                        color = Color(0xFF64748B)
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(logScrollState)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    uiState.buildLogs.forEach { line ->
                        val color = when {
                            line.contains("ERROR") || line.contains("failed", true) -> Color(0xFFF87171)
                            line.contains("WARN") || line.contains("NOTE:") -> Color(0xFFFBBF24)
                            line.contains("SUCCESS") || line.contains("Verified") || line.contains("Generated") -> Color(0xFF34D399)
                            else -> Color(0xFFCBD5E1)
                        }
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                            color = color
                        )
                    }
                }
            }

            // Helpful Recovery Actions when build stops or needs GitHub Token / server
            if (uiState.buildStatus == BuildStatus.FAILED) {
                StudioCard(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f),
                    borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                ) {
                    Text(
                        text = "Compile Real APK in 1–2 Minutes",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Connect your GitHub Personal Access Token ('repo' + 'workflow' scopes) so APK Builder Pro can compile your HTML, ZIP, or repo into a real signed .apk using free GitHub Cloud Runners.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onOpenGitHub,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("build_connect_github_button")
                    ) {
                        Text("Connect GitHub Token (Free APK Build)")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenSettings,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("build_open_settings_button")
                        ) {
                            Icon(Icons.Filled.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Server URL", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onSwitchToExportBundle,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("build_export_bundle_button")
                        ) {
                            Icon(Icons.Filled.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Source ZIP", maxLines = 1)
                        }
                    }
                    if (uiState.selectedEngineMode != BuildEngineMode.EXPORT_BUNDLE) {
                        Spacer(modifier = Modifier.height(4.dp))
                        TextButton(
                            onClick = onRetryBuild,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Retry Cloud APK Build")
                        }
                    }
                }
            }
        }
    }
}
