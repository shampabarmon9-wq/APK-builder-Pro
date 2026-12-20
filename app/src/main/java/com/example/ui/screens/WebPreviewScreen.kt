package com.example.ui.screens

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.graphics.Color
import android.net.Uri
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JsResult
import android.webkit.WebChromeClient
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder
import java.util.Locale

private const val PREVIEW_VIRTUAL_HOST = "appassets.androidplatform.net"
private const val PREVIEW_VIRTUAL_ORIGIN = "https://$PREVIEW_VIRTUAL_HOST/"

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
            val rootPrefix = rootDir.canonicalPath + File.separator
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
                                "WebView HTTPS Sandbox",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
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
        if (entryFile == null || rootDir == null || !entryFile.exists()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentAlignment = Alignment.Center
            ) {
                Text("No HTML entry file available to preview.")
            }
        } else {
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
                            maxLines = 2,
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

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(Color.WHITE)
                            setLayerType(View.LAYER_TYPE_HARDWARE, null)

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
                                cacheMode = WebSettings.LOAD_DEFAULT
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val uri = request?.url ?: return null
                                    if (uri.host.equals(PREVIEW_VIRTUAL_HOST, ignoreCase = true)) {
                                        return serveLocalFile(rootDir, entryName, uri) { missing ->
                                            view?.post { consoleError = "Missing file: $missing" }
                                        }
                                    }
                                    return super.shouldInterceptRequest(view, request)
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

                            loadUrl(PREVIEW_VIRTUAL_ORIGIN + encodePathSegments(entryName))
                            webViewRef = this
                        }
                    },
                    onRelease = { wv ->
                        wv.destroy()
                    }
                )
            }
        }
    }
}

private fun serveLocalFile(
    rootDir: File,
    entryName: String,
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
    var target = File(rootDir, rel)
    if (!target.exists() || target.isDirectory) {
        if (!hasFileExtension(rel)) {
            val dirIndex = File(target, "index.html")
            target = if (dirIndex.exists() && dirIndex.isFile) dirIndex else File(rootDir, entryName)
        }
    }
    if (!target.exists() || !target.isFile) {
        // Ignore harmless favicon misses
        if (!rel.equals("favicon.ico", ignoreCase = true)) {
            onMissing(rel)
        }
        return null
    }
    val safeCanonical = runCatching { target.canonicalPath }.getOrNull() ?: return null
    if (!safeCanonical.startsWith(rootPrefix)) return null

    val mime = guessWebMimeType(target.name)
    val encoding = if (isTextWebMime(mime)) "UTF-8" else null
    val headers = mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
        "Access-Control-Allow-Headers" to "*",
        "Cache-Control" to "no-cache"
    )
    return WebResourceResponse(mime, encoding, 200, "OK", headers, FileInputStream(target))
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
