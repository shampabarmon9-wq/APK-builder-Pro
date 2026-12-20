package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class BuilderUiState(
    val isInspecting: Boolean = false,
    val inspectError: String? = null,
    val inspectedProject: InspectedProject? = null,
    val projectConfig: ProjectConfig = ProjectConfig(),
    val githubUser: GitHubUser? = null,
    val githubRepos: List<GitHubRepo> = emptyList(),
    val isLoadingGitHub: Boolean = false,
    val gitHubError: String? = null,
    val gitHubRepoQuery: String = "",
    val selectedEngineMode: BuildEngineMode = BuildEngineMode.GITHUB_ACTIONS,
    val buildStatus: BuildStatus = BuildStatus.IDLE,
    val buildProgress: Float = 0f,
    val buildStatusText: String = "Ready",
    val buildLogs: List<String> = emptyList(),
    val latestArtifact: BuildArtifact? = null,
    val buildHistory: List<BuildLogRecord> = emptyList(),
    val previewEntryTitle: String? = null,
    val previewEntryContent: String? = null,
    val snackbarMessage: String? = null
)

class BuilderViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = StudioPreferences(application.applicationContext)

    val settings: StateFlow<StudioSettings> = prefs.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = StudioSettings()
    )

    private val _uiState = MutableStateFlow(BuilderUiState())
    val uiState: StateFlow<BuilderUiState> = _uiState.asStateFlow()

    private var buildJob: Job? = null

    init {
        // Auto-reconnect saved GitHub profile on launch if username or token exists
        viewModelScope.launch {
            val saved = prefs.settingsFlow.first()
            if (saved.githubUsername.isNotBlank() || saved.githubToken.isNotBlank()) {
                connectGitHub(saved.githubUsername, saved.githubToken, silent = true)
            }
            if (saved.buildServerUrl.isNotBlank()) {
                _uiState.update { it.copy(selectedEngineMode = BuildEngineMode.CUSTOM_SERVER) }
            }
        }
    }

    fun inspectLocalFile(uri: Uri, forceHtml: Boolean = false) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isInspecting = true,
                    inspectError = null,
                    previewEntryTitle = null,
                    previewEntryContent = null
                )
            }
            try {
                val app = getApplication<Application>()
                val inspected = ProjectInspector.inspectUri(app, uri, forceHtml)
                val autoWeb = inspected.sourceType == ProjectSourceType.HTML_FILE ||
                    inspected.sourceType == ProjectSourceType.ZIP_WEB
                val newConfig = ProjectConfig(
                    appName = inspected.detectedAppName
                        ?: inspected.sourceName.substringBeforeLast('.').replace('_', ' ').replace('-', ' '),
                    packageName = inspected.detectedPackageName.orEmpty(),
                    versionName = inspected.detectedVersionName ?: "1.0.0",
                    versionCode = inspected.detectedVersionCode ?: "1",
                    customLogoUri = null,
                    extractedLogoPath = inspected.extractedLogoPath,
                    isWebViewWrap = autoWeb,
                    isSaved = false
                )
                val preferredEngine = when {
                    settings.value.buildServerUrl.isNotBlank() -> BuildEngineMode.CUSTOM_SERVER
                    else -> BuildEngineMode.GITHUB_ACTIONS
                }
                val summaryMsg = buildString {
                    append("Loaded ${inspected.sourceName}")
                    if (!inspected.detectedPackageName.isNullOrBlank()) {
                        append(" • Detected ${inspected.detectedPackageName}")
                    }
                    if (inspected.extractedLogoPath != null) {
                        append(" • Logo extracted")
                    }
                }
                _uiState.update {
                    it.copy(
                        isInspecting = false,
                        inspectedProject = inspected,
                        projectConfig = newConfig,
                        selectedEngineMode = preferredEngine,
                        snackbarMessage = summaryMsg
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isInspecting = false,
                        inspectError = e.localizedMessage ?: "Failed to inspect file",
                        snackbarMessage = "Could not read file: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun selectGitHubRepo(repo: GitHubRepo, onReady: () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isInspecting = true, inspectError = null) }
            val token = settings.value.githubToken
            val inspected = GitHubService.inspectRepo(repo, token)
            val newConfig = ProjectConfig(
                appName = inspected.detectedAppName ?: repo.name,
                packageName = inspected.detectedPackageName.orEmpty(),
                versionName = inspected.detectedVersionName ?: "1.0.0",
                versionCode = inspected.detectedVersionCode ?: "1",
                isWebViewWrap = inspected.hasIndexHtml && !inspected.hasAndroidManifest,
                isSaved = false
            )
            val preferredEngine = when {
                inspected.hasGitHubWorkflow && token.isNotBlank() -> BuildEngineMode.GITHUB_ACTIONS
                settings.value.buildServerUrl.isNotBlank() -> BuildEngineMode.CUSTOM_SERVER
                else -> BuildEngineMode.GITHUB_ACTIONS
            }
            _uiState.update {
                it.copy(
                    isInspecting = false,
                    inspectedProject = inspected,
                    projectConfig = newConfig,
                    selectedEngineMode = preferredEngine,
                    snackbarMessage = "Selected ${repo.fullName}"
                )
            }
            onReady()
        }
    }

    fun clearProject() {
        _uiState.update {
            it.copy(
                inspectedProject = null,
                projectConfig = ProjectConfig(),
                previewEntryTitle = null,
                previewEntryContent = null,
                buildStatus = BuildStatus.IDLE,
                buildProgress = 0f,
                buildLogs = emptyList()
            )
        }
    }

    fun updateProjectConfig(transform: (ProjectConfig) -> ProjectConfig) {
        _uiState.update { state ->
            state.copy(projectConfig = transform(state.projectConfig).copy(isSaved = false))
        }
    }

    fun saveProjectConfig(): Boolean {
        val cfg = _uiState.value.projectConfig
        if (!cfg.isAppNameValid) {
            _uiState.update { it.copy(snackbarMessage = "Enter a valid App Name first.") }
            return false
        }
        if (!cfg.isPackageNameValid) {
            _uiState.update {
                it.copy(snackbarMessage = "Enter a valid Package Name (e.g. com.yourname.app).")
            }
            return false
        }
        _uiState.update {
            it.copy(
                projectConfig = cfg.copy(
                    appName = cfg.appName.trim(),
                    packageName = cfg.packageName.trim().lowercase(),
                    versionName = cfg.versionName.trim().ifBlank { "1.0.0" },
                    versionCode = cfg.versionCode.trim().filter { ch -> ch.isDigit() }.ifBlank { "1" },
                    isSaved = true
                ),
                snackbarMessage = "Project settings saved!"
            )
        }
        return true
    }

    fun selectEngineMode(mode: BuildEngineMode) {
        _uiState.update { it.copy(selectedEngineMode = mode) }
    }

    fun updateGitHubQuery(query: String) {
        _uiState.update { it.copy(gitHubRepoQuery = query) }
    }

    fun connectGitHub(username: String, token: String, silent: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingGitHub = true, gitHubError = null) }
            val result = GitHubService.fetchProfileAndRepos(username, token)
            result.onSuccess { (user, repos) ->
                prefs.saveGitHubCredentials(user.login, token)
                _uiState.update {
                    it.copy(
                        isLoadingGitHub = false,
                        githubUser = user,
                        githubRepos = repos,
                        gitHubError = null,
                        snackbarMessage = if (silent) null else "Connected @${user.login} (${repos.size} repos)"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingGitHub = false,
                        gitHubError = err.localizedMessage ?: "Failed to connect GitHub",
                        snackbarMessage = if (silent) null else err.localizedMessage
                    )
                }
            }
        }
    }

    fun disconnectGitHub() {
        viewModelScope.launch {
            prefs.clearGitHubCredentials()
            _uiState.update {
                it.copy(
                    githubUser = null,
                    githubRepos = emptyList(),
                    gitHubError = null,
                    gitHubRepoQuery = "",
                    snackbarMessage = "GitHub profile disconnected"
                )
            }
        }
    }

    fun inspectExplorerEntry(entry: ProjectEntry) {
        val uri = _uiState.value.inspectedProject?.sourceUri ?: return
        if (entry.isDirectory) return
        viewModelScope.launch {
            val text = ProjectInspector.readEntryPreview(getApplication(), uri, entry.path)
            _uiState.update {
                it.copy(
                    previewEntryTitle = entry.name,
                    previewEntryContent = text
                )
            }
        }
    }

    fun dismissExplorerPreview() {
        _uiState.update { it.copy(previewEntryTitle = null, previewEntryContent = null) }
    }

    fun startBuild(onCompleteNavigateSuccess: () -> Unit) {
        val state = _uiState.value
        val project = state.inspectedProject ?: run {
            _uiState.update { it.copy(snackbarMessage = "Upload a ZIP, HTML, or GitHub repo first.") }
            return
        }
        val config = state.projectConfig
        val mode = state.selectedEngineMode

        buildJob?.cancel()
        buildJob = viewModelScope.launch {
            val logs = mutableListOf<String>()
            fun pushLog(line: String) {
                logs.add(line)
                _uiState.update { it.copy(buildLogs = logs.toList()) }
            }

            fun updateProg(p: Float, status: String) {
                _uiState.update { it.copy(buildProgress = p, buildStatusText = status) }
            }

            _uiState.update {
                it.copy(
                    buildStatus = BuildStatus.RUNNING,
                    buildProgress = 0.04f,
                    buildStatusText = "Starting ${mode.label}...",
                    buildLogs = emptyList(),
                    latestArtifact = null
                )
            }

            pushLog("> APK Builder Pro Engine — Mode: ${mode.label}")
            pushLog("> Project: ${project.sourceName}")
            pushLog("> App Name: ${config.appName.ifBlank { "(unset)" }} | Package: ${config.packageName.ifBlank { "(unset)" }}")

            if (!config.isPackageNameValid) {
                pushLog("> WARN: Package name '${config.packageName}' is missing or invalid.")
                if (mode == BuildEngineMode.CUSTOM_SERVER) {
                    pushLog("> ERROR: A valid package name (e.g. com.yourname.app) is required before compiling an APK.")
                    finishBuild(
                        project,
                        config,
                        mode,
                        BuildStatus.FAILED,
                        "Invalid package name",
                        logs
                    )
                    return@launch
                }
            }

            val app = getApplication<Application>()
            val currentSettings = settings.value

            when (mode) {
                BuildEngineMode.CUSTOM_SERVER -> {
                    if (currentSettings.buildServerUrl.isBlank()) {
                        pushLog("> ERROR: No Cloud Build Server URL configured.")
                        pushLog("> Open Settings -> Cloud Build Server URL to connect your Gradle/aapt2 server.")
                        pushLog("> Tip: You can also use 'GitHub Actions Cloud' or 'Export Android Project' for free real APK builds.")
                        updateProg(1f, "Build Server URL required")
                        finishBuild(project, config, mode, BuildStatus.FAILED, "Build Server URL not set", logs)
                        return@launch
                    }

                    val res = ProjectBundleExporter.uploadToBuildServer(
                        context = app,
                        serverUrl = currentSettings.buildServerUrl,
                        project = project,
                        config = config,
                        onLog = ::pushLog,
                        onProgress = ::updateProg
                    )
                    res.onSuccess { apkFile ->
                        val verification = ApkShareHelper.verifyApkFile(app, apkFile)
                        val artifact = BuildArtifact(
                            filePath = apkFile.absolutePath,
                            fileName = apkFile.name,
                            isApk = true,
                            appName = config.appName.ifBlank { apkFile.nameWithoutExtension },
                            packageName = verification.parsedPackageName ?: config.packageName,
                            versionName = verification.parsedVersionName ?: config.versionName,
                            engineMode = mode,
                            verification = verification
                        )
                        _uiState.update { it.copy(latestArtifact = artifact) }
                        finishBuild(project, config, mode, BuildStatus.SUCCESS, "Verified APK ready", logs)
                        onCompleteNavigateSuccess()
                    }.onFailure { err ->
                        pushLog("> ERROR: ${err.localizedMessage}")
                        updateProg(1f, "Build failed")
                        finishBuild(project, config, mode, BuildStatus.FAILED, err.localizedMessage ?: "Server build error", logs)
                    }
                }

                BuildEngineMode.GITHUB_ACTIONS -> {
                    val token = currentSettings.githubToken
                    if (token.isBlank()) {
                        pushLog("> ERROR: GitHub Personal Access Token required to compile real APKs in the cloud.")
                        pushLog("> 1. Open GitHub tab and paste a GitHub Classic Token with 'repo' + 'workflow' scopes.")
                        pushLog("> 2. Tap Convert to APK again — your HTML, ZIP, or repo will compile into a real signed .apk (1–2 min).")
                        updateProg(1f, "GitHub Token required to build APK")
                        finishBuild(project, config, mode, BuildStatus.FAILED, "GitHub Token needed", logs)
                        return@launch
                    }

                    val repo = project.linkedRepo
                    val res = if (repo != null) {
                        val isWebRepo = project.hasIndexHtml && !project.hasAndroidManifest && !project.hasGradleBuild
                        if (isWebRepo) {
                            pushLog("> Detected HTML/Web GitHub repo — fetching web assets & wrapping into Android APK...")
                            updateProg(0.08f, "Fetching web files from ${repo.name}...")
                            val webFiles = GitHubService.fetchRepoWebFiles(repo, token)
                            if (webFiles.isEmpty()) {
                                Result.failure(Exception("Could not read HTML/web files from ${repo.fullName}."))
                            } else {
                                val filesMap = ProjectBundleExporter.buildProjectFilesMap(
                                    context = app,
                                    project = project,
                                    config = config,
                                    extraWebFiles = webFiles,
                                    onLog = ::pushLog
                                )
                                GitHubService.buildLocalProjectViaGitHubActions(
                                    context = app,
                                    files = filesMap,
                                    appName = config.appName.ifBlank { repo.name },
                                    token = token,
                                    onLog = ::pushLog,
                                    onProgress = ::updateProg
                                )
                            }
                        } else {
                            GitHubService.triggerGitHubActionsBuild(
                                context = app,
                                repo = repo,
                                token = token,
                                workflowYamlToInject = ProjectBundleExporter.ANDROID_PROJECT_GITHUB_WORKFLOW,
                                onLog = ::pushLog,
                                onProgress = ::updateProg
                            )
                        }
                    } else {
                        // Local HTML file, Web ZIP, or Android ZIP -> compile via real GitHub Actions Cloud!
                        pushLog("> Packaging ${project.sourceType.label} for real cloud APK compilation...")
                        updateProg(0.06f, "Preparing Android project files...")
                        val filesMap = ProjectBundleExporter.buildProjectFilesMap(
                            context = app,
                            project = project,
                            config = config,
                            onLog = ::pushLog
                        )
                        GitHubService.buildLocalProjectViaGitHubActions(
                            context = app,
                            files = filesMap,
                            appName = config.appName.ifBlank { project.sourceName.substringBeforeLast('.') },
                            token = token,
                            onLog = ::pushLog,
                            onProgress = ::updateProg
                        )
                    }

                    res.onSuccess { apkFile ->
                        val verification = ApkShareHelper.verifyApkFile(app, apkFile)
                        val safeAppName = config.appName.ifBlank { apkFile.nameWithoutExtension }
                        val artifact = BuildArtifact(
                            filePath = apkFile.absolutePath,
                            fileName = apkFile.name,
                            isApk = true,
                            appName = safeAppName,
                            packageName = verification.parsedPackageName ?: config.packageName,
                            versionName = verification.parsedVersionName ?: config.versionName,
                            engineMode = mode,
                            verification = verification
                        )
                        _uiState.update { it.copy(latestArtifact = artifact) }
                        finishBuild(project, config, mode, BuildStatus.SUCCESS, "Real signed APK ready", logs)
                        onCompleteNavigateSuccess()
                    }.onFailure { err ->
                        pushLog("> ERROR: ${err.localizedMessage}")
                        updateProg(1f, "Cloud APK build stopped")
                        finishBuild(project, config, mode, BuildStatus.FAILED, err.localizedMessage ?: "Cloud build error", logs)
                    }
                }

                BuildEngineMode.EXPORT_BUNDLE -> {
                    val res = ProjectBundleExporter.exportAndroidStudioBundle(
                        context = app,
                        project = project,
                        config = config,
                        onLog = ::pushLog,
                        onProgress = ::updateProg
                    )
                    res.onSuccess { zipFile ->
                        pushLog("> NOTE: Android SDK/Gradle compilers cannot run offline inside a mobile app.")
                        pushLog("> Push this ready-to-compile project ZIP to GitHub to auto-build a 100% real signed APK!")
                        val artifact = BuildArtifact(
                            filePath = zipFile.absolutePath,
                            fileName = zipFile.name,
                            isApk = false,
                            appName = config.appName.ifBlank { zipFile.nameWithoutExtension },
                            packageName = config.packageName.ifBlank { "com.appstudio.webapp" },
                            versionName = config.versionName,
                            engineMode = mode,
                            verification = null
                        )
                        _uiState.update { it.copy(latestArtifact = artifact) }
                        finishBuild(project, config, mode, BuildStatus.BUNDLE_READY, "Android project bundle ready", logs)
                        onCompleteNavigateSuccess()
                    }.onFailure { err ->
                        pushLog("> ERROR: ${err.localizedMessage}")
                        updateProg(1f, "Export failed")
                        finishBuild(project, config, mode, BuildStatus.FAILED, err.localizedMessage ?: "Export error", logs)
                    }
                }
            }
        }
    }

    private fun finishBuild(
        project: InspectedProject,
        config: ProjectConfig,
        mode: BuildEngineMode,
        status: BuildStatus,
        summary: String,
        logs: List<String>
    ) {
        val record = BuildLogRecord(
            id = UUID.randomUUID().toString(),
            projectName = config.appName.ifBlank { project.sourceName },
            packageName = config.packageName.ifBlank { "unset" },
            engineMode = mode,
            status = status,
            timestampMillis = System.currentTimeMillis(),
            summary = summary,
            logs = logs.toList()
        )
        _uiState.update {
            it.copy(
                buildStatus = status,
                buildHistory = listOf(record) + it.buildHistory
            )
        }
    }

    fun clearBuildHistory() {
        _uiState.update { it.copy(buildHistory = emptyList()) }
    }

    fun setDarkMode(enabled: Boolean) {
        viewModelScope.launch { prefs.setDarkMode(enabled) }
    }

    fun saveBuildServerUrl(url: String) {
        viewModelScope.launch {
            prefs.saveBuildServerUrl(url)
            _uiState.update {
                it.copy(
                    snackbarMessage = if (url.isBlank()) "Build server URL cleared" else "Build server saved!"
                )
            }
        }
    }

    fun savePackagePrefix(prefix: String) {
        viewModelScope.launch {
            prefs.saveDefaultPackagePrefix(prefix)
            _uiState.update { it.copy(snackbarMessage = "Default package prefix saved") }
        }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }
}
