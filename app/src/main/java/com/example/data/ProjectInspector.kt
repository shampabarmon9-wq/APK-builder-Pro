package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

object ProjectInspector {

    private const val MAX_PREVIEW_BYTES = 64 * 1024 // 64 KB text preview cap
    private const val MAX_EXTRACT_TOTAL_BYTES = 50L * 1024L * 1024L // 50 MB zip extraction cap
    private const val MAX_ENTRIES = 1200

    private val APP_ID_REGEX = Regex("""applicationId\s*[=:]?\s*["']([a-zA-Z0-9_.]+)["']""")
    private val NAMESPACE_REGEX = Regex("""namespace\s*[=:]?\s*["']([a-zA-Z0-9_.]+)["']""")
    private val MANIFEST_PKG_REGEX = Regex("""package\s*=\s*["']([a-zA-Z0-9_.]+)["']""")
    private val VERSION_NAME_REGEX = Regex("""versionName\s*[=:]?\s*["']([^"']+)["']""")
    private val VERSION_CODE_REGEX = Regex("""versionCode\s*[=:]?\s*(\d+)""")
    private val STRINGS_APP_NAME_REGEX = Regex("""<string\s+name\s*=\s*["']app_name["'][^>]*>([^<]+)</string>""")
    private val HTML_TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val HTML_META_APP_REGEX = Regex("""<meta\s+name\s*=\s*["'](?:application-name|apple-mobile-web-app-title)["']\s+content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val HTML_DATA_ICON_REGEX = Regex("""href\s*=\s*["'](data:image/(png|jpeg|jpg|webp);base64,([A-Za-z0-9+/=]+))["']""", RegexOption.IGNORE_CASE)
    private val PKG_JSON_NAME_REGEX = Regex(""""name"\s*:\s*"([^"]+)"""")
    private val PKG_JSON_VERSION_REGEX = Regex(""""version"\s*:\s*"([^"]+)"""")
    private val PUBSPEC_NAME_REGEX = Regex("""^name:\s*([a-zA-Z0-9_]+)""", RegexOption.MULTILINE)
    private val PUBSPEC_VERSION_REGEX = Regex("""^version:\s*([0-9.]+)(?:\+(\d+))?""", RegexOption.MULTILINE)

    fun getDisplayName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex >= 0) {
                    cursor.getString(nameIndex)
                } else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "project"
        } catch (_: Exception) {
            uri.lastPathSegment?.substringAfterLast('/') ?: "project"
        }
    }

    suspend fun inspectUri(context: Context, uri: Uri, forceHtml: Boolean = false): InspectedProject =
        withContext(Dispatchers.IO) {
            val fileName = getDisplayName(context, uri)
            val lower = fileName.lowercase()
            if (forceHtml || lower.endsWith(".html") || lower.endsWith(".htm")) {
                inspectHtmlUri(context, uri, fileName)
            } else {
                inspectZipUri(context, uri, fileName)
            }
        }

    private fun inspectHtmlUri(context: Context, uri: Uri, fileName: String): InspectedProject {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return InspectedProject(
                sourceUri = uri,
                sourceName = fileName,
                sourceType = ProjectSourceType.HTML_FILE,
                warnings = listOf("Unable to read selected HTML file.")
            )

        val html = rawBytes.toString(Charsets.UTF_8)
        val previewDir = File(context.cacheDir, "web_preview").apply {
            deleteRecursively()
            mkdirs()
        }
        val outHtml = File(previewDir, "index.html")
        outHtml.writeBytes(rawBytes)

        val title = HTML_META_APP_REGEX.find(html)?.groupValues?.get(1)?.trim()
            ?: HTML_TITLE_REGEX.find(html)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()
            ?: fileName.substringBeforeLast('.').replace('_', ' ').replace('-', ' ')

        val extractedLogo = extractDataUriIcon(context, html)
        val warnings = mutableListOf<String>()
        if (extractedLogo == null) {
            warnings.add("No embedded logo found in HTML. You can choose a custom App Logo in Settings.")
        }
        warnings.add("HTML files have no Android package name yet. Enter one (e.g. com.yourname.app) in Project Settings.")

        return InspectedProject(
            sourceUri = uri,
            sourceName = fileName,
            sourceType = ProjectSourceType.HTML_FILE,
            totalFiles = 1,
            totalSizeBytes = rawBytes.size.toLong(),
            entries = listOf(
                ProjectEntry(
                    path = fileName,
                    name = fileName,
                    isDirectory = false,
                    sizeBytes = rawBytes.size.toLong(),
                    isHighlight = true
                )
            ),
            detectedAppName = title.ifBlank { null },
            detectedPackageName = null,
            detectedVersionName = "1.0.0",
            detectedVersionCode = "1",
            extractedLogoPath = extractedLogo,
            previewEntryPath = outHtml.absolutePath,
            previewDirPath = previewDir.absolutePath,
            hasIndexHtml = true,
            warnings = warnings
        )
    }

    private fun inspectZipUri(context: Context, uri: Uri, fileName: String): InspectedProject {
        val entries = mutableListOf<ProjectEntry>()
        val fileBytesByPath = LinkedHashMap<String, ByteArray>()
        var totalSize = 0L
        var extractedSize = 0L
        var hasManifest = false
        var hasGradle = false
        var hasIndexHtml = false
        var hasWorkflow = false
        var detectedPackage: String? = null
        var detectedNamespace: String? = null
        var detectedAppName: String? = null
        var detectedVersionName: String? = null
        var detectedVersionCode: String? = null

        val previewDir = File(context.cacheDir, "web_preview").apply {
            deleteRecursively()
            mkdirs()
        }
        val logosDir = File(context.cacheDir, "logos").apply {
            deleteRecursively()
            mkdirs()
        }
        var bestLogoCandidate: Pair<Int, File>? = null
        val previewFiles = mutableListOf<File>()

        val stream = context.contentResolver.openInputStream(uri)
            ?: return InspectedProject(
                sourceUri = uri,
                sourceName = fileName,
                sourceType = ProjectSourceType.UNKNOWN,
                warnings = listOf("Unable to open selected ZIP archive.")
            )

        // Also cache a local copy of the uploaded zip for server uploads/bundle exports
        val cachedArchive = File(context.cacheDir, "current_project.zip")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(cachedArchive).use { output ->
                input.copyTo(output)
            }
        }

        val warnings = mutableListOf<String>()

        try {
            ZipInputStream(stream.buffered()).use { zis ->
                var entry = zis.nextEntry
                var count = 0
                while (entry != null && count < MAX_ENTRIES) {
                    val rawPath = entry.name.replace('\\', '/').trimStart('/')
                    if (rawPath.isNotEmpty() && !rawPath.contains("..")) {
                        val isDir = entry.isDirectory
                        val name = rawPath.trimEnd('/').substringAfterLast('/')
                        val lower = rawPath.lowercase()
                        val isHighlight = lower.endsWith("androidmanifest.xml") ||
                            lower.endsWith("build.gradle") ||
                            lower.endsWith("build.gradle.kts") ||
                            lower.endsWith("index.html") ||
                            lower.endsWith("package.json") ||
                            lower.endsWith("pubspec.yaml") ||
                            lower.endsWith("build-apk.yml")

                        var readBytes: ByteArray? = null
                        if (!isDir) {
                            val wantsReadText = lower.endsWith("androidmanifest.xml") ||
                                lower.endsWith("build.gradle") ||
                                lower.endsWith("build.gradle.kts") ||
                                lower.endsWith("strings.xml") ||
                                lower.endsWith("package.json") ||
                                lower.endsWith("pubspec.yaml") ||
                                lower.endsWith("index.html")

                            val logoScore = scoreLogoCandidate(lower)
                            val wantsExtractWeb = isWebAsset(lower)

                            if (wantsReadText || logoScore > 0 || wantsExtractWeb) {
                                val buffer = ByteArrayOutputStream()
                                val tmp = ByteArray(8192)
                                var n: Int
                                var entryBytes = 0L
                                while (zis.read(tmp).also { n = it } != -1) {
                                    entryBytes += n
                                    if (extractedSize + entryBytes <= MAX_EXTRACT_TOTAL_BYTES) {
                                        buffer.write(tmp, 0, n)
                                    } else {
                                        break
                                    }
                                }
                                extractedSize += entryBytes
                                readBytes = buffer.toByteArray()
                                totalSize += readBytes.size
                                entries.add(
                                    ProjectEntry(
                                        path = rawPath,
                                        name = name,
                                        isDirectory = false,
                                        sizeBytes = readBytes.size.toLong(),
                                        isHighlight = isHighlight
                                    )
                                )
                            } else {
                                val reportedSize = entry.size.coerceAtLeast(0L)
                                totalSize += reportedSize
                                entries.add(
                                    ProjectEntry(
                                        path = rawPath,
                                        name = name,
                                        isDirectory = false,
                                        sizeBytes = reportedSize,
                                        isHighlight = isHighlight
                                    )
                                )
                            }

                            if (lower.endsWith("androidmanifest.xml") && !lower.contains("build/")) {
                                hasManifest = true
                                readBytes?.toString(Charsets.UTF_8)?.let { text ->
                                    if (detectedPackage == null) {
                                        detectedPackage = MANIFEST_PKG_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                }
                            }
                            if ((lower.endsWith("build.gradle") || lower.endsWith("build.gradle.kts")) &&
                                !lower.contains("build/")
                            ) {
                                hasGradle = true
                                readBytes?.toString(Charsets.UTF_8)?.let { text ->
                                    if (detectedPackage == null) {
                                        detectedPackage = APP_ID_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                    if (detectedNamespace == null) {
                                        detectedNamespace = NAMESPACE_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                    if (detectedVersionName == null) {
                                        detectedVersionName = VERSION_NAME_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                    if (detectedVersionCode == null) {
                                        detectedVersionCode = VERSION_CODE_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                }
                            }
                            if (lower.endsWith("values/strings.xml") && detectedAppName == null) {
                                readBytes?.toString(Charsets.UTF_8)?.let { text ->
                                    detectedAppName = STRINGS_APP_NAME_REGEX.find(text)?.groupValues?.get(1)?.trim()
                                }
                            }
                            if (lower.endsWith("index.html")) {
                                hasIndexHtml = true
                                readBytes?.toString(Charsets.UTF_8)?.let { text ->
                                    if (detectedAppName == null) {
                                        detectedAppName = HTML_META_APP_REGEX.find(text)?.groupValues?.get(1)?.trim()
                                            ?: HTML_TITLE_REGEX.find(text)?.groupValues?.get(1)
                                                ?.replace(Regex("\\s+"), " ")?.trim()
                                    }
                                    if (bestLogoCandidate == null) {
                                        extractDataUriIcon(context, text)?.let { path ->
                                            bestLogoCandidate = 40 to File(path)
                                        }
                                    }
                                }
                            }
                            if (lower.endsWith("package.json")) {
                                readBytes?.toString(Charsets.UTF_8)?.let { text ->
                                    if (detectedAppName == null) {
                                        detectedAppName = PKG_JSON_NAME_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                    if (detectedVersionName == null) {
                                        detectedVersionName = PKG_JSON_VERSION_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                }
                            }
                            if (lower.endsWith("pubspec.yaml")) {
                                readBytes?.toString(Charsets.UTF_8)?.let { text ->
                                    if (detectedAppName == null) {
                                        detectedAppName = PUBSPEC_NAME_REGEX.find(text)?.groupValues?.get(1)
                                    }
                                    PUBSPEC_VERSION_REGEX.find(text)?.let { match ->
                                        if (detectedVersionName == null) detectedVersionName = match.groupValues[1]
                                        if (detectedVersionCode == null && match.groupValues.size > 2) {
                                            detectedVersionCode = match.groupValues[2].ifBlank { null }
                                        }
                                    }
                                }
                            }
                            if (lower.contains(".github/workflows/") && (lower.endsWith(".yml") || lower.endsWith(".yaml"))) {
                                hasWorkflow = true
                            }

                            if (logoScore > 0 && readBytes != null && readBytes.size > 128) {
                                val currentBest = bestLogoCandidate?.first ?: 0
                                if (logoScore > currentBest) {
                                    val ext = name.substringAfterLast('.', "png")
                                    val logoFile = File(logosDir, "extracted_logo.$ext")
                                    logoFile.writeBytes(readBytes)
                                    bestLogoCandidate = logoScore to logoFile
                                }
                            }

                            if (wantsExtractWeb && readBytes != null) {
                                val safeOut = File(previewDir, rawPath)
                                if (safeOut.canonicalPath.startsWith(previewDir.canonicalPath)) {
                                    safeOut.parentFile?.mkdirs()
                                    safeOut.writeBytes(readBytes)
                                    if (name.equals("index.html", ignoreCase = true)) {
                                        previewFiles.add(safeOut)
                                    }
                                }
                            }

                            if (wantsReadText && readBytes != null && readBytes.size <= MAX_PREVIEW_BYTES) {
                                fileBytesByPath[rawPath] = readBytes
                            }
                        } else {
                            entries.add(
                                ProjectEntry(
                                    path = rawPath,
                                    name = name,
                                    isDirectory = true,
                                    sizeBytes = 0L,
                                    isHighlight = false
                                )
                            )
                        }
                        count++
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: Exception) {
            warnings.add("Archive inspection note: ${e.localizedMessage}")
        }

        val finalPkg = detectedPackage ?: detectedNamespace
        val sourceType = when {
            hasManifest || hasGradle -> ProjectSourceType.ZIP_ANDROID
            hasIndexHtml -> ProjectSourceType.ZIP_WEB
            else -> ProjectSourceType.UNKNOWN
        }

        val bestPreviewHtml = previewFiles.minByOrNull { it.absolutePath.length }?.absolutePath
        if (sourceType == ProjectSourceType.UNKNOWN) {
            warnings.add("Could not detect AndroidManifest.xml, build.gradle, or index.html inside this ZIP.")
        }
        if (finalPkg == null) {
            warnings.add("No package name found inside project. Please set one in Project Settings.")
        }
        if (bestLogoCandidate == null) {
            warnings.add("No app icon found inside project. You can pick a custom logo in Project Settings.")
        }

        return InspectedProject(
            sourceUri = uri,
            sourceName = fileName,
            sourceType = sourceType,
            totalFiles = entries.count { !it.isDirectory },
            totalSizeBytes = totalSize,
            entries = entries.sortedWith(compareByDescending<ProjectEntry> { it.isHighlight }.thenBy { it.path }),
            detectedAppName = detectedAppName?.ifBlank { null },
            detectedPackageName = finalPkg,
            detectedVersionName = detectedVersionName,
            detectedVersionCode = detectedVersionCode,
            extractedLogoPath = bestLogoCandidate?.second?.absolutePath,
            previewEntryPath = bestPreviewHtml,
            previewDirPath = if (bestPreviewHtml != null) File(bestPreviewHtml).parent else previewDir.absolutePath,
            hasAndroidManifest = hasManifest,
            hasGradleBuild = hasGradle,
            hasIndexHtml = hasIndexHtml,
            hasGitHubWorkflow = hasWorkflow,
            warnings = warnings
        )
    }

    suspend fun readEntryPreview(context: Context, uri: Uri, entryPath: String): String =
        withContext(Dispatchers.IO) {
            try {
                if (entryPath.lowercase().endsWith(".html") || entryPath.lowercase().endsWith(".htm")) {
                    val fileName = getDisplayName(context, uri)
                    if (fileName == entryPath) {
                        return@withContext context.contentResolver.openInputStream(uri)?.use {
                            val bytes = it.readBytes()
                            bytes.take(MAX_PREVIEW_BYTES).toByteArray().toString(Charsets.UTF_8)
                        } ?: "Unable to read file."
                    }
                }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    ZipInputStream(input.buffered()).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            val normalized = entry.name.replace('\\', '/').trimStart('/')
                            if (normalized == entryPath && !entry.isDirectory) {
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(4096)
                                var read: Int
                                while (zis.read(buf).also { read = it } != -1 && out.size() < MAX_PREVIEW_BYTES) {
                                    out.write(buf, 0, read)
                                }
                                return@withContext out.toByteArray().toString(Charsets.UTF_8)
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }
                "File content unavailable."
            } catch (e: Exception) {
                "Error reading entry: ${e.localizedMessage}"
            }
        }

    private fun extractDataUriIcon(context: Context, html: String): String? {
        return try {
            val match = HTML_DATA_ICON_REGEX.find(html) ?: return null
            val ext = match.groupValues[2].lowercase().let { if (it == "jpeg") "jpg" else it }
            val base64 = match.groupValues[3]
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.size < 64) return null
            val out = File(context.cacheDir, "logos/html_icon.$ext")
            out.parentFile?.mkdirs()
            out.writeBytes(bytes)
            out.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun scoreLogoCandidate(lowerPath: String): Int {
        val isImage = lowerPath.endsWith(".png") || lowerPath.endsWith(".webp") || lowerPath.endsWith(".jpg")
        if (!isImage) return 0
        return when {
            lowerPath.contains("xxxhdpi") && lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 100
            lowerPath.contains("xxhdpi") && lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 95
            lowerPath.contains("xhdpi") && lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 90
            lowerPath.contains("ic_launcher_round") -> 88
            lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 85
            lowerPath.contains("playstore-icon") || lowerPath.contains("app_icon") -> 80
            lowerPath.contains("apple-touch-icon") || lowerPath.contains("icon-512") || lowerPath.contains("icon-192") -> 75
            lowerPath.endsWith("/logo.png") || lowerPath.endsWith("logo.png") -> 70
            lowerPath.endsWith("/icon.png") || lowerPath.endsWith("icon.png") -> 65
            lowerPath.contains("favicon") -> 50
            else -> 0
        }
    }

    private fun isWebAsset(lowerPath: String): Boolean {
        return lowerPath.endsWith(".html") ||
            lowerPath.endsWith(".htm") ||
            lowerPath.endsWith(".css") ||
            lowerPath.endsWith(".js") ||
            lowerPath.endsWith(".mjs") ||
            lowerPath.endsWith(".json") ||
            lowerPath.endsWith(".svg") ||
            lowerPath.endsWith(".png") ||
            lowerPath.endsWith(".jpg") ||
            lowerPath.endsWith(".jpeg") ||
            lowerPath.endsWith(".webp") ||
            lowerPath.endsWith(".gif") ||
            lowerPath.endsWith(".woff") ||
            lowerPath.endsWith(".woff2")
    }
}
