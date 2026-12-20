package com.example

import com.example.builder.ApkSignerV1V2
import com.example.builder.BinaryResourcePatcher
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipInputStream

class OnDeviceApkBuilderTest {

    @Test
    fun generatesValidSignedApkFromWebViewShell() {
        val shellFile = File("src/main/assets/webview_shell.apk")
        assertTrue("webview_shell.apk must exist", shellFile.exists())

        val entries = LinkedHashMap<String, ApkSignerV1V2.ZipEntryData>()
        ZipInputStream(shellFile.inputStream().buffered()).use { zis ->
            var ze = zis.nextEntry
            while (ze != null) {
                if (!ze.isDirectory) {
                    val name = ze.name
                    if (!name.startsWith("META-INF/")) {
                        entries[name] = ApkSignerV1V2.ZipEntryData(
                            name = name,
                            data = zis.readBytes(),
                            stored = name == "resources.arsc" || name.endsWith(".png")
                        )
                    }
                }
                zis.closeEntry()
                ze = zis.nextEntry
            }
        }

        val patchedManifest = BinaryResourcePatcher.patchManifestXml(
            axml = entries["AndroidManifest.xml"]!!.data,
            replacements = mapOf(
                "com.apkstudio.shell.template" to "com.botex.ffapp",
                "1.0.0" to "2.5.1"
            ),
            newVersionCode = 7
        )
        entries["AndroidManifest.xml"] = ApkSignerV1V2.ZipEntryData("AndroidManifest.xml", patchedManifest, stored = false)

        val patchedArsc = BinaryResourcePatcher.patchResourcesArsc(
            arsc = entries["resources.arsc"]!!.data,
            stringReplacements = mapOf("WebAppTemplateName" to "Botex FF Pro"),
            newPackageName = "com.botex.ffapp"
        )
        entries["resources.arsc"] = ApkSignerV1V2.ZipEntryData("resources.arsc", patchedArsc, stored = true)

        entries["assets/www/index.html"] = ApkSignerV1V2.ZipEntryData(
            "assets/www/index.html",
            "<!doctype html><html><body><h1>Hello Botex!</h1></body></html>".toByteArray(),
            stored = false
        )

        val keyDir = File("/tmp/apk_signer_test_keys").apply { deleteRecursively(); mkdirs() }
        val identity = ApkSignerV1V2.loadOrCreateSigningIdentity(keyDir)
        val outApk = File("/tmp/test_generated_webapp.apk").apply { delete() }

        ApkSignerV1V2.buildAlignedSignedApk(
            entries = entries.values.toList(),
            identity = identity,
            outputFile = outApk
        )

        assertTrue("Generated APK must be non-empty", outApk.exists() && outApk.length() > 10_000L)
    }

