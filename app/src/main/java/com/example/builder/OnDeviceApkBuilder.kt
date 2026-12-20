package com.example.builder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.example.data.ApkShareHelper
import com.example.data.InspectedProject
import com.example.data.ProjectConfig
import com.example.data.ProjectSourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

object OnDeviceApkBuilder {

    private const val SHELL_ASSET = "webview_shell.apk"
    private const val TEMPLATE_PACKAGE = "com.apkstudio.shell.template"
    private const val TEMPLATE_APP_NAME = "WebAppTemplateName"
    private const val TEMPLATE_VERSION_NAME = "1.0.0"
    private const val MAX_TOTAL_WEB_BYTES = 80L * 1024L * 1024L

    private val ICON_DENSITIES = listOf(
        "res/mipmap-mdpi-v4" to 48,
        "res/mipmap-hdpi-v4" to 72,
        "res/mipmap-xhdpi-v4" to 96,
        "res/mipmap-xxhdpi-v4" to 144,
        "res/mipmap-xxxhdpi-v4" to 192
    )

    data class WebBundlePlan(
        val webRootLabel: String,
        val entryFile: String,
        val files: Map<String, ByteArray>
    )

    suspend fun buildApk(
        context: Context,
        project: InspectedProject,
        config: ProjectConfig,
        extraWebFiles: Map<String, ByteArray> = emptyMap(),
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val safeAppName = config.appName.trim().ifBlank {
                project.detectedAppName ?: project.sourceName.substringBeforeLast('.').ifBlank { "WebApp" }
            }
            val safePkg = config.packageName.trim().lowercase().ifBlank {
                project.detectedPackageName?.takeIf { ProjectConfig.PACKAGE_REGEX.matches(it) }
                    ?: generateSafePackageName(safeAppName)
            }
            if (!ProjectConfig.PACKAGE_REGEX.matches(safePkg)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Invalid package name '$safePkg'. Example: com.yourname.app")
                )
            }
            val safeVersionName = config.versionName.trim().ifBlank { "1.0.0" }
            val safeVersionCode = config.versionCode.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1

            onLog("> On-Device APK Engine initialized")
            onLog("> Target: $safeAppName ($safePkg) v$safeVersionName ($safeVersionCode)")

            // Step 1: Extract & collect project files from local cache (never fails on temp content:// URI)
            onProgress(0.10f, "Extracting & verifying project files...")
            onLog("> Step 1/6: Extracting project files from ${project.sourceName}...")
            val rawProjectFiles = if (extraWebFiles.isNotEmpty()) {
                extraWebFiles
            } else {
                collectProjectFilesReliably(context, project, onLog)
            }

