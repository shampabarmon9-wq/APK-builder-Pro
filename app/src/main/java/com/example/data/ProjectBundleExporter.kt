package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object ProjectBundleExporter {

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun uploadToBuildServer(
        context: Context,
        serverUrl: String,
        project: InspectedProject,
        config: ProjectConfig,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val cleanUrl = serverUrl.trim().trimEnd('/')
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return@withContext Result.failure(
                IllegalArgumentException("Enter a valid Build Server URL starting with http:// or https://")
            )
        }

        try {
            onProgress(0.12f, "Preparing project archive...")
            val payloadFile = preparePayloadFile(context, project, config)
                ?: return@withContext Result.failure(
                    IllegalStateException("Could not prepare project file for upload.")
                )

            onLog("> Payload prepared: ${payloadFile.name} (${ApkShareHelper.formatFileSize(payloadFile.length())})")
            onLog("> Connecting to build server: $cleanUrl/build")
            onProgress(0.28f, "Uploading project to remote compiler...")

            val multipartBuilder = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("appName", config.appName.trim())
                .addFormDataPart("packageName", config.packageName.trim())
                .addFormDataPart("versionName", config.versionName.trim().ifBlank { "1.0.0" })
                .addFormDataPart("versionCode", config.versionCode.trim().ifBlank { "1" })
                .addFormDataPart("isWebViewWrap", config.isWebViewWrap.toString())
                .addFormDataPart("enableJavaScript", config.enableJavaScript.toString())
                .addFormDataPart("enableDomStorage", config.enableDomStorage.toString())
                .addFormDataPart("fullScreen", config.fullScreen.toString())
                .addFormDataPart(
                    "project",
                    payloadFile.name,
                    payloadFile.asRequestBody("application/zip".toMediaType())
                )

            project.linkedRepo?.let { repo ->
                multipartBuilder.addFormDataPart("githubRepo", repo.fullName)
                multipartBuilder.addFormDataPart("githubBranch", repo.defaultBranch)
            }

            prepareLogoPng(context, config)?.let { logoFile ->
                multipartBuilder.addFormDataPart(
                    "logo",
                    "app_logo.png",
                    logoFile.asRequestBody("image/png".toMediaType())
                )
            }

            val req = Request.Builder()
                .url("$cleanUrl/build")
                .post(multipartBuilder.build())
                .build()

            onProgress(0.52f, "Compiling & signing APK on server...")
            onLog("> Waiting for remote Gradle build & apksigner response...")

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val bodyText = resp.body?.string().orEmpty().take(300)
                    return@withContext Result.failure(
                        Exception("Build server returned HTTP ${resp.code}: $bodyText")
                    )
                }

                onProgress(0.84f, "Downloading compiled APK...")
                val safeName = config.appName.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    .ifBlank { "app" }
                val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
                val outApk = File(apksDir, "${safeName}-release.apk")
                resp.body?.byteStream()?.use { input ->
                    FileOutputStream(outApk).use { output ->
                        input.copyTo(output)
                    }
                }

                onProgress(0.95f, "Verifying APK signature & manifest...")
                val check = ApkShareHelper.verifyApkFile(context, outApk)
                if (!check.isValidApk) {
                    onLog("> ERROR: Server returned invalid APK: ${check.errorMessage}")
                    return@withContext Result.failure(
                        Exception("Invalid APK received from server: ${check.errorMessage}")
                    )
                }

                onProgress(1f, "Signed APK verified & ready!")
                onLog("> Verified package: ${check.parsedPackageName} v${check.parsedVersionName}")
                Result.success(outApk)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun buildProjectFilesMap(
        context: Context,
        project: InspectedProject,
        config: ProjectConfig,
        extraWebFiles: Map<String, ByteArray>? = null,
        onLog: (String) -> Unit
    ): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        val files = LinkedHashMap<String, ByteArray>()
        val pkg = config.packageName.trim().ifBlank { "com.appstudio.webapp" }
        val appName = config.appName.trim().ifBlank { "My Web App" }
        val versionName = config.versionName.trim().ifBlank { "1.0.0" }
        val versionCode = config.versionCode.trim().toIntOrNull() ?: 1

        // Case 1: Native Android Gradle ZIP — extract all real source files & inject build workflow
        if (project.sourceType == ProjectSourceType.ZIP_ANDROID && project.sourceUri != null && !config.isWebViewWrap) {
            onLog("> Unpacking Android Gradle project from ${project.sourceName}...")
            val rawMap = LinkedHashMap<String, ByteArray>()
            context.contentResolver.openInputStream(project.sourceUri)?.use { input ->
                java.util.zip.ZipInputStream(input.buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val path = entry.name.replace('\\', '/').trimStart('/')
                        if (!entry.isDirectory && path.isNotEmpty() && !path.contains("..") &&
                            !path.startsWith("__MACOSX/") && !path.contains("/build/") &&
                            !path.startsWith("build/") && !path.startsWith(".gradle/")
                        ) {
                            val bytes = zis.readBytes()
                            rawMap[path] = bytes
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            // Strip common single top-level wrapper folder (e.g. "MyApp-main/")
            val topDirs = rawMap.keys.mapNotNull {
                val idx = it.indexOf('/')
                if (idx > 0) it.substring(0, idx + 1) else null
            }.toSet()
            val stripPrefix = if (topDirs.size == 1 && rawMap.keys.all { it.startsWith(topDirs.first()) }) {
                topDirs.first()
            } else ""

            rawMap.forEach { (k, v) ->
                val rel = if (stripPrefix.isNotEmpty()) k.removePrefix(stripPrefix) else k
                files[rel] = v
            }
            onLog("> Prepared ${files.size} project file(s) from Android ZIP")

            // If user picked a custom logo, replace launcher PNGs
            val customLogoPng = if (config.customLogoUri != null) prepareLogoPngBytes(context, config) else null
            if (customLogoPng != null) {
                addLauncherMipmaps(files, customLogoPng)
                onLog("> Applied custom App Logo into launcher mipmap folders")
            }

            // Always ensure bulletproof GitHub Actions workflow exists
            files[".github/workflows/build-apk.yml"] = ANDROID_PROJECT_GITHUB_WORKFLOW.toByteArray(Charsets.UTF_8)
            onLog("> Injected automatic Debug APK GitHub Actions workflow")
            return@withContext files
        }

        // Case 2: HTML / Web ZIP / Web GitHub Repo — wrap into complete real Android WebView Gradle project
        val pkgPath = pkg.replace('.', '/')
        fun addText(path: String, content: String) {
            files[path] = content.toByteArray(Charsets.UTF_8)
        }

        addText("settings.gradle.kts", buildSettingsGradle(appName))
        addText("build.gradle.kts", buildRootGradle())
        addText("gradle.properties", "org.gradle.jvmargs=-Xmx2048m\nandroid.useAndroidX=true\n")
        addText("app/build.gradle.kts", buildAppGradle(pkg, versionCode, versionName))
        addText("app/src/main/AndroidManifest.xml", buildManifestXml(config.fullScreen))
        addText("app/src/main/res/values/strings.xml", "<resources>\n    <string name=\"app_name\">${escapeXml(appName)}</string>\n</resources>\n")
        addText("app/src/main/res/values/themes.xml", "<resources>\n    <style name=\"Theme.WebApp\" parent=\"android:Theme.Material.Light.NoActionBar\" />\n</resources>\n")
        addText("app/src/main/java/$pkgPath/MainActivity.kt", buildWebViewMainActivity(pkg, config))
        addText(".github/workflows/build-apk.yml", GITHUB_ACTIONS_WORKFLOW)
        addText("README.md", buildReadme(appName, pkg, versionName))

        // Always embed valid PNG launcher icons (custom/extracted logo, OR crisp generated initial icon)
        val logoPng = prepareLogoPngBytes(context, config) ?: generateFallbackLogoPng(appName)
        addLauncherMipmaps(files, logoPng)
        onLog(if (config.activeLogoModel != null) "> Embedded custom/extracted App Logo" else "> Generated default App Logo icon")

        // Pack actual web assets into app/src/main/assets/www/
        if (!extraWebFiles.isNullOrEmpty()) {
            extraWebFiles.forEach { (rel, bytes) ->
                files["app/src/main/assets/www/${rel.trimStart('/')}"] = bytes
            }
            onLog("> Bundled ${extraWebFiles.size} web file(s) from repository into assets/www/")
        } else {
            val previewDir = project.previewDirPath?.let { File(it) }
            if (previewDir != null && previewDir.exists()) {
                var addedCount = 0
                previewDir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(previewDir).path.replace('\\', '/')
                    files["app/src/main/assets/www/$rel"] = f.readBytes()
                    addedCount++
                }
                onLog("> Bundled $addedCount HTML/CSS/JS asset file(s) into assets/www/")
            } else {
                addText(
                    "app/src/main/assets/www/index.html",
                    "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>${escapeXml(appName)}</title></head><body style='font-family:sans-serif;text-align:center;padding:48px'><h1>${escapeXml(appName)}</h1><p>Built with APK Builder Pro</p></body></html>"
                )
            }
        }
        files
    }

    private fun addLauncherMipmaps(files: MutableMap<String, ByteArray>, logoPng: ByteArray) {
        val bmp = BitmapFactory.decodeByteArray(logoPng, 0, logoPng.size) ?: return
        val densities = listOf(
            "mdpi" to 48,
            "hdpi" to 72,
            "xhdpi" to 96,
            "xxhdpi" to 144,
            "xxxhdpi" to 192
        )
        for ((dir, px) in densities) {
            val scaled = Bitmap.createScaledBitmap(bmp, px, px, true)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
            val pngBytes = baos.toByteArray()
            files["app/src/main/res/mipmap-$dir/ic_launcher.png"] = pngBytes
            files["app/src/main/res/mipmap-$dir/ic_launcher_round.png"] = pngBytes
        }
    }

    private fun generateFallbackLogoPng(appName: String): ByteArray {
        val size = 512
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, size.toFloat(), size.toFloat(),
            android.graphics.Color.parseColor("#10B981"),
            android.graphics.Color.parseColor("#6366F1"),
            android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(0f, 0f, size.toFloat(), size.toFloat(), 112f, 112f, paint)
        paint.shader = null
        paint.color = android.graphics.Color.WHITE
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.textSize = 240f
        paint.isFakeBoldText = true
        val letter = appName.trim().firstOrNull()?.uppercase() ?: "A"
        val yPos = size / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(letter, size / 2f, yPos, paint)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    suspend fun exportAndroidStudioBundle(
        context: Context,
        project: InspectedProject,
        config: ProjectConfig,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val appName = config.appName.trim().ifBlank { "My_App" }
            val safeFileBase = appName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "android_project" }
            onProgress(0.20f, "Generating Gradle project files...")
            val files = buildProjectFilesMap(context, project, config, onLog = onLog)

            onProgress(0.70f, "Compressing project bundle...")
            val bundlesDir = File(context.cacheDir, "bundles").apply { mkdirs() }
            val outZip = File(bundlesDir, "${safeFileBase}-AndroidStudio.zip")
            ZipOutputStream(FileOutputStream(outZip).buffered()).use { zos ->
                files.forEach { (path, bytes) ->
                    zos.putNextEntry(ZipEntry(path))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }

            onProgress(1f, "Source project ZIP ready!")
            onLog("> Generated ${outZip.name} (${ApkShareHelper.formatFileSize(outZip.length())})")
            Result.success(outZip)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun preparePayloadFile(
        context: Context,
        project: InspectedProject,
        config: ProjectConfig
    ): File? {
        if (project.sourceType == ProjectSourceType.HTML_FILE || project.sourceType == ProjectSourceType.ZIP_WEB) {
            val out = File(context.cacheDir, "upload_payload.zip")
            val previewDir = project.previewDirPath?.let { File(it) } ?: return null
            ZipOutputStream(FileOutputStream(out).buffered()).use { zos ->
                previewDir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(previewDir).path.replace('\\', '/')
                    zos.putNextEntry(ZipEntry(rel))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            return out
        }
        val cachedZip = File(context.cacheDir, "current_project.zip")
        if (cachedZip.exists() && project.sourceUri != null) return cachedZip
        val uri: Uri = project.sourceUri ?: return null
        val out = File(context.cacheDir, "upload_payload.zip")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(out).use { output -> input.copyTo(output) }
        }
        return if (out.exists()) out else null
    }

    private fun prepareLogoPng(context: Context, config: ProjectConfig): File? {
        val bytes = prepareLogoPngBytes(context, config) ?: return null
        val f = File(context.cacheDir, "logos/upload_logo.png")
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        return f
    }

    private fun prepareLogoPngBytes(context: Context, config: ProjectConfig): ByteArray? {
        return try {
            val bmp = when {
                config.customLogoUri != null ->
                    context.contentResolver.openInputStream(config.customLogoUri)?.use {
                        BitmapFactory.decodeStream(it)
                    }
                config.extractedLogoPath != null ->
                    BitmapFactory.decodeFile(config.extractedLogoPath)
                else -> null
            } ?: return null

            val scaled = Bitmap.createScaledBitmap(bmp, 512, 512, true)
            val baos = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
            baos.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "\\'")

    private fun buildSettingsGradle(appName: String) = """
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "${appName.replace("\"", "")}"
include(":app")
""".trimIndent()

    private fun buildRootGradle() = """
plugins {
    id("com.android.application") version "8.7.3" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
""".trimIndent()

    private fun buildAppGradle(pkg: String, versionCode: Int, versionName: String) = """
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "$pkg"
    compileSdk = 35

    defaultConfig {
        applicationId = "$pkg"
        minSdk = 24
        targetSdk = 35
        versionCode = $versionCode
        versionName = "$versionName"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
""".trimIndent()

    private fun buildManifestXml(fullScreen: Boolean) = """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <application
        android:allowBackup="true"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:label="@string/app_name"
        android:usesCleartextTraffic="true"
        android:theme="@style/Theme.WebApp">
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:configChanges="orientation|screenSize|keyboardHidden">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""".trimIndent()

    private fun buildWebViewMainActivity(pkg: String, config: ProjectConfig) = """
package $pkg

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (${config.fullScreen}) {
            @Suppress("DEPRECATION")
            window.setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN
            )
        }
        webView = WebView(this).apply {
            settings.javaScriptEnabled = ${config.enableJavaScript}
            settings.domStorageEnabled = ${config.enableDomStorage}
            settings.setSupportZoom(${config.enableZoom})
            settings.builtInZoomControls = ${config.enableZoom}
            settings.displayZoomControls = false
            settings.allowFileAccess = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            loadUrl("file:///android_asset/www/index.html")
        }
        setContentView(webView)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }
}
""".trimIndent()

    private fun buildReadme(appName: String, pkg: String, version: String) = """
# $appName

Generated by APK Builder Pro.
- **Package Name:** `$pkg`
- **Version:** `$version`

## Automatic Installable APK Build on GitHub
1. Push this project to a GitHub repository (`main` or `master` branch).
2. GitHub Actions automatically builds and verifies a real signed **Debug APK**.
3. Open the **Actions** tab, select the latest run, and download the `app-debug-apk` artifact to install directly on Android!
""".trimIndent()

    val GITHUB_ACTIONS_WORKFLOW = """
name: Build Android APK

on:
  workflow_dispatch:
  push:
    branches: [ main, master ]

permissions:
  contents: read

jobs:
  build:
    name: Build & Verify Debug APK
    runs-on: ubuntu-latest
    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: 17

      - name: Configure Pre-installed Android SDK
        run: |
          SDK_DIR="${'$'}{ANDROID_HOME:-${'$'}{ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
          echo "ANDROID_HOME=${'$'}SDK_DIR" >> "${'$'}GITHUB_ENV"
          echo "ANDROID_SDK_ROOT=${'$'}SDK_DIR" >> "${'$'}GITHUB_ENV"
          mkdir -p "${'$'}SDK_DIR/licenses"
          printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n' > "${'$'}SDK_DIR/licenses/android-sdk-license"
          printf '\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "${'$'}SDK_DIR/licenses/android-sdk-preview-license"
          "${'$'}SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="${'$'}SDK_DIR" "platform-tools" "platforms;android-35" "build-tools;35.0.0" || true

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: 8.11.1

      - name: Build Signed Debug APK
        run: gradle :app:assembleDebug --stacktrace --no-daemon

      - name: Verify APK Signature & Manifest
        run: |
          APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
          BUILD_TOOLS_DIR=$(ls -d "${'$'}ANDROID_HOME/build-tools/"* | sort -V | tail -n 1)
          "${'$'}BUILD_TOOLS_DIR/apksigner" verify --verbose "${'$'}APK_PATH"
          "${'$'}BUILD_TOOLS_DIR/aapt2" dump badging "${'$'}APK_PATH" | head -n 10

      - name: Upload Installable APK Artifact
        uses: actions/upload-artifact@v4
        with:
          name: app-debug-apk
          path: app/build/outputs/apk/debug/app-debug.apk
          retention-days: 30
          if-no-files-found: error
""".trimIndent()

    val ANDROID_PROJECT_GITHUB_WORKFLOW = """
name: Build Android APK

on:
  workflow_dispatch:
  push:
    branches: [ main, master ]

permissions:
  contents: read

jobs:
  build:
    name: Build & Verify Debug APK
    runs-on: ubuntu-latest
    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: 17

      - name: Configure Pre-installed Android SDK
        run: |
          SDK_DIR="${'$'}{ANDROID_HOME:-${'$'}{ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
          echo "ANDROID_HOME=${'$'}SDK_DIR" >> "${'$'}GITHUB_ENV"
          echo "ANDROID_SDK_ROOT=${'$'}SDK_DIR" >> "${'$'}GITHUB_ENV"
          mkdir -p "${'$'}SDK_DIR/licenses"
          printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n' > "${'$'}SDK_DIR/licenses/android-sdk-license"
          printf '\n84831b9409646a918e30573bab4c9c91346d8abd\n' > "${'$'}SDK_DIR/licenses/android-sdk-preview-license"
          "${'$'}SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="${'$'}SDK_DIR" "platform-tools" "platforms;android-36.1" "build-tools;36.0.0" || \
            "${'$'}SDK_DIR/cmdline-tools/latest/bin/sdkmanager" --sdk_root="${'$'}SDK_DIR" "platform-tools" "platforms;android-35" "build-tools;35.0.0" || true

      - name: Restore or generate debug.keystore
        run: |
          if [ -s debug.keystore.base64 ]; then
            base64 -d debug.keystore.base64 > debug.keystore 2>/dev/null || tr -d '\r\n ' < debug.keystore.base64 | base64 -d > debug.keystore
          fi
          if [ ! -s debug.keystore ]; then
            keytool -genkeypair -v -keystore debug.keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
          fi

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4

      - name: Build Signed Debug APK
        run: |
          if [ -f gradlew ]; then
            chmod +x gradlew
            ./gradlew :app:assembleDebug --stacktrace --no-daemon
          else
            gradle :app:assembleDebug --stacktrace --no-daemon
          fi

      - name: Verify APK Signature
        run: |
          APK_PATH=$(find app/build/outputs/apk/debug -name "*.apk" | head -n 1)
          BUILD_TOOLS_DIR=$(ls -d "${'$'}ANDROID_HOME/build-tools/"* | sort -V | tail -n 1)
          "${'$'}BUILD_TOOLS_DIR/apksigner" verify --verbose "${'$'}APK_PATH"
          cp "${'$'}APK_PATH" "app-debug.apk"

      - name: Upload Installable APK Artifact
        uses: actions/upload-artifact@v4
        with:
          name: app-debug-apk
          path: app-debug.apk
          retention-days: 30
          if-no-files-found: error
""".trimIndent()
}
