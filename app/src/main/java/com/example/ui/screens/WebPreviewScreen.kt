package com.example.ui.screens

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.BuildConfig
import com.example.ui.components.StudioCard
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder
import java.util.Locale

private const val PREVIEW_VIRTUAL_HOST = "appassets.androidplatform.net"
private const val PREVIEW_VIRTUAL_ORIGIN = "https://$PREVIEW_VIRTUAL_HOST/"
private val UNBUILT_TSX_REGEX = Regex(
    """src\s*=\s*["'][^"']*\.(?:tsx?|jsx)(?:\?[^"']*)?["']""",
    RegexOption.IGNORE_CASE
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebPreviewScreen(
    uiState: BuilderUiState,
    onNavigateBack: () -> Unit,
    onOpenConfig: () -> Unit
) {
    val project = uiState.inspectedProject
    val entryPath = project?.previewEntryPath
    val entryFile = remember(entryPath) { entryPath?.let { File(it) } }
    val rootDir = remember(project?.previewDirPath, entryFile) {
        project?.previewDirPath?.let { File(it) }?.takeIf { it.exists() && it.isDirectory }
            ?: entryFile?.parentFile
    }
    val entryName = remember(entryFile, rootDir) {
        if (entryFile != null && rootDir != null) {
            val rootPrefix = runCatching { rootDir.canonicalPath + File.separator }.getOrDefault(rootDir.absolutePath + File.separator)
            val canonical = runCatching { entryFile.canonicalPath }.getOrDefault(entryFile.absolutePath)
            if (canonical.startsWith(rootPrefix)) {
                canonical.removePrefix(rootPrefix).replace('\\', '/')
            } else {
                entryFile.name
            }
        } else {
            entryFile?.name ?: "index.html"
        }
    }

    // Detect unbuilt React/Vite/TypeScript/CRA source ZIPs (cannot execute directly in WebView)
    val unbuiltSourceRef = remember(entryFile) {
        if (entryFile != null && entryFile.exists() && entryFile.length() <= 256 * 1024) {
            val html = runCatching { entryFile.readText(Charsets.UTF_8) }.getOrDefault("")
            UNBUILT_TSX_REGEX.find(html)?.value
                ?: if (html.contains("%PUBLIC_URL%")) "%PUBLIC_URL% (unbuilt Create React App)" else null
        } else null
    }

    // Build a case-insensitive relative-path index for Windows-packaged ZIPs
    val assetIndex = remember(rootDir) {
        val map = HashMap<String, File>()
        if (rootDir != null && rootDir.exists() && rootDir.isDirectory) {
            val rootPrefix = runCatching { rootDir.canonicalPath + File.separator }.getOrNull()
            if (rootPrefix != null) {
                rootDir.walkTopDown().maxDepth(12).forEach { f ->
                    if (f.isFile) {
                        val rel = runCatching { f.canonicalPath.removePrefix(rootPrefix).replace('\\', '/') }.getOrNull()
                        if (!rel.isNullOrBlank()) {
                            map[rel.lowercase(Locale.US)] = f
                        }
                    }
                }
            }
        }
        map
    }

    val config = uiState.projectConfig
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var consoleError by remember { mutableStateOf<String?>(null) }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onNavigateBack()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                config.appName.ifBlank { "Live Preview" },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "$entryName • ${assetIndex.size} files",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                consoleError = null
                                webViewRef?.reload()
                            }
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Reload Preview")
                        }
                        IconButton(onClick = onOpenConfig) {
                            Icon(Icons.Filled.Build, contentDescription = "Configure Build")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    ) { paddingValues ->
        when {
            entryFile == null || rootDir == null || !entryFile.exists() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No HTML entry file available to preview.")
                }
            }

            unbuiltSourceRef != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    StudioCard(borderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(44.dp)
                            )
                            Text(
                                text = "Unbuilt React / TypeScript ZIP",
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "This project's $entryName loads raw TypeScript/JSX ($unbuiltSourceRef) with no compiled dist/ folder inside. Android WebView & browsers cannot run unbuilt .tsx/.ts files directly—that's why it showed a white screen.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = "Fix: Build the web app first (npm run build) and upload the dist/ folder ZIP, or export a single-file HTML version.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Button(onClick = onNavigateBack, shape = RoundedCornerShape(12.dp)) {
                                Text("Back to Studio")
                            }
                        }
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                ) {
                    AnimatedVisibility(visible = consoleError != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = consoleError.orEmpty(),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMono),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { consoleError = null },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "Dismiss error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }

                    key(entryFile.absolutePath, assetIndex.size) {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            factory = { ctx ->
                                if (BuildConfig.DEBUG) {
                                    WebView.setWebContentsDebuggingEnabled(true)
                                }
                                WebView(ctx).apply {
                                    // Keep default layer type (LAYER_TYPE_NONE) so ColorOS/Realme/MediaTek
                                    // GPUs never render a blank white surface inside Compose AndroidView.
                                    setBackgroundColor(Color.WHITE)

                                    @SuppressLint("SetJavaScriptEnabled")
                                    @Suppress("DEPRECATION")
                                    settings.apply {
                                        javaScriptEnabled = config.enableJavaScript
                                        domStorageEnabled = config.enableDomStorage
                                        databaseEnabled = true
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        setSupportZoom(config.enableZoom)
                                        builtInZoomControls = config.enableZoom
                                        displayZoomControls = false
                                        allowFileAccess = true
                                        allowContentAccess = true
                                        allowFileAccessFromFileURLs = true
                                        allowUniversalAccessFromFileURLs = true
                                        javaScriptCanOpenWindowsAutomatically = true
                                        mediaPlaybackRequiresUserGesture = false
                                        cacheMode = WebSettings.LOAD_NO_CACHE
                                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): WebResourceResponse? {
                                            val req = request ?: return null
                                            val uri = req.url ?: return null
                                            if (uri.host.equals(PREVIEW_VIRTUAL_HOST, ignoreCase = true)) {
                                                if (req.method.equals("OPTIONS", ignoreCase = true)) {
                                                    return corsPreflightResponse()
                                                }
                                                return serveLocalFile(rootDir, entryName, assetIndex, uri) { missing ->
                                                    view?.post { consoleError = "Missing file: $missing" }
                                                }
                                            }
                                            return super.shouldInterceptRequest(view, request)
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?
                                        ) {
                                            if (request?.isForMainFrame == true) {
                                                val msg = error?.description?.toString() ?: "Page failed to load"
                                                view?.post { consoleError = msg }
                                            }
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            view?.postDelayed({
                                                if (consoleError == null) {
                                                    view.evaluateJavascript(
                                                        "(function(){var b=document.body;if(!b)return 'NO_BODY';if(b.children.length===0&&(b.innerText||'').trim().length===0)return 'EMPTY';return 'OK';})()"
                                                    ) { result ->
                                                        if (result == "\"EMPTY\"" && consoleError == null) {
                                                            consoleError = "Page loaded with an empty screen. Check if JS/CSS files exist in the ZIP."
                                                        }
                                                    }
                                                }
                                            }, 1500L)
                                        }
                                    }

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            loadProgress = newProgress
                                        }

                                        override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                            if (cm != null) {
                                                Log.d("WebPreview", "[${cm.messageLevel()}] ${cm.message()} (${cm.sourceId()}:${cm.lineNumber()})")
                                                if (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                                    val shortSrc = cm.sourceId()?.substringAfterLast('/').orEmpty()
                                                    val detail = if (shortSrc.isNotBlank()) {
                                                        "${cm.message()} ($shortSrc:${cm.lineNumber()})"
                                                    } else {
                                                        cm.message()
                                                    }
                                                    post { consoleError = detail }
                                                }
                                            }
                                            return true
                                        }

                                        override fun onJsAlert(
                                            view: WebView?,
                                            url: String?,
                                            message: String?,
                                            result: JsResult?
                                        ): Boolean {
                                            AlertDialog.Builder(ctx)
                                                .setMessage(message.orEmpty())
                                                .setPositiveButton(android.R.string.ok) { _, _ -> result?.confirm() }
                                                .setOnCancelListener { result?.cancel() }
                                                .show()
                                            return true
                                        }

                                        override fun onJsConfirm(
                                            view: WebView?,
                                            url: String?,
                                            message: String?,
                                            result: JsResult?
                                        ): Boolean {
                                            AlertDialog.Builder(ctx)
                                                .setMessage(message.orEmpty())
                                                .setPositiveButton(android.R.string.ok) { _, _ -> result?.confirm() }
                                                .setNegativeButton(android.R.string.cancel) { _, _ -> result?.cancel() }
                                                .setOnCancelListener { result?.cancel() }
                                                .show()
                                            return true
                                        }
                                    }

                                    val startUrl = PREVIEW_VIRTUAL_ORIGIN + encodePathSegments(entryName)
                                    Log.d("WebPreview", "Loading $startUrl from ${rootDir.absolutePath} (${assetIndex.size} files)")
                                    loadUrl(startUrl)
                                    webViewRef = this
                                }
                            },
                            onRelease = { wv ->
                                wv.stopLoading()
                                wv.destroy()
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun corsHeaders(): Map<String, String> = mapOf(
    "Access-Control-Allow-Origin" to "*",
    "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
    "Access-Control-Allow-Headers" to "*",
    "Cache-Control" to "no-cache"
)

private fun corsPreflightResponse(): WebResourceResponse {
    return WebResourceResponse("text/plain", "UTF-8", 200, "OK", corsHeaders(), ByteArrayInputStream(ByteArray(0)))
}

private fun serveLocalFile(
    rootDir: File,
    entryName: String,
    assetIndex: Map<String, File>,
    uri: Uri,
    onMissing: (String) -> Unit
): WebResourceResponse? {
    val rawPath = try {
        URLDecoder.decode(uri.path.orEmpty(), "UTF-8")
    } catch (_: Exception) {
        uri.path.orEmpty()
    }
    var rel = rawPath.replace('\\', '/').trimStart('/')
    while (rel.startsWith("./")) rel = rel.removePrefix("./")
    if (rel.contains("..")) return null
    if (rel.isEmpty()) rel = entryName

    val rootPrefix = runCatching { rootDir.canonicalPath + File.separator }.getOrNull() ?: return null

    fun resolveCandidate(path: String): File? {
        val direct = File(rootDir, path)
        if (direct.exists() && direct.isFile) return direct
        // Case-insensitive lookup for Windows-created ZIPs
        assetIndex[path.lowercase(Locale.US)]?.let { if (it.exists() && it.isFile) return it }
        return null
    }

    var target = resolveCandidate(rel)

    // Subpath fallback: if HTML used a GitHub Pages base path like /tap-arrows/assets/app.js
    // or /org/repo/assets/app.js, progressively strip leading segments (up to 3) and retry.
    if (target == null && rel.contains('/')) {
        var stripped = rel
        var attempts = 0
        while (target == null && stripped.contains('/') && attempts < 3) {
            stripped = stripped.substringAfter('/')
            if (stripped.isNotBlank()) {
                target = resolveCandidate(stripped)
            }
            attempts++
        }
    }

    if (target == null) {
        if (!hasFileExtension(rel)) {
            target = resolveCandidate("$rel/index.html") ?: resolveCandidate(entryName)
        }
    }

    if (target == null || !target.exists() || !target.isFile) {
        if (!rel.equals("favicon.ico", ignoreCase = true)) {
            onMissing(rel)
        }
        return WebResourceResponse(
            "text/plain",
            "UTF-8",
            404,
            "Not Found",
            corsHeaders(),
            ByteArrayInputStream(ByteArray(0))
        )
    }
    val safeCanonical = runCatching { target.canonicalPath }.getOrNull() ?: return null
    if (!safeCanonical.startsWith(rootPrefix)) return null

    val mime = guessWebMimeType(target.name)
    val encoding = if (isTextWebMime(mime)) "UTF-8" else null
    return WebResourceResponse(mime, encoding, 200, "OK", corsHeaders(), FileInputStream(target))
}

private fun encodePathSegments(path: String): String {
    return path.split('/').joinToString("/") { Uri.encode(it) }
}

private fun hasFileExtension(path: String): Boolean {
    val lastSlash = path.lastIndexOf('/')
    val lastDot = path.lastIndexOf('.')
    return lastDot > lastSlash
}

private fun isTextWebMime(mime: String): Boolean {
    return mime.startsWith("text/") ||
        mime == "application/javascript" ||
        mime == "application/json" ||
        mime == "application/xml" ||
        mime == "application/xhtml+xml" ||
        mime == "application/manifest+json" ||
        mime == "image/svg+xml"
}

private fun guessWebMimeType(fileName: String): String {
    return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
        "html", "htm" -> "text/html"
        "xhtml" -> "application/xhtml+xml"
        "js", "mjs", "cjs" -> "application/javascript"
        "css" -> "text/css"
        "json", "map" -> "application/json"
        "webmanifest" -> "application/manifest+json"
        "xml" -> "application/xml"
        "txt", "glsl", "vert", "frag", "obj", "csv" -> "text/plain"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "bmp" -> "image/bmp"
        "ico" -> "image/x-icon"
        "avif" -> "image/avif"
        "wasm" -> "application/wasm"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "ogg", "oga" -> "audio/ogg"
        "m4a", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "glb" -> "model/gltf-binary"
        "gltf" -> "model/gltf+json"
        else -> "application/octet-stream"
    }
}
