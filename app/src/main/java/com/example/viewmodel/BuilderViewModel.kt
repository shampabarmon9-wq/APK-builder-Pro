package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.builder.OnDeviceApkBuilder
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
    val gitHubSearchResults: List<GitHubUser> = emptyList(),
    val selectedSearchAccount: GitHubUser? = null,
    val isSearchingGitHub: Boolean = false,
    val isLoadingGitHub: Boolean = false,
    val gitHubError: String? = null,
    val gitHubRepoQuery: String = "",
    val selectedEngineMode: BuildEngineMode = BuildEngineMode.ON_DEVICE,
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
        // Auto-reconnect saved GitHub username on launch (no token required)
        viewModelScope.launch {
            val saved = prefs.settingsFlow.first()
            if (saved.githubUsername.isNotBlank()) {
                connectGitHubAccount(saved.githubUsername, silent = true)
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
                val baseAppName = inspected.detectedAppName
                    ?: inspected.sourceName.substringBeforeLast('.').replace('_', ' ').replace('-', ' ')
                val autoPkg = inspected.detectedPackageName?.takeIf { ProjectConfig.PACKAGE_REGEX.matches(it) }
                    ?: makeDefaultPackage(baseAppName)
                val newConfig = ProjectConfig(
                    appName = baseAppName,
                    packageName = autoPkg,
                    versionName = inspected.detectedVersionName ?: "1.0.0",
                    versionCode = inspected.detectedVersionCode ?: "1",
                    customLogoUri = null,
                    extractedLogoPath = inspected.extractedLogoPath,
                    isWebViewWrap = autoWeb,
                    isSaved = false
                )
                val preferredEngine = when {
                    inspected.hasGradleBuild && !inspected.hasIndexHtml && settings.value.buildServerUrl.isNotBlank() ->
                        BuildEngineMode.CUSTOM_SERVER
                    else -> BuildEngineMode.ON_DEVICE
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
            val inspected = GitHubService.inspectRepo(repo)
            val baseName = inspected.detectedAppName ?: repo.name
            val autoPkg = inspected.detectedPackageName?.takeIf { ProjectConfig.PACKAGE_REGEX.matches(it) }
                ?: makeDefaultPackage(baseName)
            val newConfig = ProjectConfig(
                appName = baseName,
                packageName = autoPkg,
                versionName = inspected.detectedVersionName ?: "1.0.0",
                versionCode = inspected.detectedVersionCode ?: "1",
                isWebViewWrap = inspected.hasIndexHtml && !inspected.hasAndroidManifest,
                isSaved = false
            )
            _uiState.update {
                it.copy(
                    isInspecting = false,
                    inspectedProject = inspected,
                    projectConfig = newConfig,
                    selectedEngineMode = BuildEngineMode.ON_DEVICE,
                    snackbarMessage = "Selected ${repo.fullName}"
                )
            }
            onReady()
        }
    }

    private fun makeDefaultPackage(appName: String): String {
        val prefix = settings.value.defaultPackagePrefix.trim().trim('.').lowercase()
            .takeIf { ProjectConfig.PACKAGE_REGEX.matches("$it.app") }
            ?: "com.appstudio"
        val slug = appName.lowercase()
            .replace(Regex("[^a-z0-9]+"), "")
            .take(18)
            .ifBlank { "webapp" }
        val safeTail = if (slug.first().isDigit()) "a$slug" else slug
        return "$prefix.$safeTail"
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

    fun searchGitHubAccounts(query: String) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isSearchingGitHub = true,
                    gitHubError = null,
                    selectedSearchAccount = null,
                    gitHubSearchResults = emptyList()
                )
            }
            val result = GitHubService.searchAccounts(query)
            result.onSuccess { accounts ->
                _uiState.update {
                    it.copy(
                        isSearchingGitHub = false,
                        gitHubSearchResults = accounts,
                        selectedSearchAccount = accounts.firstOrNull { acc ->
                            acc.login.equals(query.trim().removePrefix("@"), ignoreCase = true)
                        },
                        gitHubError = if (accounts.isEmpty()) "No GitHub accounts found for '$query'." else null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSearchingGitHub = false,
                        gitHubError = err.localizedMessage ?: "Account search failed"
                    )
                }
            }
        }
    }

    fun selectSearchAccount(account: GitHubUser) {
        _uiState.update { it.copy(selectedSearchAccount = account, gitHubError = null) }
    }

    fun addSelectedGitHubAccount() {
        val chosen = _uiState.value.selectedSearchAccount ?: return
        connectGitHubAccount(chosen.login, silent = false)
    }

    fun connectGitHubAccount(username: String, silent: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingGitHub = true, gitHubError = null) }
            val result = GitHubService.fetchProfileAndRepos(username)
            result.onSuccess { (user, repos) ->
                prefs.saveGitHubCredentials(user.login, "")
                _uiState.update {
                    it.copy(
                        isLoadingGitHub = false,
                        githubUser = user,
                        githubRepos = repos,
                        gitHubSearchResults = emptyList(),
                        selectedSearchAccount = null,
                        gitHubError = null,
                        snackbarMessage = if (silent) null else "Added @${user.login} (${repos.size} repos)"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingGitHub = false,
                        gitHubError = err.localizedMessage ?: "Failed to load GitHub account",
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
                    gitHubSearchResults = emptyList(),
                    selectedSearchAccount = null,
                    gitHubError = null,
                    gitHubRepoQuery = "",
                    snackbarMessage = "GitHub account removed"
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
                    buildProgress = 0.05f,
                    buildStatusText = "Starting ${mode.label}...",
                    buildLogs = emptyList(),
                    latestArtifact = null
                )
            }

            pushLog("> APK Builder Pro — Engine: ${mode.label}")
            pushLog("> Source: ${project.sourceName}")
            pushLog("> App: ${config.appName.ifBlank { "(auto)" }} | Pkg: ${config.packageName.ifBlank { "(auto)" }}")

            val app = getApplication<Application>()
            val currentSettings = settings.value

            when (mode) {
                BuildEngineMode.ON_DEVICE -> {
                    val repo = project.linkedRepo
                    val extraWebFiles = if (repo != null) {
                        pushLog("> Downloading web files from public repo ${repo.fullName}...")
                        updateProg(0.08f, "Fetching files from ${repo.name}...")
                        val fetched = GitHubService.fetchRepoWebFiles(repo)
                        if (fetched.isEmpty()) {
                            pushLog("> ERROR: No HTML/CSS/JS files found in ${repo.fullName}.")
                            updateProg(1f, "Build stopped")
                            finishBuild(project, config, mode, BuildStatus.FAILED, "No web files in repo", logs)
                            return@launch
                        }
                        fetched
                    } else {
                        emptyMap()
                    }

                    val res = OnDeviceApkBuilder.buildApk(
                        context = app,
                        project = project,
                        config = config,
                        extraWebFiles = extraWebFiles,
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
                        finishBuild(project, config, mode, BuildStatus.SUCCESS, "Real signed APK ready", logs)
                        onCompleteNavigateSuccess()
                    }.onFailure { err ->
                        pushLog("> ERROR: ${err.localizedMessage}")
                        updateProg(1f, "Build failed")
                        finishBuild(project, config, mode, BuildStatus.FAILED, err.localizedMessage ?: "Build failed", logs)
                    }
                }

                BuildEngineMode.CUSTOM_SERVER -> {
                    if (currentSettings.buildServerUrl.isBlank()) {
                        pushLog("> ERROR: No Custom Build Server URL configured.")
                        pushLog("> Add your server URL in Settings, or use the On-Device APK Engine for HTML/Web ZIP apps.")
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

                BuildEngineMode.EXPORT_BUNDLE -> {
                    val res = ProjectBundleExporter.exportAndroidStudioBundle(
                        context = app,
                        project = project,
                        config = config,
                        onLog = ::pushLog,
                        onProgress = ::updateProg
                    )
                    res.onSuccess { zipFile ->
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
                        finishBuild(project, config, mode, BuildStatus.BUNDLE_READY, "Source ZIP exported", logs)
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
