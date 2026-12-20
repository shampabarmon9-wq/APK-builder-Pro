package com.example.builder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Cleans junk/non-game files out of uploaded ZIP projects and compiles unbuilt
 * React / TypeScript / JSX / Vite / Capacitor source ZIPs directly on-device so
 * BOTH Live Preview and built standalone APKs run smoothly with zero PC/server.
 */
object OnDeviceWebBundler {

    private const val RUNTIME_ASSET_DIR = "web_runtime"
    private const val RUNTIME_OUT_PREFIX = "__apkstudio_rt__/"

    private val UNBUILT_SCRIPT_REGEX = Regex(
        """<script\b[^>]*\bsrc\s*=\s*["']([^"']*\.(?:tsx?|jsx)(?:\?[^"']*)?)["'][^>]*>\s*</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val UNBUILT_MODULE_SCRIPT_REGEX = Regex(
        """src\s*=\s*["']([^"']*\.(?:tsx?|jsx)(?:\?[^"']*)?)["']""",
        RegexOption.IGNORE_CASE
    )
    private val IMPORT_FROM_REGEX = Regex(
        """(?:import|export)\s+(?!type\s)(?:[\s\S]*?\s+from\s+)?["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val REQUIRE_REGEX = Regex("""\brequire\s*\(\s*["']([^"']+)["']\s*\)""")
    private val TAILWIND_REGEX = Regex("""@tailwind\s+|@import\s+["']tailwindcss""", RegexOption.IGNORE_CASE)

    data class CleanAndBundleResult(
        val files: Map<String, ByteArray>,
        val entryFile: String,
        val removedJunkCount: Int,
        val compiledReactTs: Boolean,
        val externalPackages: List<String>
    )

    fun isUnbuiltSourceHtml(html: String): Boolean {
        return UNBUILT_MODULE_SCRIPT_REGEX.containsMatchIn(html) || html.contains("%PUBLIC_URL%")
    }

    fun isUnbuiltSourceHtml(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty() || bytes.size > 256 * 1024) return false
        return isUnbuiltSourceHtml(bytes.toString(Charsets.UTF_8))
    }

    /**
     * Identifies extra/junk files that are NOT needed by a web/game runtime.
     */
    fun isJunkForWebBundle(relPath: String, stripNativeWrappers: Boolean): Boolean {
        val l = relPath.replace('\\', '/').trimStart('/').lowercase(Locale.US)
        if (l.isBlank()) return true
        // OS / VCS / IDE / build caches
        if (l.startsWith("__macosx/") || l.contains("/__macosx/")) return true
        if (l.startsWith(".git/") || l.contains("/.git/")) return true
        if (l.startsWith(".github/") || l.contains("/.github/")) return true
        if (l.startsWith(".vscode/") || l.contains("/.vscode/")) return true
        if (l.startsWith(".idea/") || l.contains("/.idea/")) return true
        if (l.startsWith("node_modules/") || l.contains("/node_modules/")) return true
        if (l.endsWith(".ds_store") || l.endsWith("thumbs.db")) return true
        if (l.endsWith(".log") || l.endsWith(".tmp") || l.endsWith(".bak")) return true
        if (l.endsWith(".d.ts")) return true
        if (l.endsWith(".md") && !l.contains("/assets/")) return true
        if (l == "package-lock.json" || l == "yarn.lock" || l == "pnpm-lock.yaml") return true
        if (l == ".gitignore" || l == ".editorconfig" || l == ".prettierrc" || l == ".eslintrc" ||
            l.startsWith(".eslintrc.") || l.startsWith("eslint.config.") ||
            l.startsWith("prettier.config.") || l.startsWith(".env")
        ) return true

        if (stripNativeWrappers) {
            if (l.startsWith("android/") || l.startsWith("ios/") || l.startsWith("gradle/") ||
                l.startsWith("electron/") || l.startsWith("tauri/") ||
                l.endsWith(".kt") || l.endsWith(".java") ||
                l.endsWith(".gradle") || l.endsWith(".gradle.kts") ||
                l.endsWith(".jks") || l.endsWith(".keystore") || l.endsWith(".jar") ||
                l == "gradlew" || l == "gradlew.bat" ||
                l.startsWith("capacitor.config.") || l.startsWith("tsconfig") ||
                l.startsWith("vite.config.") || l.startsWith("postcss.config.") ||
                l.startsWith("tailwind.config.") || l.startsWith("vitest.config.") ||
                l.startsWith("jest.config.") || l == "dockerfile"
            ) return true
        }
        return false
    }

    /**
     * Cleans junk files from an extracted web project map AND, if the entry HTML is an
     * unbuilt React/TypeScript/JSX/Vite project, wires up the offline Babel + React 18
     * runtime so it executes directly in Android WebView (Preview & APK).
     */
    fun prepareWebBundle(
        context: Context,
        rawFiles: Map<String, ByteArray>,
        entryFile: String
    ): CleanAndBundleResult {
        val entryBytes = rawFiles[entryFile]
        val entryHtml = entryBytes?.toString(Charsets.UTF_8).orEmpty()
        val needsTranspile = UNBUILT_MODULE_SCRIPT_REGEX.containsMatchIn(entryHtml)
        val isCraTemplate = entryHtml.contains("%PUBLIC_URL%")

        // Check whether project is a web/hybrid project so we can safely strip native wrapper junk
        val hasWebSources = needsTranspile || isCraTemplate || rawFiles.keys.any {
            val l = it.lowercase(Locale.US)
            l.startsWith("src/") && (l.endsWith(".ts") || l.endsWith(".tsx") || l.endsWith(".jsx") || l.endsWith(".js"))
        }

        // Parse package.json dependencies before cleaning if present
        val pkgDeps = parsePackageDeps(rawFiles["package.json"] ?: rawFiles.entries.firstOrNull {
            it.key.equals("package.json", ignoreCase = true)
        }?.value)

        // 1. Clean extra/junk files
        val cleaned = LinkedHashMap<String, ByteArray>()
        var removedCount = 0
        for ((path, bytes) in rawFiles) {
            val norm = path.replace('\\', '/').trimStart('/')
            if (isJunkForWebBundle(norm, stripNativeWrappers = hasWebSources || needsTranspile || isCraTemplate)) {
                removedCount++
                continue
            }
            if (norm.equals("package.json", ignoreCase = true) && (needsTranspile || isCraTemplate)) {
                removedCount++
                continue
            }
            cleaned[norm] = bytes
        }

        // Copy public/* files to root (like Vite does), without overwriting existing root files
        val publicEntries = cleaned.filterKeys { it.startsWith("public/", ignoreCase = true) }
        for ((pubPath, bytes) in publicEntries) {
            val rootAlias = pubPath.substring("public/".length)
            if (rootAlias.isNotBlank() && !cleaned.containsKey(rootAlias)) {
                cleaned[rootAlias] = bytes
            }
        }

        if (!needsTranspile && !isCraTemplate) {
            return CleanAndBundleResult(
                files = cleaned,
                entryFile = entryFile,
                removedJunkCount = removedCount,
                compiledReactTs = false,
                externalPackages = emptyList()
            )
        }

        // 2. Gather source modules (.ts/.tsx/.js/.jsx/.mjs/.cjs/.css/.json) & static asset list
        val sourcesJson = JSONObject()
        val assetsJson = JSONArray()
        val outFiles = LinkedHashMap<String, ByteArray>()
        var usesTailwind = pkgDeps.containsKey("tailwindcss")
        val detectedExternalImports = LinkedHashSet<String>()

        for ((path, bytes) in cleaned) {
            val l = path.lowercase(Locale.US)
            val isSourceText = l.endsWith(".ts") || l.endsWith(".tsx") ||
                l.endsWith(".jsx") || l.endsWith(".js") || l.endsWith(".mjs") ||
                l.endsWith(".cjs") || l.endsWith(".css") || l.endsWith(".scss") ||
                l.endsWith(".json")
            if (isSourceText && bytes.size <= 1024 * 1024) {
                val text = bytes.toString(Charsets.UTF_8)
                sourcesJson.put("/$path", text)
                if (l.endsWith(".css") || l.endsWith(".scss")) {
                    if (TAILWIND_REGEX.containsMatchIn(text)) usesTailwind = true
                } else if (!l.endsWith(".json")) {
                    extractBareImports(text, detectedExternalImports)
                }
            }
            // Keep static assets (images, audio, fonts, html, css, wasm, json, etc.)
            if (!l.endsWith(".ts") && !l.endsWith(".tsx") && !l.endsWith(".jsx")) {
                outFiles[path] = bytes
                if (!l.endsWith(".html") && !l.endsWith(".htm") && !l.endsWith(".xhtml")) {
                    assetsJson.put("/$path")
                }
            }
        }

        // 3. Determine entry script path inside /src/...
        val rawScriptSrc = UNBUILT_SCRIPT_REGEX.find(entryHtml)?.groupValues?.get(1)
            ?: UNBUILT_MODULE_SCRIPT_REGEX.find(entryHtml)?.groupValues?.get(1)
            ?: findFallbackEntry(cleaned.keys)
        val normalizedEntry = rawScriptSrc
            ?.substringBefore('?')
            ?.replace('\\', '/')
            ?.let { if (it.startsWith("/")) it else "/${it.removePrefix("./")}" }
            ?: "/src/main.tsx"

        // 4. Build external deps map (versions from package.json)
        val depsJson = JSONObject()
        for ((k, v) in pkgDeps) {
            depsJson.put(k, v)
        }
        val extArray = JSONArray()
        for (spec in detectedExternalImports) {
            extArray.put(spec)
        }

        // 5. Write __apkstudio_sources__.js
        val sourcesJs = buildString {
            append("window.__APKSTUDIO_ENTRY__ = ")
            append(JSONObject.quote(normalizedEntry))
            append(";\nwindow.__APKSTUDIO_DEPS__ = ")
            append(depsJson.toString())
            append(";\nwindow.__APKSTUDIO_EXTERNAL_IMPORTS__ = ")
            append(extArray.toString())
            append(";\nwindow.__APKSTUDIO_ASSETS__ = ")
            append(assetsJson.toString())
            append(";\nwindow.__APKSTUDIO_SOURCES__ = ")
            append(sourcesJson.toString())
            append(";\n")
        }
        outFiles["__apkstudio_sources__.js"] = sourcesJs.toByteArray(Charsets.UTF_8)

        // 6. Embed offline runtime assets (React 18 + ReactDOM 18 + Babel Standalone + boot.js)
        val runtimeNames = listOf(
            "react.production.min.js",
            "react-dom.production.min.js",
            "babel.min.js",
            "boot.js"
        )
        for (name in runtimeNames) {
            val bytes = context.assets.open("$RUNTIME_ASSET_DIR/$name").use { it.readBytes() }
            outFiles[RUNTIME_OUT_PREFIX + name] = bytes
        }

        // 7. Patch index.html to remove raw .tsx/.ts/.jsx script tag and boot offline runtime
        var patchedHtml = entryHtml.replace("%PUBLIC_URL%", "")
        patchedHtml = UNBUILT_SCRIPT_REGEX.replace(patchedHtml, "")
        // Ensure a root mount element exists
        if (!patchedHtml.contains("id=\"root\"", true) && !patchedHtml.contains("id='root'", true) &&
            !patchedHtml.contains("id=\"app\"", true) && !patchedHtml.contains("id='app'", true)
        ) {
            val bodyOpen = Regex("<body[^>]*>", RegexOption.IGNORE_CASE).find(patchedHtml)
            if (bodyOpen != null) {
                patchedHtml = patchedHtml.replaceRange(bodyOpen.range, "${bodyOpen.value}\n<div id=\"root\"></div>")
            }
        }
        val tailwindTag = if (usesTailwind) {
            """<script src="https://cdn.tailwindcss.com"></script>"""
        } else ""
        val runtimeTags = buildString {
            appendLine()
            if (tailwindTag.isNotEmpty()) appendLine(tailwindTag)
            appendLine("""<script src="/__apkstudio_rt__/react.production.min.js"></script>""")
            appendLine("""<script src="/__apkstudio_rt__/react-dom.production.min.js"></script>""")
            appendLine("""<script src="/__apkstudio_rt__/babel.min.js"></script>""")
            appendLine("""<script src="/__apkstudio_sources__.js"></script>""")
            appendLine("""<script src="/__apkstudio_rt__/boot.js"></script>""")
        }
        val bodyClose = Regex("</body>", RegexOption.IGNORE_CASE).find(patchedHtml)
        patchedHtml = if (bodyClose != null) {
            patchedHtml.replaceRange(bodyClose.range, "$runtimeTags${bodyClose.value}")
        } else {
            patchedHtml + runtimeTags
        }
        outFiles[entryFile] = patchedHtml.toByteArray(Charsets.UTF_8)

        return CleanAndBundleResult(
            files = outFiles,
            entryFile = entryFile,
            removedJunkCount = removedCount,
            compiledReactTs = true,
            externalPackages = detectedExternalImports.toList()
        )
    }

    /**
     * Writes a prepared clean web bundle to disk so WebPreviewScreen can serve it immediately.
     */
    fun writeBundleToDirectory(bundle: CleanAndBundleResult, outDir: File) {
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()
        val rootPrefix = outDir.canonicalPath + File.separator
        for ((rel, bytes) in bundle.files) {
            val clean = rel.replace('\\', '/').trimStart('/')
            if (clean.isBlank() || clean.contains("..")) continue
            val target = File(outDir, clean)
            if (runCatching { target.canonicalPath.startsWith(rootPrefix) }.getOrDefault(false)) {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
        }
    }

    private fun findFallbackEntry(paths: Set<String>): String? {
        val candidates = listOf(
            "src/main.tsx", "src/main.ts", "src/main.jsx", "src/main.js",
            "src/index.tsx", "src/index.ts", "src/index.jsx", "src/index.js",
            "index.tsx", "index.ts", "main.tsx", "main.js"
        )
        return candidates.firstOrNull { c -> paths.any { it.equals(c, ignoreCase = true) } }
    }

    private fun parsePackageDeps(bytes: ByteArray?): Map<String, String> {
        if (bytes == null || bytes.isEmpty()) return emptyMap()
        return runCatching {
            val obj = JSONObject(bytes.toString(Charsets.UTF_8))
            val out = LinkedHashMap<String, String>()
            for (section in listOf("dependencies", "peerDependencies")) {
                val sec = obj.optJSONObject(section) ?: continue
                val keys = sec.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = sec.optString(k, "")
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun extractBareImports(source: String, out: MutableSet<String>) {
        // Strip single-line and block comments lightly to avoid fake matches
        val stripped = source
            .replace(Regex("""/\*[\s\S]*?\*/"""), " ")
            .replace(Regex("""(?m)^\s*//.*$"""), " ")
        for (regex in listOf(IMPORT_FROM_REGEX, REQUIRE_REGEX)) {
            regex.findAll(stripped).forEach { m ->
                val spec = m.groupValues[1].trim()
                if (spec.isNotBlank() &&
                    !spec.startsWith(".") &&
                    !spec.startsWith("/") &&
                    !spec.startsWith("@/") &&
                    !spec.startsWith("~/") &&
                    !spec.startsWith("http:") &&
                    !spec.startsWith("https:") &&
                    !spec.startsWith("data:") &&
                    !spec.startsWith("virtual:") &&
                    !spec.startsWith("@types/") &&
                    !spec.startsWith("node:")
                ) {
                    out.add(spec)
                }
            }
        }
    }
}
