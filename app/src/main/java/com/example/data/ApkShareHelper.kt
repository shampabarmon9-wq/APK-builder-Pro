package com.example.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

object ApkShareHelper {

    fun verifyApkFile(context: Context, file: File): ApkVerificationResult {
        if (!file.exists() || file.length() < 4) {
            return ApkVerificationResult(
                isValidApk = false,
                fileSizeBytes = file.length(),
                sha256Short = "",
                parsedPackageName = null,
                parsedVersionName = null,
                hasManifest = false,
                hasDex = false,
                hasResources = false,
                errorMessage = "File missing or empty."
            )
        }

        val shaShort = computeSha256Short(file)

        // Check ZIP magic bytes (PK\x03\x04)
        val header = ByteArray(4)
        FileInputStream(file).use { it.read(header) }
        val isZipHeader = header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()

        if (!isZipHeader) {
            return ApkVerificationResult(
                isValidApk = false,
                fileSizeBytes = file.length(),
                sha256Short = shaShort,
                parsedPackageName = null,
                parsedVersionName = null,
                hasManifest = false,
                hasDex = false,
                hasResources = false,
                errorMessage = "Invalid APK header (not a signed ZIP/APK package). This causes Android Parsing Error."
            )
        }

        var hasManifest = false
        var hasDex = false
        var hasResources = false
        try {
            ZipFile(file).use { zip ->
                hasManifest = zip.getEntry("AndroidManifest.xml") != null
                hasResources = zip.getEntry("resources.arsc") != null
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.endsWith(".dex")) hasDex = true
                }
            }
        } catch (e: Exception) {
            return ApkVerificationResult(
                isValidApk = false,
                fileSizeBytes = file.length(),
                sha256Short = shaShort,
                parsedPackageName = null,
                parsedVersionName = null,
                hasManifest = false,
                hasDex = false,
                hasResources = false,
                errorMessage = "Corrupted archive: ${e.message}"
            )
        }

        @Suppress("DEPRECATION")
        val pkgInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            }
        } catch (_: Exception) {
            null
        }

        val isValid = hasManifest && hasDex && pkgInfo != null
        val err = when {
            !hasManifest -> "Missing binary AndroidManifest.xml inside APK."
            !hasDex -> "Missing classes.dex bytecode inside APK."
            pkgInfo == null -> "PackageManager could not parse APK signature/manifest."
            else -> null
        }

        return ApkVerificationResult(
            isValidApk = isValid,
            fileSizeBytes = file.length(),
            sha256Short = shaShort,
            parsedPackageName = pkgInfo?.packageName,
            parsedVersionName = pkgInfo?.versionName,
            hasManifest = hasManifest,
            hasDex = hasDex,
            hasResources = hasResources,
            errorMessage = err
        )
    }

    fun computeSha256Short(file: File): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(8192)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    md.update(buf, 0, read)
                }
            }
            md.digest().take(6).joinToString("") { "%02x".format(it) }.uppercase()
        } catch (_: Exception) {
            "UNKNOWN"
        }
    }

    fun installApk(context: Context, file: File) {
        if (!file.exists()) {
            Toast.makeText(context, "APK file not found", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                context,
                "Could not launch installer: ${e.localizedMessage}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun shareFile(
        context: Context,
        file: File,
        isApk: Boolean,
        targetPackage: String? = null,
        title: String = "Share Build"
    ) {
        if (!file.exists()) {
            Toast.makeText(context, "File not found", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val mime = if (isApk) "application/vnd.android.package-archive" else "application/zip"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (targetPackage != null) {
                    setPackage(targetPackage)
                }
            }

            if (targetPackage != null) {
                val canHandle = intent.resolveActivity(context.packageManager) != null
                if (canHandle) {
                    context.startActivity(intent)
                } else {
                    // Graceful fallback to system chooser showing all installed share targets
                    intent.setPackage(null)
                    context.startActivity(Intent.createChooser(intent, title))
                }
            } else {
                context.startActivity(Intent.createChooser(intent, title))
            }
        } catch (e: Exception) {
            Toast.makeText(
                context,
                "Share failed: ${e.localizedMessage}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        return "%.2f MB".format(mb)
    }

    const val WHATSAPP_PACKAGE = "com.whatsapp"
    const val TELEGRAM_PACKAGE = "org.telegram.messenger"
}
