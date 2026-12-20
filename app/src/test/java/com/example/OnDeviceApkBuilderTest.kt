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
}