            if (rawProjectFiles.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("Could not extract any files from '${project.sourceName}'. Please re-upload the ZIP or HTML file.")
                )
            }

            // Step 2: Inspect extracted files & summarize exact breakdown
            onProgress(0.22f, "Inspecting extracted files...")
            val htmlCount = rawProjectFiles.keys.count { isHtmlExt(it.lowercase()) }
            val codeCount = rawProjectFiles.keys.count {
                val l = it.lowercase()
                l.endsWith(".css") || l.endsWith(".js") || l.endsWith(".mjs") || l.endsWith(".json")
            }
            val nativeCount = rawProjectFiles.keys.count {
                val l = it.lowercase()
                l.endsWith(".kt") || l.endsWith(".java")
            }
            val xmlCount = rawProjectFiles.keys.count { it.lowercase().endsWith(".xml") }
            val imgCount = rawProjectFiles.keys.count {
                val l = it.lowercase()
                l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".webp") || l.endsWith(".gif") || l.endsWith(".svg")
            }
            val otherCount = (rawProjectFiles.size - htmlCount - codeCount - nativeCount - xmlCount - imgCount).coerceAtLeast(0)
            onLog("> Step 2/6: Found ${rawProjectFiles.size} file(s) — $htmlCount HTML, $codeCount CSS/JS, $nativeCount Kotlin/Java, $xmlCount XML, $imgCount images, $otherCount other")

            // Step 3: Select web root & entry HTML (supports root, wrapped dir, dist/, build/, public/, www/, assets/, hybrid Android+Web ZIPs!)
            val bundlePlan = selectWebRootAndFiles(rawProjectFiles)
            if (bundlePlan == null) {
                val hasGradle = rawProjectFiles.keys.any {
                    val l = it.lowercase()
                    l.endsWith("build.gradle") || l.endsWith("build.gradle.kts")
                }
                val sample = rawProjectFiles.keys.take(5).joinToString(", ")
                return@withContext Result.failure(
                    IllegalStateException(
                        if (hasGradle) {
                            "Extracted $nativeCount Kotlin/Java, $xmlCount XML, $imgCount image(s) with 0 HTML files ($sample). Pure Kotlin/Gradle Android source projects cannot be compiled into native bytecode directly on a phone (no Gradle/kotlinc/aapt2 compiler on Android). Upload a Web/HTML ZIP or hybrid Android+Web ZIP to build an installable APK directly on-device, or tap View Files to inspect all extracted code & images."
                        } else {
                            "No .html/.htm/.xhtml file found inside ZIP ($sample). Make sure your ZIP contains index.html or another web page file."
                        }
                    )
                )
            }

            val entryBytes = bundlePlan.files[bundlePlan.entryFile]
            if (isUnbuiltModuleHtml(entryBytes)) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "This ZIP contains unbuilt React/TypeScript/JSX source (${bundlePlan.entryFile}) with no compiled dist/ or build/ folder. Android WebView cannot run raw .tsx/.ts/.jsx files directly—run 'npm run build' first and upload the built output ZIP."
                    )
                )
            }
            if (isUnbuiltCraHtml(entryBytes)) {
                return@withContext Result.failure(
                    IllegalStateException(
                        "This ZIP contains an unbuilt Create React App template (${bundlePlan.entryFile} with %PUBLIC_URL%) and no compiled build/ folder. Upload the compiled build/ output ZIP."
                    )
                )
            }

            onLog("> Step 3/6: Web root '${bundlePlan.webRootLabel}' • Entry: ${bundlePlan.entryFile} (${bundlePlan.files.size} bundled files)")
            onProgress(0.36f, "Patching AndroidManifest.xml & resources...")

            // Step 4: Load clean base WebView shell & patch binary AndroidManifest.xml + resources.arsc
            val shellEntries = LinkedHashMap<String, ApkSignerV1V2.ZipEntryData>()
            context.assets.open(SHELL_ASSET).use { stream ->
                ZipInputStream(stream.buffered()).use { zis ->
                    var ze = zis.nextEntry
                    while (ze != null) {
                        if (!ze.isDirectory) {
                            val name = ze.name
                            val skip = name.startsWith("assets/www/") ||
                                name == "assets/app_config.json" ||
                                name.startsWith("res/mipmap-") ||
                                name.startsWith("META-INF/")
                            if (!skip) {
                                val bytes = zis.readBytes()
                                shellEntries[name] = ApkSignerV1V2.ZipEntryData(
                                    name = name,
                                    data = bytes,
                                    stored = name == "resources.arsc"
                                )
                            }
                        }
                        zis.closeEntry()
                        ze = zis.nextEntry
                    }
                }
            }

            val origManifest = shellEntries["AndroidManifest.xml"]?.data
                ?: return@withContext Result.failure(Exception("Shell AndroidManifest.xml missing."))
            val patchedManifest = BinaryResourcePatcher.patchManifestXml(
                axml = origManifest,
                replacements = mapOf(
                    TEMPLATE_PACKAGE to safePkg,
                    TEMPLATE_VERSION_NAME to safeVersionName
                ),
                newVersionCode = safeVersionCode
            )
            shellEntries["AndroidManifest.xml"] = ApkSignerV1V2.ZipEntryData("AndroidManifest.xml", patchedManifest, stored = false)

            val origArsc = shellEntries["resources.arsc"]?.data
                ?: return@withContext Result.failure(Exception("Shell resources.arsc missing."))
            val patchedArsc = BinaryResourcePatcher.patchResourcesArsc(
                arsc = origArsc,
                stringReplacements = mapOf(TEMPLATE_APP_NAME to safeAppName),
                newPackageName = safePkg
            )
            shellEntries["resources.arsc"] = ApkSignerV1V2.ZipEntryData("resources.arsc", patchedArsc, stored = true)
            onLog("> Step 4/6: Patched binary manifest & resources ($safePkg, label=\"$safeAppName\")")

            // Step 5: Generate custom launcher icons + bundle ALL web assets into assets/www/
            onProgress(0.52f, "Embedding icons & web assets...")
            val baseLogo = loadLogoBitmap(context, config, safeAppName)
            for ((dir, px) in ICON_DENSITIES) {
                shellEntries["$dir/ic_launcher.png"] =
                    ApkSignerV1V2.ZipEntryData("$dir/ic_launcher.png", renderLauncherIconPng(baseLogo, px, false), stored = true)
                shellEntries["$dir/ic_launcher_round.png"] =
                    ApkSignerV1V2.ZipEntryData("$dir/ic_launcher_round.png", renderLauncherIconPng(baseLogo, px, true), stored = true)
            }
            baseLogo.recycle()

            val cfgJson = JSONObject()
                .put("appName", safeAppName)
                .put("entryFile", bundlePlan.entryFile)
                .put("enableJs", config.enableJavaScript)
                .put("enableDomStorage", config.enableDomStorage)
                .put("enableZoom", config.enableZoom)
                .put("fullScreen", config.fullScreen)
                .toString()
            shellEntries["assets/app_config.json"] = ApkSignerV1V2.ZipEntryData(
                name = "assets/app_config.json",
                data = cfgJson.toByteArray(Charsets.UTF_8),
                stored = false
            )

            for ((relPath, bytes) in bundlePlan.files) {
                val safeRel = normalizePath(relPath)
                if (safeRel.isBlank() || safeRel.contains("..")) continue
                val entryName = "assets/www/$safeRel"
                val lower = safeRel.lowercase()
                val alreadyCompressed = lower.endsWith(".png") || lower.endsWith(".jpg") ||
                    lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".woff2") ||
                    lower.endsWith(".mp3") || lower.endsWith(".mp4") || lower.endsWith(".ogg")
                shellEntries[entryName] = ApkSignerV1V2.ZipEntryData(entryName, bytes, stored = alreadyCompressed)
            }
            onLog("> Step 5/6: Embedded ${bundlePlan.files.size} asset(s) + 5-density custom launcher icons")

            // Step 6: Zipalign & cryptographically sign with RSA-2048 (v1 JAR + v2 APK Signature Scheme)
            onProgress(0.76f, "Zipaligning & signing APK (v1 + v2)...")
            val signingDir = File(context.filesDir, "apk_builder_signing")
            val identity = ApkSignerV1V2.loadOrCreateSigningIdentity(signingDir)

            val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
            val safeFileBase = safeAppName
                .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                .trim('_')
                .take(32)
                .ifBlank { "MyApp" }
            val cleanVer = safeVersionName.replace(Regex("[^a-zA-Z0-9._-]+"), "").ifBlank { "1.0" }
            val outFile = File(apksDir, "${safeFileBase}_v$cleanVer.apk")
            if (outFile.exists()) outFile.delete()

            ApkSignerV1V2.buildAlignedSignedApk(
                entries = shellEntries.values.toList(),
                identity = identity,
                outputFile = outFile
            )
            onLog("> Step 6/6: Zipaligned & signed (RSA-2048, v1 + v2)")

            onProgress(0.95f, "Verifying installable APK integrity...")
            val verification = ApkShareHelper.verifyApkFile(context, outFile)
            if (!verification.isValidApk) {
                val reason = verification.errorMessage ?: "Generated APK failed integrity verification."
                onLog("> ERROR: $reason")
                return@withContext Result.failure(IllegalStateException(reason))
            }

            onLog("> VERIFIED: Package=${verification.parsedPackageName} | SHA-256=${verification.sha256Short}")
            onProgress(1f, "Real signed APK ready!")
            onLog("> SUCCESS: Built ${outFile.name} (${ApkShareHelper.formatFileSize(outFile.length())})")
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Reads project files reliably in priority order:
     * 1. Already-extracted cacheDir/extracted_project/ (instant, never fails on content:// permissions)
     * 2. Cached ZIP copy cacheDir/current_project.zip
     * 3. Original content:// URI (last resort)
     */
    private fun collectProjectFilesReliably(
        context: Context,
        project: InspectedProject,
        onLog: (String) -> Unit
    ): Map<String, ByteArray> {
        if (project.sourceType == ProjectSourceType.HTML_FILE) {
            project.extractedDirPath?.let { dirPath ->
                val files = readDirectoryFiles(File(dirPath))
                if (files.isNotEmpty()) {
                    return mapOf("index.html" to files.values.first())
                }
            }
            project.sourceUri?.let { uri ->
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    return mapOf("index.html" to bytes)
                }
            }
            return emptyMap()
        }

        project.extractedDirPath?.let { dirPath ->
            val dir = File(dirPath)
            if (dir.exists() && dir.isDirectory) {
                val fromDir = readDirectoryFiles(dir)
                if (fromDir.isNotEmpty()) {
                    onLog("> Loaded ${fromDir.size} extracted file(s) from local workspace")
                    return fromDir
                }
            }
        }

        val cachedZip = File(context.cacheDir, "current_project.zip")
        if (cachedZip.exists() && cachedZip.length() > 0L) {
            onLog("> Re-extracting cached archive (${ApkShareHelper.formatFileSize(cachedZip.length())})...")
            val extracted = readZipFileReliably(cachedZip)
            if (extracted.isNotEmpty()) return extracted
        }

        val uri = project.sourceUri ?: return emptyMap()
        return try {
            context.contentResolver.openInputStream(uri)?.buffered()?.use { readZipStream(it) }.orEmpty()
        } catch (e: Exception) {
            onLog("> WARN: Could not reopen original URI: ${e.localizedMessage}")
            emptyMap()
        }
    }

    private fun readDirectoryFiles(root: File): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        val rootPath = root.canonicalPath + File.separator
        root.walkTopDown().forEach { file ->
            if (file.isFile) {
                val rel = file.canonicalPath.removePrefix(rootPath).replace('\\', '/')
                if (rel.isNotBlank() && !shouldSkipPath(rel.lowercase())) {
                    total += file.length()
                    if (total > MAX_TOTAL_WEB_BYTES) {
                        throw IllegalStateException("Project exceeds 80 MB on-device APK limit.")
                    }
                    out[rel] = file.readBytes()
                }
            }
        }
        return out
    }

    private fun readZipFileReliably(zipFile: File): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        val zipOk = runCatching {
            ZipFile(zipFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val ze = entries.nextElement()
                    if (!ze.isDirectory) {
                        val normalized = normalizePath(ze.name)
                        if (normalized.isNotBlank() && !normalized.contains("..") && !shouldSkipPath(normalized.lowercase())) {
                            runCatching {
                                val bytes = zip.getInputStream(ze).use { it.readBytes() }
                                total += bytes.size
                                if (total > MAX_TOTAL_WEB_BYTES) {
                                    throw IllegalStateException("ZIP archive exceeds 80 MB on-device APK limit.")
                                }
                                out[normalized] = bytes
                            }.onFailure { err ->
                                if (err is IllegalStateException) throw err
                            }
                        }
                    }
                }
            }
        }.isSuccess
        if (zipOk && out.isNotEmpty()) return out
        return FileInputStream(zipFile).buffered().use { readZipStream(it) }
    }

    private fun readZipStream(stream: java.io.InputStream): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(stream).use { zis ->
            var ze = zis.nextEntry
            while (ze != null) {
                if (!ze.isDirectory) {
                    val normalized = normalizePath(ze.name)
                    if (normalized.isNotBlank() && !normalized.contains("..") && !shouldSkipPath(normalized.lowercase())) {
                        val bytes = zis.readBytes()
                        total += bytes.size
                        if (total > MAX_TOTAL_WEB_BYTES) {
                            throw IllegalStateException("ZIP archive exceeds 80 MB on-device APK limit.")
                        }
                        out[normalized] = bytes
                    }
                }
                zis.closeEntry()
                ze = zis.nextEntry
            }
        }
        return out
    }

    private fun normalizePath(raw: String): String {
        var p = raw.replace('\\', '/').trimStart('/')
        while (p.startsWith("./")) {
            p = p.removePrefix("./")
        }
        return p.trimStart('/')
    }

    private fun isHtmlExt(lower: String): Boolean {
        return lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml")
    }

    private val UNBUILT_SCRIPT_REGEX = Regex(
        """src\s*=\s*["'][^"']*\.(?:tsx?|jsx)(?:\?[^"']*)?["']""",
        RegexOption.IGNORE_CASE
    )

    private fun isUnbuiltModuleHtml(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty() || bytes.size > 128 * 1024) return false
        return UNBUILT_SCRIPT_REGEX.containsMatchIn(bytes.toString(Charsets.UTF_8))
    }

    private fun isUnbuiltCraHtml(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty() || bytes.size > 128 * 1024) return false
        return bytes.toString(Charsets.UTF_8).contains("%PUBLIC_URL%")
    }

    private fun shouldSkipPath(lower: String): Boolean {
        return lower.startsWith("__macosx/") ||
            lower.startsWith(".git/") ||
            lower.contains("/.git/") ||
            lower.startsWith("node_modules/") ||
            lower.contains("/node_modules/") ||
            lower.endsWith(".ds_store")
    }

    /**
     * Smart web-root resolver for ANY ZIP structure:
     * - Strips a single outer wrapper folder (e.g. `my-app-main/`)
     * - Checks root `index.html` / `index.htm`
     * - Checks common web output/hybrid folders (`app/src/main/assets/www/`, `app/src/main/assets/`, `assets/www/`, `assets/`, `dist/`, `build/`, `public/`, `www/`, `web/`, `out/`)
     * - Falls back to ANY `.html`/`.htm` file and sets its parent directory as web root!
     */
    fun selectWebRootAndFiles(rawFiles: Map<String, ByteArray>): WebBundlePlan? {
        if (rawFiles.isEmpty()) return null
        val normalized = LinkedHashMap<String, ByteArray>(rawFiles.size)
        for ((k, v) in rawFiles) {
            val clean = normalizePath(k)
            if (clean.isNotBlank() && !clean.contains("..")) {
                normalized[clean] = v
            }
        }
        if (normalized.isEmpty()) return null
        val stripped = stripCommonWrapperDir(normalized)

        val rootIndex = stripped.keys.firstOrNull {
            it.equals("index.html", ignoreCase = true) ||
                it.equals("index.htm", ignoreCase = true) ||
                it.equals("index.xhtml", ignoreCase = true)
        }
        val rootIsUnbuiltSource = rootIndex != null && isUnbuiltModuleHtml(stripped[rootIndex])
        if (rootIndex != null && !rootIsUnbuiltSource) {
            val cleaned = filterOutGradleBoilerplate(stripped)
            return WebBundlePlan(
                webRootLabel = "/",
                entryFile = rootIndex,
                files = cleaned.ifEmpty { stripped }
            )
        }

        val preferredRoots = listOf(
            "app/src/main/assets/www/",
            "app/src/main/assets/",
            "assets/www/",
            "assets/",
            "dist/",
            "build/web/",
            "build/",
            "public/",
            "www/",
            "web/",
            "out/",
            "docs/",
            "site/"
        )
        for (prefix in preferredRoots) {
            val subFiles = stripped.filterKeys { it.startsWith(prefix, ignoreCase = true) }
                .mapKeys { (k, _) -> k.substring(prefix.length) }
                .filterKeys { it.isNotBlank() }
            val subIndex = subFiles.keys.firstOrNull {
                it.equals("index.html", ignoreCase = true) ||
                    it.equals("index.htm", ignoreCase = true) ||
                    it.equals("index.xhtml", ignoreCase = true)
            } ?: subFiles.keys.firstOrNull {
                isHtmlExt(it.lowercase())
            }
            if (subIndex != null && !isUnbuiltModuleHtml(subFiles[subIndex]) && !isUnbuiltCraHtml(subFiles[subIndex])) {
                return WebBundlePlan(
                    webRootLabel = prefix.trimEnd('/'),
                    entryFile = subIndex,
                    files = subFiles
                )
            }
        }

        if (rootIndex != null) {
            val cleaned = filterOutGradleBoilerplate(stripped)
            return WebBundlePlan(
                webRootLabel = "/",
                entryFile = rootIndex,
                files = cleaned.ifEmpty { stripped }
            )
        }

        val allHtml = stripped.keys.filter {
            val l = it.lowercase()
            isHtmlExt(l) &&
                !l.contains("/build/intermediates/") &&
                !l.contains("/build/generated/") &&
                !l.contains("/build/outputs/") &&
                !l.contains("/build/tmp/")
        }
        if (allHtml.isEmpty()) return null

        val bestHtml = allHtml.minWithOrNull(
            compareBy<String>(
                {
                    val name = it.substringAfterLast('/').lowercase()
                    name != "index.html" && name != "index.htm" && name != "index.xhtml"
                },
                { it.count { ch -> ch == '/' } },
                { it.length }
            )
        ) ?: return null

        val parentDir = if (bestHtml.contains('/')) bestHtml.substringBeforeLast('/') + "/" else ""
        return if (parentDir.isNotEmpty()) {
            val scoped = stripped.filterKeys { it.startsWith(parentDir) }
                .mapKeys { (k, _) -> k.removePrefix(parentDir) }
                .filterKeys { it.isNotBlank() }
            WebBundlePlan(
                webRootLabel = parentDir.trimEnd('/'),
                entryFile = bestHtml.removePrefix(parentDir),
                files = scoped
            )
        } else {
            WebBundlePlan(
                webRootLabel = "/",
                entryFile = bestHtml,
                files = filterOutGradleBoilerplate(stripped).ifEmpty { stripped }
            )
        }
    }

    private fun filterOutGradleBoilerplate(files: Map<String, ByteArray>): Map<String, ByteArray> {
        return files.filterKeys { path ->
            val l = path.lowercase()
            !l.endsWith(".kt") && !l.endsWith(".java") && !l.endsWith(".gradle") &&
                !l.endsWith(".gradle.kts") && !l.endsWith(".jar") && !l.endsWith(".jks") &&
                !l.endsWith(".keystore") && !l.startsWith("gradle/") && !l.startsWith(".github/")
        }
    }

    private fun stripCommonWrapperDir(files: Map<String, ByteArray>): Map<String, ByteArray> {
        var current = files
        while (current.isNotEmpty()) {
            val firstSlash = current.keys.map { it.indexOf('/') }
            if (firstSlash.any { it <= 0 }) break
            val topDirs = current.keys.map { it.substringBefore('/') }.toSet()
            if (topDirs.size != 1) break
            val prefix = topDirs.first() + "/"
            val next = LinkedHashMap<String, ByteArray>(current.size)
            for ((k, v) in current) {
                val stripped = k.removePrefix(prefix)
                if (stripped.isNotBlank()) next[stripped] = v
            }
            if (next.isEmpty()) break
            current = next
        }
        return current
    }

    private fun generateSafePackageName(appName: String): String {
        val slug = appName.lowercase()
            .replace(Regex("[^a-z0-9]+"), "")
            .take(18)
            .ifBlank { "webapp" }
        val safeTail = if (slug.first().isDigit()) "a$slug" else slug
        return "com.appstudio.$safeTail"
    }

    private fun loadLogoBitmap(
        context: Context,
        config: ProjectConfig,
        appName: String
    ): Bitmap {
        config.customLogoUri?.let { uri ->
            decodeSampledBitmap { opts ->
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }?.let { return it }
        }
        config.extractedLogoPath?.let { path ->
            val f = File(path)
            if (f.exists()) {
                decodeSampledBitmap { opts ->
                    BitmapFactory.decodeFile(f.absolutePath, opts)
                }?.let { return it }
            }
        }
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(Color.parseColor("#0EA5E9"), Color.parseColor("#10B981")),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)
        val letter = appName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 270f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val y = size / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(letter, size / 2f, y, textPaint)
        return bmp
    }

    private fun renderLauncherIconPng(source: Bitmap, size: Int, circle: Boolean): ByteArray {
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val clipPath = Path()
        val rect = RectF(0f, 0f, size.toFloat(), size.toFloat())
        if (circle) {
            clipPath.addOval(rect, Path.Direction.CW)
        } else {
            val r = size * 0.2f
            clipPath.addRoundRect(rect, r, r, Path.Direction.CW)
        }
        canvas.clipPath(clipPath)

        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val scale = maxOf(size / srcW, size / srcH)
        val drawW = srcW * scale
        val drawH = srcH * scale
        val left = (size - drawW) / 2f
        val top = (size - drawH) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, RectF(left, top, left + drawW, top + drawH), paint)

        val bos = ByteArrayOutputStream()
        output.compress(Bitmap.CompressFormat.PNG, 100, bos)
        output.recycle()
        return bos.toByteArray()
    }

    private fun decodeSampledBitmap(decode: (BitmapFactory.Options) -> Bitmap?): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            decode(bounds)
            var sampleSize = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sampleSize > 1024) sampleSize *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            decode(opts)
        } catch (_: Exception) {
            null
        }
    }
}