    @Test
    fun selectsWebRootForWrapperAndRootIndex() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                "my-site-main/index.html" to "<h1>Home</h1>".toByteArray(),
                "my-site-main/css/style.css" to "body{}".toByteArray(),
                "my-site-main/img/logo.png" to byteArrayOf(1, 2, 3)
            )
        )
        org.junit.Assert.assertNotNull(plan)
        org.junit.Assert.assertEquals("/", plan!!.webRootLabel)
        org.junit.Assert.assertEquals("index.html", plan.entryFile)
        org.junit.Assert.assertTrue(plan.files.containsKey("css/style.css"))
        org.junit.Assert.assertTrue(plan.files.containsKey("img/logo.png"))
    }

    @Test
    fun selectsNestedDistFolder() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                "my-app-main/package.json" to "{}".toByteArray(),
                "my-app-main/dist/index.html" to "<h1>Dist</h1>".toByteArray(),
                "my-app-main/dist/assets/app.js" to "console.log(1)".toByteArray(),
                "my-app-main/dist/assets/pic.png" to byteArrayOf(9, 8, 7)
            )
        )
        org.junit.Assert.assertNotNull(plan)
        org.junit.Assert.assertEquals("dist", plan!!.webRootLabel)
        org.junit.Assert.assertEquals("index.html", plan.entryFile)
        org.junit.Assert.assertTrue(plan.files.containsKey("assets/app.js"))
        org.junit.Assert.assertTrue(plan.files.containsKey("assets/pic.png"))
        org.junit.Assert.assertFalse(plan.files.containsKey("package.json"))
    }

    @Test
    fun selectsHybridAndroidWebZip() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                "hybrid-app/build.gradle.kts" to "plugins {}".toByteArray(),
                "hybrid-app/app/src/main/AndroidManifest.xml" to "<manifest/>".toByteArray(),
                "hybrid-app/app/src/main/java/Main.kt" to "class Main".toByteArray(),
                "hybrid-app/app/src/main/assets/www/index.html" to "<h1>Hybrid</h1>".toByteArray(),
                "hybrid-app/app/src/main/assets/www/app.css" to "h1{}".toByteArray()
            )
        )
        org.junit.Assert.assertNotNull(plan)
        org.junit.Assert.assertEquals("app/src/main/assets/www", plan!!.webRootLabel)
        org.junit.Assert.assertEquals("index.html", plan.entryFile)
        org.junit.Assert.assertTrue(plan.files.containsKey("app.css"))
    }

    @Test
    fun selectsNonIndexHtmlInsideSubfolder() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                "game-pack/README.md" to "Game Pack".toByteArray(),
                "game-pack/game/start.html" to "<canvas></canvas>".toByteArray(),
                "game-pack/game/play.js" to "var x=1".toByteArray()
            )
        )
        org.junit.Assert.assertNotNull(plan)
        org.junit.Assert.assertEquals("game", plan!!.webRootLabel)
        org.junit.Assert.assertEquals("start.html", plan.entryFile)
        org.junit.Assert.assertTrue(plan.files.containsKey("play.js"))
    }

    @Test
    fun returnsNullForPureGradleProjectWithoutHtml() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                "apk-builder-pro/build.gradle.kts" to "plugins {}".toByteArray(),
                "apk-builder-pro/app/src/main/AndroidManifest.xml" to "<manifest/>".toByteArray(),
                "apk-builder-pro/app/src/main/java/com/example/MainActivity.kt" to "class MainActivity".toByteArray()
            )
        )
        org.junit.Assert.assertNull(plan)
    }

    @Test
    fun handlesDotSlashBackslashAndXhtmlInDocsFolder() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                ".\\my-site\\docs\\index.xhtml" to "<html><body>XHTML</body></html>".toByteArray(),
                "./my-site/docs/css\\main.css" to "body{}".toByteArray(),
                "./my-site/README.md" to "readme".toByteArray()
            )
        )
        org.junit.Assert.assertNotNull(plan)
        org.junit.Assert.assertEquals("docs", plan!!.webRootLabel)
        org.junit.Assert.assertEquals("index.xhtml", plan.entryFile)
        org.junit.Assert.assertTrue(plan.files.containsKey("css/main.css"))
    }

    @Test
    fun prefersDistOverUnbuiltViteSourceIndex() {
        val plan = com.example.builder.OnDeviceApkBuilder.selectWebRootAndFiles(
            mapOf(
                "tap-arrows/index.html" to """<html><body><script type="module" src="/src/main.tsx"></script></body></html>""".toByteArray(),
                "tap-arrows/src/main.tsx" to "console.log('tsx')".toByteArray(),
                "tap-arrows/dist/index.html" to """<html><body><script type="module" src="./assets/index.js"></script></body></html>""".toByteArray(),
                "tap-arrows/dist/assets/index.js" to "console.log('built')".toByteArray()
            )
        )
        org.junit.Assert.assertNotNull(plan)
        org.junit.Assert.assertEquals("dist", plan!!.webRootLabel)
        org.junit.Assert.assertEquals("index.html", plan.entryFile)
        org.junit.Assert.assertTrue(plan.files.containsKey("assets/index.js"))
    }
}
