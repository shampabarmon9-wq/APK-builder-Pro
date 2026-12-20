package com.example.data

import android.net.Uri
import kotlinx.serialization.Serializable

enum class ProjectSourceType(val label: String) {
    ZIP_ANDROID("Android Project (ZIP)"),
    ZIP_WEB("Web App Archive (ZIP)"),
    HTML_FILE("HTML Web App"),
    GITHUB_REPO("GitHub Repository"),
    UNKNOWN("Archive")
}

enum class BuildEngineMode(val label: String, val subtitle: String) {
    ON_DEVICE("On-Device APK Engine", "Extracts & builds real signed APK directly on your phone"),
    EXPORT_BUNDLE("Export Source ZIP", "Save clean Android project ZIP manually")
}

enum class BuildStatus {
    IDLE,
    RUNNING,
    SUCCESS,
    FAILED,
    BUNDLE_READY
}

data class ProjectEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val isHighlight: Boolean = false
)

sealed class ExplorerPreview {
    abstract val name: String
    abstract val path: String
    abstract val sizeBytes: Long

    data class Code(
        override val name: String,
        override val path: String,
        override val sizeBytes: Long,
        val content: String,
        val lineCount: Int,
        val truncated: Boolean
    ) : ExplorerPreview()

    data class Image(
        override val name: String,
        override val path: String,
        override val sizeBytes: Long,
        val filePath: String,
        val widthPx: Int,
        val heightPx: Int
    ) : ExplorerPreview()

    data class Binary(
        override val name: String,
        override val path: String,
        override val sizeBytes: Long,
        val message: String
    ) : ExplorerPreview()
}

data class InspectedProject(
    val sourceUri: Uri? = null,
    val sourceName: String = "",
    val sourceType: ProjectSourceType = ProjectSourceType.UNKNOWN,
    val totalFiles: Int = 0,
    val totalSizeBytes: Long = 0L,
    val entries: List<ProjectEntry> = emptyList(),
    val detectedAppName: String? = null,
    val detectedPackageName: String? = null,
    val detectedVersionName: String? = null,
    val detectedVersionCode: String? = null,
    val extractedLogoPath: String? = null,
    val extractedDirPath: String? = null,
    val previewEntryPath: String? = null,
    val previewDirPath: String? = null,
    val hasAndroidManifest: Boolean = false,
    val hasGradleBuild: Boolean = false,
    val hasIndexHtml: Boolean = false,
    val hasGitHubWorkflow: Boolean = false,
    val linkedRepo: GitHubRepo? = null,
    val warnings: List<String> = emptyList()
)

data class ProjectConfig(
    val appName: String = "",
    val packageName: String = "",
    val versionName: String = "1.0.0",
    val versionCode: String = "1",
    val customLogoUri: Uri? = null,
    val extractedLogoPath: String? = null,
    val isWebViewWrap: Boolean = false,
    val enableJavaScript: Boolean = true,
    val enableDomStorage: Boolean = true,
    val enableZoom: Boolean = false,
    val fullScreen: Boolean = false,
    val isSaved: Boolean = false
) {
    val activeLogoModel: Any?
        get() = customLogoUri ?: extractedLogoPath?.let { java.io.File(it) }

    val isPackageNameValid: Boolean
        get() = PACKAGE_REGEX.matches(packageName.trim())

    val isAppNameValid: Boolean
        get() = appName.trim().isNotEmpty()

    companion object {
        val PACKAGE_REGEX = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
    }
}

@Serializable
data class GitHubUser(
    val login: String = "",
    val name: String? = null,
    val avatarUrl: String? = null,
    val bio: String? = null,
    val publicRepos: Int = 0,
    val followers: Int = 0,
    val htmlUrl: String = "",
    val accountType: String = "User"
)

@Serializable
data class GitHubRepo(
    val id: Long = 0L,
    val name: String = "",
    val fullName: String = "",
    val description: String? = null,
    val language: String? = null,
    val defaultBranch: String = "main",
    val isPrivate: Boolean = false,
    val stargazersCount: Int = 0,
    val updatedAt: String = "",
    val htmlUrl: String = "",
    val zipballUrl: String = ""
)

data class ApkVerificationResult(
    val isValidApk: Boolean,
    val fileSizeBytes: Long,
    val sha256Short: String,
    val parsedPackageName: String?,
    val parsedVersionName: String?,
    val hasManifest: Boolean,
    val hasDex: Boolean,
    val hasResources: Boolean,
    val errorMessage: String? = null
)

data class BuildArtifact(
    val filePath: String,
    val fileName: String,
    val isApk: Boolean,
    val appName: String,
    val packageName: String,
    val versionName: String,
    val engineMode: BuildEngineMode,
    val timestampMillis: Long = System.currentTimeMillis(),
    val verification: ApkVerificationResult? = null
)

data class BuildLogRecord(
    val id: String,
    val projectName: String,
    val packageName: String,
    val engineMode: BuildEngineMode,
    val status: BuildStatus,
    val timestampMillis: Long,
    val summary: String,
    val logs: List<String>
)
