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
import java.util.zip.ZipInputStream

object OnDeviceApkBuilder {

    private const val SHELL_ASSET = "webview_shell.apk"
    private const val TEMPLATE_PACKAGE = "com.apkstudio.shell.template"
    private const val TEMPLATE_APP_NAME = "WebAppTemplateName"
    private const val TEMPLATE_VERSION_NAME = "1.0.0"

    private val ICON_DENSITIES = listOf(
        "res/mipmap-mdpi-v4" to 48,
        "res/mipmap-hdpi-v4" to 72,
        "res/mipmap-xhdpi-v4" to 96,
        "res/mipmap-xxhdpi-v4" to 144,
        "res/mipmap-xxxhdpi-v4" to 192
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

            onProgress(0.10f, "Collecting your project files...")
            onLog("> On-Device APK Engine initialized (No GitHub, No Token required)")
            onLog("> Target App: $safeAppName ($safePkg) v$safeVersionName ($safeVersionCode)")

            // 1. Collect web assets from HTML file, Web ZIP, GitHub web repo, or Android ZIP assets
            val rawWebFiles = if (extraWebFiles.isNotEmpty()) {
                extraWebFiles
            } else {
                collectWebFilesFromProject(context, project)
            }

            if (rawWebFiles.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        if (project.hasGradleBuild && !project.hasIndexHtml) {
                            "This ZIP is a pure Kotlin/Gradle Android project without HTML assets. Full Gradle compilation requires a remote PC/Build Server URL (in Settings), or upload an HTML / Web ZIP project to compile directly on this phone."
                        } else {
                            "No HTML/CSS/JS web files found in the selected project."
                        }
                    )
                )
            }

            val normalizedWebFiles = stripCommonWrapperDir(rawWebFiles)
            val entryFile = detectEntryHtml(normalizedWebFiles.keys)
            onLog("> Bundled ${normalizedWebFiles.size} web asset file(s) • Entry: $entryFile")
            onProgress(0.30f, "Loading WebView shell & patching manifest...")

            // 2. Read base WebView APK shell from assets
            val shellEntries = LinkedHashMap<String, ApkSignerV1V2.ZipEntryData>()
            context.assets.open(SHELL_ASSET).use { stream ->
                ZipInputStream(stream.buffered()).use { zis ->
                    var ze = zis.nextEntry
                    while (ze != null) {
                        if (!ze.isDirectory) {
                            val name = ze.name
                            // Skip old placeholder www, icons, and config — we replace all of them
                            val skip = name.startsWith("assets/www/") ||
                                name == "assets/app_config.json" ||
                                name.startsWith("res/mipmap-") ||
                                name.startsWith("META-INF/")
                            if (!skip) {
                                val bytes = zis.readBytes()
                                val stored = name == "resources.arsc"
                                shellEntries[name] = ApkSignerV1V2.ZipEntryData(name, bytes, stored = stored)
                            }
                        }
                        zis.closeEntry()
                        ze = zis.nextEntry
                    }
                }
            }

            // 3. Patch binary AndroidManifest.xml (package name, versionName, versionCode)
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
            shellEntries["AndroidManifest.xml"] = ApkSignerV1V2.ZipEntryData(
                name = "AndroidManifest.xml",
                data = patchedManifest,
                stored = false
            )
            onLog("> Patched binary AndroidManifest.xml (package=$safePkg, v$safeVersionName)")

            // 4. Patch binary resources.arsc (app_name & package name)
            val origArsc = shellEntries["resources.arsc"]?.data
                ?: return@withContext Result.failure(Exception("Shell resources.arsc missing."))
            val patchedArsc = BinaryResourcePatcher.patchResourcesArsc(
                arsc = origArsc,
                stringReplacements = mapOf(TEMPLATE_APP_NAME to safeAppName),
                newPackageName = safePkg
            )
            shellEntries["resources.arsc"] = ApkSignerV1V2.ZipEntryData(
                name = "resources.arsc",
                data = patchedArsc,
                stored = true
            )
            onLog("> Patched resources.arsc (label=\"$safeAppName\")")

            // 5. Generate & scale custom launcher icons for ALL 5 densities
            onProgress(0.48f, "Generating custom app icons...")
            val baseLogo = loadLogoBitmap(context, config, safeAppName)
            for ((dir, px) in ICON_DENSITIES) {
                val squarePng = renderLauncherIconPng(baseLogo, px, circle = false)
                val roundPng = renderLauncherIconPng(baseLogo, px, circle = true)
                shellEntries["$dir/ic_launcher.png"] =
                    ApkSignerV1V2.ZipEntryData("$dir/ic_launcher.png", squarePng, stored = true)
                shellEntries["$dir/ic_launcher_round.png"] =
                    ApkSignerV1V2.ZipEntryData("$dir/ic_launcher_round.png", roundPng, stored = true)
            }
            baseLogo.recycle()
            onLog("> Embedded custom launcher icons (mdpi → xxxhdpi)")

            // 6. Write runtime config for WebAppActivity
            onProgress(0.60f, "Embedding web app assets...")
            val cfgJson = JSONObject()
                .put("appName", safeAppName)
                .put("entryFile", entryFile)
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

            // 7. Embed all normalized user web assets under assets/www/
            for ((relPath, bytes) in normalizedWebFiles) {
                val safeRel = relPath.trimStart('/')
                if (safeRel.isBlank() || safeRel.contains("..")) continue
                val entryName = "assets/www/$safeRel"
                val lower = safeRel.lowercase()
                val alreadyCompressed = lower.endsWith(".png") || lower.endsWith(".jpg") ||
                    lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".woff2") ||
                    lower.endsWith(".mp3") || lower.endsWith(".mp4") || lower.endsWith(".ogg")
                shellEntries[entryName] = ApkSignerV1V2.ZipEntryData(
                    name = entryName,
                    data = bytes,
                    stored = alreadyCompressed
                )
            }

            // 8. Sign with real RSA-2048 keypair (APK Signature Scheme v1 JAR + v2 Sig Block) & 4-byte zipalign
            onProgress(0.78f, "Zipaligning & signing APK (v1 + v2)...")
            val signingDir = File(context.filesDir, "apk_builder_signing")
            val identity = ApkSignerV1V2.loadOrCreateSigningIdentity(signingDir)
            onLog("> Signing with RSA-2048 X.509 certificate (v1 JAR + v2 APK Signature Scheme)")

            val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
            val safeFileBase = safeAppName
                .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                .trim('_')
                .take(32)
                .ifBlank { "MyApp" }
            val outFile = File(apksDir, "${safeFileBase}_v${safeVersionName.replace(Regex("[^a-zA-Z0-9._-]+"), "")}.apk")
            if (outFile.exists()) outFile.delete()

            ApkSignerV1V2.buildAlignedSignedApk(
                entries = shellEntries.values.toList(),
                identity = identity,
                outputFile = outFile
            )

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

    private fun collectWebFilesFromProject(
        context: Context,
        project: InspectedProject
    ): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        val uri = project.sourceUri ?: return out

        if (project.sourceType == ProjectSourceType.HTML_FILE) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes != null && bytes.isNotEmpty()) {
                out["index.html"] = bytes
            }
            return out
        }

        // Extract files from ZIP archive with memory safety cap (80 MB)
        val maxTotalBytes = 80L * 1024L * 1024L
        var runningTotal = 0L
        val isAndroidZip = project.hasAndroidManifest || project.hasGradleBuild
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ZipInputStream(stream.buffered()).use { zis ->
                var ze = zis.nextEntry
                while (ze != null) {
                    if (!ze.isDirectory) {
                        val normalized = ze.name.replace('\\', '/').trimStart('/')
                        val lower = normalized.lowercase()
                        val skipMeta = lower.startsWith("__macosx/") ||
                            lower.startsWith(".git/") ||
                            lower.contains("/node_modules/") ||
                            lower.startsWith("node_modules/") ||
                            lower.endsWith(".ds_store")
                        if (!skipMeta) {
                            val targetKey = if (isAndroidZip) {
                                val assetsIdx = lower.indexOf("assets/www/")
                                if (assetsIdx >= 0) {
                                    normalized.substring(assetsIdx + "assets/www/".length)
                                } else {
                                    val idx = lower.indexOf("assets/")
                                    if (idx >= 0 && isWebFile(lower)) {
                                        normalized.substring(idx + "assets/".length)
                                    } else null
                                }
                            } else {
                                normalized
                            }
                            if (!targetKey.isNullOrBlank()) {
                                val bytes = zis.readBytes()
                                runningTotal += bytes.size
                                if (runningTotal > maxTotalBytes) {
                                    throw IllegalStateException("Project archive exceeds 80 MB on-device limit.")
                                }
                                out[targetKey] = bytes
                            }
                        }
                    }
                    zis.closeEntry()
                    ze = zis.nextEntry
                }
            }
        }
        return out
    }

    private fun isWebFile(lower: String): Boolean {
        return lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".css") ||
            lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".json") ||
            lower.endsWith(".svg") || lower.endsWith(".png") || lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") || lower.endsWith(".gif") || lower.endsWith(".webp") ||
            lower.endsWith(".ico") || lower.endsWith(".woff") || lower.endsWith(".woff2") ||
            lower.endsWith(".ttf") || lower.endsWith(".mp3") || lower.endsWith(".mp4") ||
            lower.endsWith(".ogg") || lower.endsWith(".wasm")
    }

    private fun stripCommonWrapperDir(files: Map<String, ByteArray>): Map<String, ByteArray> {
        if (files.isEmpty()) return files
        // Keep stripping while every path shares the same single top-level directory
        var current = files
        while (true) {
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

    private fun detectEntryHtml(paths: Set<String>): String {
        paths.firstOrNull { it.equals("index.html", ignoreCase = true) }?.let { return it }
        paths.firstOrNull { it.equals("index.htm", ignoreCase = true) }?.let { return it }
        paths.firstOrNull { it.lowercase().endsWith("/index.html") }?.let { return it }
        paths.firstOrNull { it.lowercase().endsWith(".html") || it.lowercase().endsWith(".htm") }?.let { return it }
        return "index.html"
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
        // 1. User-selected custom logo (OOM-safe sampled decode)
        config.customLogoUri?.let { uri ->
            decodeSampledBitmap { opts ->
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }?.let { return it }
        }
        // 2. Extracted logo from ZIP/HTML (OOM-safe sampled decode)
        config.extractedLogoPath?.let { path ->
            val f = File(path)
            if (f.exists()) {
                decodeSampledBitmap { opts ->
                    BitmapFactory.decodeFile(f.absolutePath, opts)
                }?.let { return it }
            }
        }
        // 3. Crisp generated monogram icon fallback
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

        // Center-crop scale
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
