package com.example.data

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

object ProjectInspector {

    private const val MAX_PREVIEW_BYTES = 256 * 1024 // 256 KB text/code preview cap
    private const val MAX_EXTRACT_TOTAL_BYTES = 80L * 1024L * 1024L // 80 MB zip extraction cap
    private const val MAX_ENTRIES = 2500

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

        val extractedDir = File(context.cacheDir, "extracted_project").apply {
            deleteRecursively()
            mkdirs()
        }
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]+"), "_").ifBlank { "index.html" }
        val savedOriginal = File(extractedDir, safeName)
        savedOriginal.writeBytes(rawBytes)

        val previewDir = File(context.cacheDir, "web_preview").apply {
            deleteRecursively()
            mkdirs()
        }
        val outHtml = File(previewDir, "index.html")
        outHtml.writeBytes(rawBytes)

        val html = rawBytes.toString(Charsets.UTF_8)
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
                    path = safeName,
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
            extractedDirPath = extractedDir.absolutePath,
            previewEntryPath = outHtml.absolutePath,
            previewDirPath = previewDir.absolutePath,
            hasIndexHtml = true,
            warnings = warnings
        )
    }

    private fun inspectZipUri(context: Context, uri: Uri, fileName: String): InspectedProject {
        val entries = mutableListOf<ProjectEntry>()
        var totalSize = 0L
        var extractedSize = 0L
        var hasManifest = false
        var hasGradle = false
        var hasAnyHtml = false
        var hasWorkflow = false
        var detectedAppId: String? = null
        var detectedManifestPkg: String? = null
        var detectedNamespace: String? = null
        var detectedAppName: String? = null
        var detectedVersionName: String? = null
        var detectedVersionCode: String? = null

        val extractedDir = File(context.cacheDir, "extracted_project").apply {
            deleteRecursively()
            mkdirs()
        }
        val logosDir = File(context.cacheDir, "logos").apply {
            deleteRecursively()
            mkdirs()
        }
        val previewDir = File(context.cacheDir, "web_preview").apply {
            deleteRecursively()
            mkdirs()
        }

        // First copy uploaded ZIP locally so temporary content:// URI expiry can never break builds or previews.
        val cachedArchive = File(context.cacheDir, "current_project.zip")
        val copiedOk = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(cachedArchive).use { output ->
                    input.copyTo(output)
                }
            } != null && cachedArchive.exists() && cachedArchive.length() > 0L
        } catch (_: Exception) {
            false
        }

        if (!copiedOk) {
            return InspectedProject(
                sourceUri = uri,
                sourceName = fileName,
                sourceType = ProjectSourceType.UNKNOWN,
                warnings = listOf("Unable to read selected ZIP archive. Please pick the file again.")
            )
        }

        var bestLogoCandidate: Pair<Int, File>? = null
        val previewHtmlCandidates = mutableListOf<File>()
        val warnings = mutableListOf<String>()
        val extractedRootPrefix = extractedDir.canonicalPath + File.separator
        val tmp = ByteArray(8192)
        var count = 0

        fun processZipEntry(
            rawEntryName: String,
            isDir: Boolean,
            reportedSize: Long,
            openBytes: () -> java.io.InputStream
        ) {
            if (count >= MAX_ENTRIES) return
            val rawPath = normalizeZipPath(rawEntryName)
            val lower = rawPath.lowercase()
            val shouldSkip = rawPath.isEmpty() ||
                rawPath.contains("..") ||
                lower.startsWith("__macosx/") ||
                lower.startsWith(".git/") ||
                lower.contains("/.git/") ||
                lower.endsWith(".ds_store")
            if (shouldSkip) return

            val name = rawPath.trimEnd('/').substringAfterLast('/')
            val isHtmlFile = lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml")
            val isHighlight = lower.endsWith("androidmanifest.xml") ||
                lower.endsWith("build.gradle") ||
                lower.endsWith("build.gradle.kts") ||
                isHtmlFile ||
                lower.endsWith("package.json") ||
                lower.endsWith("pubspec.yaml") ||
                lower.endsWith("build-apk.yml")

            if (!isDir) {
                val targetFile = File(extractedDir, rawPath)
                val safePath = runCatching { targetFile.canonicalPath.startsWith(extractedRootPrefix) }.getOrDefault(false)
                var writtenBytes = 0L

                if (safePath && extractedSize < MAX_EXTRACT_TOTAL_BYTES) {
                    runCatching {
                        targetFile.parentFile?.mkdirs()
                        openBytes().use { input ->
                            FileOutputStream(targetFile).use { fos ->
                                var n: Int
                                while (input.read(tmp).also { n = it } != -1) {
                                    if (extractedSize + writtenBytes + n > MAX_EXTRACT_TOTAL_BYTES) {
                                        warnings.add("Archive reached 80 MB extraction limit; some large files were skipped.")
                                        break
                                    }
                                    fos.write(tmp, 0, n)
                                    writtenBytes += n
                                }
                            }
                        }
                    }.onFailure { err ->
                        warnings.add("Skipped '$name': ${err.localizedMessage}")
                    }
                    extractedSize += writtenBytes
                    totalSize += writtenBytes
                } else {
                    writtenBytes = reportedSize.coerceAtLeast(0L)
                    totalSize += writtenBytes
                }

                entries.add(
                    ProjectEntry(
                        path = rawPath,
                        name = name,
                        isDirectory = false,
                        sizeBytes = writtenBytes,
                        isHighlight = isHighlight
                    )
                )

                val fileReady = safePath && targetFile.exists() && targetFile.length() > 0L

                if (fileReady && writtenBytes <= 512 * 1024) {
                    when {
                        lower.endsWith("androidmanifest.xml") && !lower.contains("/build/") -> {
                            hasManifest = true
                            val text = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                            if (text != null && detectedManifestPkg == null) {
                                detectedManifestPkg = MANIFEST_PKG_REGEX.find(text)?.groupValues?.get(1)
                            }
                        }
                        (lower.endsWith("build.gradle") || lower.endsWith("build.gradle.kts")) &&
                            !lower.contains("/build/") -> {
                            hasGradle = true
                            val text = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                            if (text != null) {
                                if (detectedAppId == null) {
                                    detectedAppId = APP_ID_REGEX.find(text)?.groupValues?.get(1)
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
                        lower.endsWith("values/strings.xml") && detectedAppName == null -> {
                            val text = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                            if (text != null) {
                                detectedAppName = STRINGS_APP_NAME_REGEX.find(text)?.groupValues?.get(1)?.trim()
                            }
                        }
                        lower.endsWith("package.json") -> {
                            val text = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                            if (text != null) {
                                if (detectedAppName == null) {
                                    detectedAppName = PKG_JSON_NAME_REGEX.find(text)?.groupValues?.get(1)
                                }
                                if (detectedVersionName == null) {
                                    detectedVersionName = PKG_JSON_VERSION_REGEX.find(text)?.groupValues?.get(1)
                                }
                            }
                        }
                        lower.endsWith("pubspec.yaml") -> {
                            val text = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                            if (text != null) {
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
                    }
                } else {
                    if (lower.endsWith("androidmanifest.xml") && !lower.contains("/build/")) hasManifest = true
                    if ((lower.endsWith("build.gradle") || lower.endsWith("build.gradle.kts")) && !lower.contains("/build/")) hasGradle = true
                }

                val isGradleBuildArtifact = lower.contains("/build/intermediates/") ||
                    lower.contains("/build/generated/") ||
                    lower.contains("/build/outputs/") ||
                    lower.contains("/build/tmp/") ||
                    lower.contains("/build/reports/")
                if (isHtmlFile && !lower.contains("/node_modules/") && !isGradleBuildArtifact) {
                    hasAnyHtml = true
                    if (fileReady) {
                        previewHtmlCandidates.add(targetFile)
                        if (writtenBytes <= 512 * 1024 && (detectedAppName == null || bestLogoCandidate == null)) {
                            val text = runCatching { targetFile.readText(Charsets.UTF_8) }.getOrNull()
                            if (text != null) {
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
                    }
                }

                if (lower.contains(".github/workflows/") && (lower.endsWith(".yml") || lower.endsWith(".yaml"))) {
                    hasWorkflow = true
                }

                val logoScore = scoreLogoCandidate(lower)
                if (logoScore > 0 && fileReady && writtenBytes > 128) {
                    val currentBest = bestLogoCandidate?.first ?: 0
                    if (logoScore > currentBest) {
                        val ext = name.substringAfterLast('.', "png")
                        val logoFile = File(logosDir, "extracted_logo.$ext")
                        runCatching {
                            targetFile.copyTo(logoFile, overwrite = true)
                            bestLogoCandidate = logoScore to logoFile
                        }
                    }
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

        // Prefer ZipFile (reads Central Directory reliably on Android/Windows/ZArchiver/GitHub ZIPs)
        val zipFileOk = runCatching {
            ZipFile(cachedArchive).use { zip ->
                val enumEntries = zip.entries()
                while (enumEntries.hasMoreElements() && count < MAX_ENTRIES) {
                    val entry = enumEntries.nextElement()
                    processZipEntry(entry.name, entry.isDirectory, entry.size) {
                        zip.getInputStream(entry)
                    }
                }
            }
        }.isSuccess

        // Fallback to streaming ZipInputStream if Central Directory failed
        if (!zipFileOk || entries.isEmpty()) {
            try {
                entries.clear()
                count = 0
                totalSize = 0L
                extractedSize = 0L
                previewHtmlCandidates.clear()
                ZipInputStream(FileInputStream(cachedArchive).buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null && count < MAX_ENTRIES) {
                        val cur = entry
                        processZipEntry(cur.name, cur.isDirectory, cur.size) {
                            object : java.io.FilterInputStream(zis) {
                                override fun close() {
                                    // Keep outer ZipInputStream open for subsequent entries
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } catch (e: Exception) {
                warnings.add("Archive inspection note: ${e.localizedMessage}")
            }
        }

        // Prioritize applicationId from build.gradle over AndroidManifest package and namespace
        val finalPkg = detectedAppId ?: detectedManifestPkg ?: detectedNamespace
        val sourceType = when {
            hasAnyHtml && !(hasManifest && hasGradle && previewHtmlCandidates.none { it.name.equals("index.html", true) }) ->
                if (hasManifest || hasGradle) ProjectSourceType.ZIP_ANDROID else ProjectSourceType.ZIP_WEB
            hasManifest || hasGradle -> ProjectSourceType.ZIP_ANDROID
            hasAnyHtml -> ProjectSourceType.ZIP_WEB
            else -> ProjectSourceType.UNKNOWN
        }

        val unbuiltTsxRegex = Regex(
            """src\s*=\s*["'][^"']*\.(?:tsx?|jsx)(?:\?[^"']*)?["']""",
            RegexOption.IGNORE_CASE
        )
        fun readSmallHtml(file: File): String = if (file.length() <= 128 * 1024) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        } else ""
        fun isUnbuiltSourceHtml(text: String): Boolean =
            unbuiltTsxRegex.containsMatchIn(text) || text.contains("%PUBLIC_URL%")

        val bestPreviewFile = previewHtmlCandidates.minWithOrNull(
            compareBy<File>(
                { candidate -> isUnbuiltSourceHtml(readSmallHtml(candidate)) },
                {
                    val n = it.name.lowercase()
                    n != "index.html" && n != "index.htm" && n != "index.xhtml"
                },
                { candidate ->
                    val norm = candidate.absolutePath.replace('\\', '/').lowercase()
                    when {
                        norm.contains("/dist/") || norm.contains("/build/web/") ||
                            norm.contains("/build/") || norm.contains("/www/") ||
                            norm.contains("/out/") || norm.contains("/assets/www/") ||
                            norm.contains("/docs/") || norm.contains("/site/") -> 0
                        norm.contains("/public/") -> 2
                        else -> 1
                    }
                },
                { it.absolutePath.count { ch -> ch == '/' } },
                { it.absolutePath.length }
            )
        )
        val bestPreviewHtml = bestPreviewFile?.absolutePath
        var finalPreviewEntryPath = bestPreviewHtml
        var finalPreviewDirPath = bestPreviewHtml?.let { File(it).parent } ?: previewDir.absolutePath

        if (bestPreviewFile != null) {
            val webRootDir = bestPreviewFile.parentFile
            if (webRootDir != null && webRootDir.exists() && webRootDir.isDirectory) {
                runCatching {
                    val rootPrefix = webRootDir.canonicalPath + File.separator
                    val webFiles = LinkedHashMap<String, ByteArray>()
                    webRootDir.walkTopDown().maxDepth(12).forEach { f ->
                        if (f.isFile) {
                            val rel = runCatching { f.canonicalPath.removePrefix(rootPrefix).replace('\\', '/') }.getOrNull()
                            if (!rel.isNullOrBlank() && f.length() <= 20L * 1024L * 1024L) {
                                webFiles[rel] = f.readBytes()
                            }
                        }
                    }
                    val entryRel = bestPreviewFile.canonicalPath.removePrefix(rootPrefix).replace('\\', '/')
                    if (webFiles.containsKey(entryRel)) {
                        val bundled = com.example.builder.OnDeviceWebBundler.prepareWebBundle(context, webFiles, entryRel)
                        com.example.builder.OnDeviceWebBundler.writeBundleToDirectory(bundled, previewDir)
                        val preparedEntry = File(previewDir, bundled.entryFile)
                        if (preparedEntry.exists()) {
                            finalPreviewEntryPath = preparedEntry.absolutePath
                            finalPreviewDirPath = previewDir.absolutePath
                            if (bundled.compiledReactTs) {
                                warnings.add("React/TypeScript project detected — automatically cleaned ${bundled.removedJunkCount} extra file(s) & prepared on-device runtime for Live Preview and APK.")
                            } else if (bundled.removedJunkCount > 0) {
                                warnings.add("Auto-cleaned ${bundled.removedJunkCount} extra/junk file(s) for smoother Preview & APK build.")
                            }
                        }
                    }
                }.onFailure { err ->
                    warnings.add("Preview preparation note: ${err.localizedMessage}")
                }
            }
        }

        if (sourceType == ProjectSourceType.UNKNOWN) {
            warnings.add("Could not detect AndroidManifest.xml, build.gradle, or any HTML file inside this ZIP.")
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
            entries = entries.sortedWith(
                compareByDescending<ProjectEntry> { it.isHighlight }
                    .thenBy { it.isDirectory }
                    .thenBy { it.path.lowercase() }
            ),
            detectedAppName = detectedAppName?.ifBlank { null },
            detectedPackageName = finalPkg,
            detectedVersionName = detectedVersionName,
            detectedVersionCode = detectedVersionCode,
            extractedLogoPath = bestLogoCandidate?.second?.absolutePath,
            extractedDirPath = extractedDir.absolutePath,
            previewEntryPath = finalPreviewEntryPath,
            previewDirPath = finalPreviewDirPath,
            hasAndroidManifest = hasManifest,
            hasGradleBuild = hasGradle,
            hasIndexHtml = hasAnyHtml,
            hasGitHubWorkflow = hasWorkflow,
            warnings = warnings
        )
    }

    /**
     * Loads a rich preview (Code/Text, real Image with dimensions, or Binary info)
     * directly from the extracted local workspace (falling back to cached ZIP / URI).
     */
    suspend fun loadEntryPreview(
        context: Context,
        project: InspectedProject,
        entry: ProjectEntry
    ): ExplorerPreview = withContext(Dispatchers.IO) {
        val lower = entry.name.lowercase()
        val file = resolveExtractedFile(context, project, entry.path)

        if (file == null || !file.exists() || !file.isFile) {
            return@withContext ExplorerPreview.Binary(
                name = entry.name,
                path = entry.path,
                sizeBytes = entry.sizeBytes,
                message = "File could not be extracted from the archive."
            )
        }

        val actualSize = file.length()
        if (isImageFile(lower)) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
            return@withContext ExplorerPreview.Image(
                name = entry.name,
                path = entry.path,
                sizeBytes = actualSize,
                filePath = file.absolutePath,
                widthPx = bounds.outWidth.coerceAtLeast(0),
                heightPx = bounds.outHeight.coerceAtLeast(0)
            )
        }

        if (isTextOrCodeFile(lower) || looksLikeText(file)) {
            return@withContext try {
                val truncated = actualSize > MAX_PREVIEW_BYTES
                val bytes = FileInputStream(file).use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1 && out.size() < MAX_PREVIEW_BYTES) {
                        val toWrite = minOf(n, MAX_PREVIEW_BYTES - out.size())
                        out.write(buf, 0, toWrite)
                    }
                    out.toByteArray()
                }
                val text = bytes.toString(Charsets.UTF_8)
                val lineCount = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
                ExplorerPreview.Code(
                    name = entry.name,
                    path = entry.path,
                    sizeBytes = actualSize,
                    content = text,
                    lineCount = lineCount,
                    truncated = truncated
                )
            } catch (e: Exception) {
                ExplorerPreview.Binary(
                    name = entry.name,
                    path = entry.path,
                    sizeBytes = actualSize,
                    message = "Unable to read text: ${e.localizedMessage}"
                )
            }
        }

        ExplorerPreview.Binary(
            name = entry.name,
            path = entry.path,
            sizeBytes = actualSize,
            message = "Binary file (${ApkShareHelper.formatFileSize(actualSize)}). Preview is supported for code, text, and images."
        )
    }

    private fun resolveExtractedFile(context: Context, project: InspectedProject, entryPath: String): File? {
        val cleanRel = entryPath.replace('\\', '/').trimStart('/')
        if (cleanRel.isBlank() || cleanRel.contains("..")) return null

        // 1. Check extracted project directory
        project.extractedDirPath?.let { dirPath ->
            val root = File(dirPath)
            val candidate = File(root, cleanRel)
            if (candidate.canonicalPath.startsWith(root.canonicalPath + File.separator) && candidate.exists()) {
                return candidate
            }
        }

        // 2. Fallback: extract just this entry from cached ZIP into temp preview folder
        val cachedZip = File(context.cacheDir, "current_project.zip")
        if (cachedZip.exists() && cachedZip.length() > 0L) {
            val tempDir = File(context.cacheDir, "entry_preview").apply { mkdirs() }
            val outFile = File(tempDir, cleanRel.substringAfterLast('/'))
            runCatching {
                ZipInputStream(FileInputStream(cachedZip).buffered()).use { zis ->
                    var ze = zis.nextEntry
                    while (ze != null) {
                        val norm = ze.name.replace('\\', '/').trimStart('/')
                        if (!ze.isDirectory && norm == cleanRel) {
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                            return outFile
                        }
                        zis.closeEntry()
                        ze = zis.nextEntry
                    }
                }
            }
        }

        // 3. Fallback: single HTML URI
        if (project.sourceType == ProjectSourceType.HTML_FILE) {
            project.previewEntryPath?.let { path ->
                val f = File(path)
                if (f.exists()) return f
            }
        }
        return null
    }

    private fun normalizeZipPath(raw: String): String {
        var p = raw.replace('\\', '/').trimStart('/')
        while (p.startsWith("./")) {
            p = p.removePrefix("./")
        }
        return p.trimStart('/')
    }

    fun isImageFile(lowerName: String): Boolean {
        return lowerName.endsWith(".png") ||
            lowerName.endsWith(".jpg") ||
            lowerName.endsWith(".jpeg") ||
            lowerName.endsWith(".webp") ||
            lowerName.endsWith(".gif") ||
            lowerName.endsWith(".bmp") ||
            lowerName.endsWith(".ico")
    }

    fun isTextOrCodeFile(lowerName: String): Boolean {
        return lowerName.endsWith(".html") ||
            lowerName.endsWith(".htm") ||
            lowerName.endsWith(".css") ||
            lowerName.endsWith(".scss") ||
            lowerName.endsWith(".js") ||
            lowerName.endsWith(".mjs") ||
            lowerName.endsWith(".jsx") ||
            lowerName.endsWith(".ts") ||
            lowerName.endsWith(".tsx") ||
            lowerName.endsWith(".json") ||
            lowerName.endsWith(".xml") ||
            lowerName.endsWith(".svg") ||
            lowerName.endsWith(".kt") ||
            lowerName.endsWith(".kts") ||
            lowerName.endsWith(".java") ||
            lowerName.endsWith(".gradle") ||
            lowerName.endsWith(".properties") ||
            lowerName.endsWith(".pro") ||
            lowerName.endsWith(".yml") ||
            lowerName.endsWith(".yaml") ||
            lowerName.endsWith(".toml") ||
            lowerName.endsWith(".md") ||
            lowerName.endsWith(".txt") ||
            lowerName.endsWith(".csv") ||
            lowerName.endsWith(".dart") ||
            lowerName.endsWith(".py") ||
            lowerName.endsWith(".sh") ||
            lowerName.endsWith(".bat") ||
            lowerName.endsWith(".env") ||
            lowerName.endsWith(".gitignore") ||
            lowerName.endsWith(".webmanifest")
    }

    private fun looksLikeText(file: File): Boolean {
        return runCatching {
            val sample = ByteArray(512)
            val read = FileInputStream(file).use { it.read(sample) }
            if (read <= 0) return@runCatching true
            var nullCount = 0
            for (i in 0 until read) {
                if (sample[i].toInt() == 0) nullCount++
            }
            nullCount == 0
        }.getOrDefault(false)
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
        val isImage = lowerPath.endsWith(".png") ||
            lowerPath.endsWith(".webp") ||
            lowerPath.endsWith(".jpg") ||
            lowerPath.endsWith(".jpeg")
        if (!isImage) return 0
        return when {
            lowerPath.contains("xxxhdpi") && lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 100
            lowerPath.contains("xxhdpi") && lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 95
            lowerPath.contains("xhdpi") && lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 90
            lowerPath.contains("ic_launcher_round") -> 88
            lowerPath.contains("ic_launcher") && !lowerPath.contains("background") -> 85
            lowerPath.contains("playstore-icon") || lowerPath.contains("app_icon") -> 80
            lowerPath.contains("apple-touch-icon") || lowerPath.contains("icon-512") || lowerPath.contains("icon-192") -> 75
            lowerPath.endsWith("/logo.png") || lowerPath.endsWith("logo.png") ||
                lowerPath.endsWith("/logo.jpg") || lowerPath.endsWith("logo.jpg") -> 70
            lowerPath.endsWith("/icon.png") || lowerPath.endsWith("icon.png") ||
                lowerPath.endsWith("/icon.jpg") || lowerPath.endsWith("icon.jpg") -> 65
            lowerPath.contains("favicon") -> 50
            else -> 0
        }
    }
}
