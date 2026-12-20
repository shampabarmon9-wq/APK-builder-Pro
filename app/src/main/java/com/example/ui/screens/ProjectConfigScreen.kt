package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.BuildEngineMode
import com.example.data.ProjectConfig
import com.example.data.StudioSettings
import com.example.ui.components.GradientPrimaryButton
import com.example.ui.components.ProjectLogoAvatar
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioCard
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectConfigScreen(
    uiState: BuilderUiState,
    settings: StudioSettings,
    onNavigateBack: () -> Unit,
    onUpdateConfig: ((ProjectConfig) -> ProjectConfig) -> Unit,
    onSaveConfig: () -> Boolean,
    onSelectEngineMode: (BuildEngineMode) -> Unit,
    onBuildAndroidApp: () -> Unit,
    onOpenStudioSettings: () -> Unit
) {
    val project = uiState.inspectedProject
    val config = uiState.projectConfig

    // Zero-permission Android Photo Picker for custom app logo
    val logoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onUpdateConfig { it.copy(customLogoUri = uri) }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Project Settings", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = project?.sourceName ?: "Configure APK Metadata",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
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
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { onSaveConfig() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(0.44f)
                            .heightIn(min = 52.dp)
                            .testTag("save_settings_button")
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (config.isSaved) "Saved" else "Save", maxLines = 1)
                    }
                    GradientPrimaryButton(
                        text = "Build Android App",
                        icon = Icons.Filled.Build,
                        onClick = {
                            if (onSaveConfig()) {
                                onBuildAndroidApp()
                            }
                        },
                        enabled = project != null,
                        modifier = Modifier.weight(0.56f),
                        testTag = "build_android_app_button"
                    )
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (project == null) {
                StudioCard(
                    borderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary
                        )
                        Text(
                            text = "No ZIP, HTML, or GitHub repo selected yet. Go back to Studio to upload your project first so we can auto-detect its logo & package name.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            // App Logo Card (auto-extracted from ZIP/HTML or replaceable via Photo Picker)
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clickable {
                                logoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                            .testTag("pick_app_logo_box")
                    ) {
                        ProjectLogoAvatar(
                            model = config.activeLogoModel,
                            fallbackLetter = config.appName.ifBlank { "A" },
                            size = 82.dp
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Edit,
                                contentDescription = "Change Logo",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Application Logo",
                            style = MaterialTheme.typography.titleMedium
                        )
                        val logoStatus = when {
                            config.customLogoUri != null -> "Custom Logo Selected"
                            config.extractedLogoPath != null -> "Auto-detected from Project"
                            else -> "No Logo Found"
                        }
                        StatusPill(
                            text = logoStatus,
                            color = when {
                                config.customLogoUri != null || config.extractedLogoPath != null -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.tertiary
                            },
                            icon = if (config.activeLogoModel != null) Icons.Filled.CheckCircle else Icons.Outlined.AutoAwesome
                        )
                        TextButton(
                            onClick = {
                                logoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Tap to Change App Logo")
                        }
                    }
                }
            }

            // App Identity & Package Name
            StudioCard {
                Text(
                    text = "App Identity & Package",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = config.appName,
                    onValueChange = { v -> onUpdateConfig { it.copy(appName = v) } },
                    label = { Text("App Name") },
                    placeholder = { Text("My Awesome App") },
                    singleLine = true,
                    isError = !config.isAppNameValid && config.appName.isNotEmpty(),
                    supportingText = {
                        if (project?.detectedAppName != null) {
                            Text("Auto-detected: ${project.detectedAppName}")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("config_app_name_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                val pkgDetected = !project?.detectedPackageName.isNullOrBlank()
                OutlinedTextField(
                    value = config.packageName,
                    onValueChange = { v -> onUpdateConfig { it.copy(packageName = v.lowercase().replace(" ", "")) } },
                    label = { Text("Package Name (applicationId)") },
                    placeholder = { Text("com.yourname.myapp") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = JetBrainsMono),
                    isError = !config.isPackageNameValid,
                    trailingIcon = {
                        if (config.isPackageNameValid) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = "Valid", tint = MaterialTheme.colorScheme.primary)
                        } else {
                            Icon(Icons.Filled.Warning, contentDescription = "Required", tint = MaterialTheme.colorScheme.tertiary)
                        }
                    },
                    supportingText = {
                        when {
                            !config.isPackageNameValid -> Text(
                                "Required format: com.company.appname (lowercase letters, dots only)",
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            pkgDetected -> Text(
                                "Auto-detected from project manifest / Gradle",
                                color = MaterialTheme.colorScheme.primary
                            )
                            else -> Text("Valid Android package name")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("config_package_name_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = config.versionName,
                        onValueChange = { v -> onUpdateConfig { it.copy(versionName = v) } },
                        label = { Text("Version Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = config.versionCode,
                        onValueChange = { v -> onUpdateConfig { it.copy(versionCode = v.filter { ch -> ch.isDigit() }) } },
                        label = { Text("Version Code") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Build Engine Selection
            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Build Engine",
                        style = MaterialTheme.typography.titleMedium
                    )
                    TextButton(
                        onClick = onOpenStudioSettings,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Server URL")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))

                BuildEngineMode.entries.forEach { mode ->
                    val selected = uiState.selectedEngineMode == mode
                    val icon = when (mode) {
                        BuildEngineMode.CUSTOM_SERVER -> Icons.Filled.CloudUpload
                        BuildEngineMode.GITHUB_ACTIONS -> Icons.Outlined.Code
                        BuildEngineMode.EXPORT_BUNDLE -> Icons.Outlined.FolderZip
                    }
                    Surface(
                        onClick = { onSelectEngineMode(mode) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .testTag("engine_mode_${mode.name.lowercase()}")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                icon,
                                contentDescription = null,
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(mode.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    mode.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            RadioButton(selected = selected, onClick = null)
                        }
                    }
                }

                if (uiState.selectedEngineMode == BuildEngineMode.CUSTOM_SERVER && settings.buildServerUrl.isBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Tip: Set your Gradle Cloud Build Server URL in Studio Settings for direct APK compilation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            // WebView Wrap Settings
            StudioCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Outlined.Language,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Text("WebView Container Options", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(modifier = Modifier.height(8.dp))

                ConfigToggleRow(
                    title = "Wrap HTML / Web App in WebView",
                    checked = config.isWebViewWrap,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(isWebViewWrap = v) } }
                )
                ConfigToggleRow(
                    title = "Enable JavaScript",
                    checked = config.enableJavaScript,
                    enabled = config.isWebViewWrap,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(enableJavaScript = v) } }
                )
                ConfigToggleRow(
                    title = "Enable DOM / Local Storage",
                    checked = config.enableDomStorage,
                    enabled = config.isWebViewWrap,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(enableDomStorage = v) } }
                )
                ConfigToggleRow(
                    title = "Fullscreen Immersive Mode",
                    checked = config.fullScreen,
                    enabled = config.isWebViewWrap,
                    onCheckedChange = { v -> onUpdateConfig { it.copy(fullScreen = v) } }
                )
            }

            // Real Inspection Warnings
            if (project != null && project.warnings.isNotEmpty()) {
                StudioCard(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.25f),
                    borderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)
                ) {
                    Text(
                        text = "Inspector Notes",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    project.warnings.forEach { w ->
                        Text(
                            text = "• $w",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ConfigToggleRow(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}
