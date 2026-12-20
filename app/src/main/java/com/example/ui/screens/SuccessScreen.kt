package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.ApkShareHelper
import com.example.ui.components.GradientPrimaryButton
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioCard
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState
import java.io.File

@Composable
fun SuccessScreen(
    uiState: BuilderUiState,
    onNavigateHome: () -> Unit
) {
    val context = LocalContext.current
    val artifact = uiState.latestArtifact

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(modifier = Modifier.height(12.dp))

            val isApk = artifact?.isApk == true
            val accent = if (isApk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary

            Box(
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isApk) Icons.Filled.CheckCircle else Icons.Filled.FolderZip,
                    contentDescription = "Build Output Ready",
                    tint = accent,
                    modifier = Modifier.size(48.dp)
                )
            }

            Text(
                text = if (isApk) "Signed APK Ready!" else "Project Bundle Ready!",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center
            )

            Text(
                text = if (isApk) {
                    "Verified installable Android package compiled from your project."
                } else {
                    "Includes your HTML/Web assets, custom App Logo, package name, and .github/workflows/build-apk.yml for 1-click real APK compilation."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (artifact != null) {
                val file = File(artifact.filePath)
                StudioCard(borderColor = accent.copy(alpha = 0.45f)) {
                    InfoRow("App Name", artifact.appName)
                    InfoRow("File", artifact.fileName, mono = true)
                    InfoRow("Package", artifact.packageName, mono = true)
                    InfoRow("Version", artifact.versionName)
                    InfoRow("Size", ApkShareHelper.formatFileSize(file.length()))
                    artifact.verification?.let { v ->
                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (v.isValidApk) Icons.Filled.VerifiedUser else Icons.Filled.Warning,
                                contentDescription = null,
                                tint = if (v.isValidApk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (v.isValidApk) "Install Integrity Verified" else "Verification Warning",
                                style = MaterialTheme.typography.titleSmall,
                                color = if (v.isValidApk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusPill(
                                text = if (v.hasManifest) "Manifest OK" else "No Manifest",
                                color = if (v.hasManifest) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                            StatusPill(
                                text = if (v.hasDex) "DEX OK" else "No DEX",
                                color = if (v.hasDex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                            StatusPill("SHA ${v.sha256Short}", MaterialTheme.colorScheme.secondary)
                        }
                    }
                }

                // Install APK button (only for verified real APKs!)
                if (isApk && artifact.verification?.isValidApk == true) {
                    GradientPrimaryButton(
                        text = "Install APK on Device",
                        icon = Icons.Filled.InstallMobile,
                        onClick = { ApkShareHelper.installApk(context, file) },
                        modifier = Modifier.fillMaxWidth(),
                        testTag = "install_apk_button"
                    )
                }

                // Share Sheet Card (WhatsApp, Telegram, and All Apps)
                StudioCard {
                    Text(
                        text = if (isApk) "Share APK Directly" else "Share Project Bundle",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Send via WhatsApp, Telegram, Drive, or any installed app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                ApkShareHelper.shareFile(
                                    context = context,
                                    file = file,
                                    isApk = isApk,
                                    targetPackage = ApkShareHelper.WHATSAPP_PACKAGE,
                                    title = "Share via WhatsApp"
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF16A34A),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("share_whatsapp_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("WhatsApp", maxLines = 1)
                        }
                        Button(
                            onClick = {
                                ApkShareHelper.shareFile(
                                    context = context,
                                    file = file,
                                    isApk = isApk,
                                    targetPackage = ApkShareHelper.TELEGRAM_PACKAGE,
                                    title = "Share via Telegram"
                                )
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF0284C7),
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 50.dp)
                                .testTag("share_telegram_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Telegram", maxLines = 1)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = {
                            ApkShareHelper.shareFile(
                                context = context,
                                file = file,
                                isApk = isApk,
                                targetPackage = null,
                                title = if (isApk) "Share APK" else "Share Android Project ZIP"
                            )
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("share_more_apps_button")
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isApk) "Share APK (All Apps)" else "Export / Share ZIP")
                    }
                }
            }

            OutlinedButton(
                onClick = onNavigateHome,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("back_to_home_button")
            ) {
                Icon(Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Back to Studio")
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, mono: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = if (mono) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono, fontWeight = FontWeight.Medium)
            } else {
                MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
            },
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}
