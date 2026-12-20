package com.example.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

object GitHubService {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private const val API_BASE = "https://api.github.com"

    private fun buildRequest(url: String, token: String): Request.Builder {
        return Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "APKBuilderPro-Android")
            .apply {
                if (token.isNotBlank()) {
                    header("Authorization", "Bearer ${token.trim()}")
                }
            }
    }

    suspend fun fetchProfileAndRepos(
        username: String,
        token: String
    ): Result<Pair<GitHubUser, List<GitHubRepo>>> = withContext(Dispatchers.IO) {
        try {
            val cleanUser = username.trim().removePrefix("@")
            if (cleanUser.isEmpty() && token.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Enter a GitHub username or token."))
            }

            val profileUrl = if (token.isNotBlank() && cleanUser.isEmpty()) {
                "$API_BASE/user"
            } else {
                "$API_BASE/users/$cleanUser"
            }

            val profileResp = client.newCall(buildRequest(profileUrl, token).build()).execute()
            val profileBody = profileResp.body?.string().orEmpty()
            if (!profileResp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("GitHub API ${profileResp.code}: ${extractErrorMessage(profileBody)}")
                )
            }

            val pJson = JSONObject(profileBody)
            val resolvedLogin = pJson.optString("login", cleanUser)
            val user = GitHubUser(
                login = resolvedLogin,
                name = pJson.optString("name").takeIf { it.isNotBlank() && it != "null" },
                avatarUrl = pJson.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                bio = pJson.optString("bio").takeIf { it.isNotBlank() && it != "null" },
                publicRepos = pJson.optInt("public_repos", 0),
                followers = pJson.optInt("followers", 0),
                htmlUrl = pJson.optString("html_url", "https://github.com/$resolvedLogin")
            )

            val reposUrl = if (token.isNotBlank() && (cleanUser.isEmpty() || cleanUser.equals(resolvedLogin, true))) {
                "$API_BASE/user/repos?sort=updated&per_page=100"
            } else {
                "$API_BASE/users/$resolvedLogin/repos?sort=updated&per_page=100"
            }

            val reposResp = client.newCall(buildRequest(reposUrl, token).build()).execute()
            val reposBody = reposResp.body?.string().orEmpty()
            if (!reposResp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("Failed loading repos (${reposResp.code}): ${extractErrorMessage(reposBody)}")
                )
            }

            val array = JSONArray(reposBody)
            val repos = mutableListOf<GitHubRepo>()
            for (i in 0 until array.length()) {
                val r = array.getJSONObject(i)
                repos.add(
                    GitHubRepo(
                        id = r.optLong("id"),
                        name = r.optString("name"),
                        fullName = r.optString("full_name"),
                        description = r.optString("description").takeIf { it.isNotBlank() && it != "null" },
                        language = r.optString("language").takeIf { it.isNotBlank() && it != "null" },
                        defaultBranch = r.optString("default_branch", "main"),
                        isPrivate = r.optBoolean("private", false),
                        stargazersCount = r.optInt("stargazers_count", 0),
                        updatedAt = r.optString("updated_at").take(10),
                        htmlUrl = r.optString("html_url"),
                        zipballUrl = "$API_BASE/repos/${r.optString("full_name")}/zipball/${r.optString("default_branch", "main")}"
                    )
                )
            }

            Result.success(user to repos)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun inspectRepo(repo: GitHubRepo, token: String): InspectedProject = withContext(Dispatchers.IO) {
        val entries = mutableListOf<ProjectEntry>()
        var hasManifest = false
        var hasGradle = false
        var hasIndexHtml = false
        var hasWorkflow = false
        var detectedPackage: String? = null
        var detectedAppName: String? = repo.name
        var detectedVersion: String? = "1.0.0"
        val warnings = mutableListOf<String>()

        try {
            val contentsUrl = "$API_BASE/repos/${repo.fullName}/contents?ref=${repo.defaultBranch}"
            val resp = client.newCall(buildRequest(contentsUrl, token).build()).execute()
            val body = resp.body?.string().orEmpty()
            if (resp.isSuccessful) {
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val name = obj.optString("name")
                    val path = obj.optString("path")
                    val type = obj.optString("type")
                    val size = obj.optLong("size", 0L)
                    val lower = name.lowercase()
                    val highlight = lower.contains("gradle") || lower == "index.html" ||
                        lower == "package.json" || lower == "androidmanifest.xml" || lower == "pubspec.yaml"
                    entries.add(
                        ProjectEntry(
                            path = path,
                            name = name,
                            isDirectory = type == "dir",
                            sizeBytes = size,
                            isHighlight = highlight
                        )
                    )
                    if (lower == "build.gradle" || lower == "build.gradle.kts" || lower == "settings.gradle.kts") {
                        hasGradle = true
                    }
                    if (lower == "index.html") hasIndexHtml = true
                }
            }

            // Inspect common Android / Web metadata files
            val gradleText = fetchFileText(repo, "app/build.gradle.kts", token)
                ?: fetchFileText(repo, "app/build.gradle", token)
            if (gradleText != null) {
                hasGradle = true
                Regex("""applicationId\s*[=:]?\s*["']([a-zA-Z0-9_.]+)["']""").find(gradleText)?.let {
                    detectedPackage = it.groupValues[1]
                }
                Regex("""versionName\s*[=:]?\s*["']([^"']+)["']""").find(gradleText)?.let {
                    detectedVersion = it.groupValues[1]
                }
            }

            val manifestText = fetchFileText(repo, "app/src/main/AndroidManifest.xml", token)
            if (manifestText != null) {
                hasManifest = true
                if (detectedPackage == null) {
                    Regex("""package\s*=\s*["']([a-zA-Z0-9_.]+)["']""").find(manifestText)?.let {
                        detectedPackage = it.groupValues[1]
                    }
                }
            }

            val stringsText = fetchFileText(repo, "app/src/main/res/values/strings.xml", token)
            if (stringsText != null) {
                Regex("""<string\s+name\s*=\s*["']app_name["'][^>]*>([^<]+)</string>""").find(stringsText)?.let {
                    detectedAppName = it.groupValues[1].trim()
                }
            }

            if (hasIndexHtml) {
                fetchFileText(repo, "index.html", token)?.let { html ->
                    Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        .find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }?.let {
                            detectedAppName = it
                        }
                }
            }

            hasWorkflow = checkFileExists(repo, ".github/workflows/build-apk.yml", token) ||
                checkWorkflowsExist(repo, token)
        } catch (e: Exception) {
            warnings.add("Partial repo inspection: ${e.localizedMessage}")
        }

        if (detectedPackage == null) {
            warnings.add("No Android applicationId detected in repo. Configure your package name before building.")
        }
        if (!hasWorkflow) {
            warnings.add("No GitHub Actions APK workflow found yet. Add .github/workflows/build-apk.yml to enable 1-tap cloud APK builds.")
        }

        InspectedProject(
            sourceUri = null,
            sourceName = repo.fullName,
            sourceType = ProjectSourceType.GITHUB_REPO,
            totalFiles = entries.count { !it.isDirectory },
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            entries = entries.sortedWith(compareByDescending<ProjectEntry> { it.isHighlight }.thenBy { it.path }),
            detectedAppName = detectedAppName,
            detectedPackageName = detectedPackage,
            detectedVersionName = detectedVersion,
            detectedVersionCode = "1",
            hasAndroidManifest = hasManifest,
            hasGradleBuild = hasGradle,
            hasIndexHtml = hasIndexHtml,
            hasGitHubWorkflow = hasWorkflow,
            linkedRepo = repo,
            warnings = warnings
        )
    }

    private fun checkFileExists(repo: GitHubRepo, path: String, token: String): Boolean {
        val url = "$API_BASE/repos/${repo.fullName}/contents/$path?ref=${repo.defaultBranch}"
        return try {
            client.newCall(buildRequest(url, token).build()).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun checkWorkflowsExist(repo: GitHubRepo, token: String): Boolean {
        val url = "$API_BASE/repos/${repo.fullName}/actions/workflows"
        return try {
            client.newCall(buildRequest(url, token).build()).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val json = JSONObject(resp.body?.string().orEmpty())
                json.optInt("total_count", 0) > 0
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchFileText(repo: GitHubRepo, path: String, token: String): String? {
        val url = "$API_BASE/repos/${repo.fullName}/contents/$path?ref=${repo.defaultBranch}"
        return try {
            client.newCall(buildRequest(url, token).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val content = json.optString("content").replace("\n", "")
                if (content.isBlank()) null else String(Base64.decode(content, Base64.DEFAULT), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun triggerGitHubActionsBuild(
        context: Context,
        repo: GitHubRepo,
        token: String,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("GitHub Personal Access Token (repo + workflow scope) is required to trigger cloud builds.")
            )
        }

        try {
            onProgress(0.10f, "Checking GitHub Actions workflows...")
            onLog("> Querying workflows for ${repo.fullName}...")
            val wfUrl = "$API_BASE/repos/${repo.fullName}/actions/workflows"
            val wfResp = client.newCall(buildRequest(wfUrl, token).build()).execute()
            val wfBody = wfResp.body?.string().orEmpty()
            if (!wfResp.isSuccessful) {
                return@withContext Result.failure(Exception("GitHub API ${wfResp.code}: ${extractErrorMessage(wfBody)}"))
            }

            val wfArray = JSONObject(wfBody).optJSONArray("workflows") ?: JSONArray()
            if (wfArray.length() == 0) {
                return@withContext Result.failure(
                    IllegalStateException("No workflow found in ${repo.fullName}. Export the project bundle to get a ready-to-use .github/workflows/build-apk.yml file.")
                )
            }

            // Prefer workflow containing 'apk' or 'android' or 'build'
            var targetWorkflowId = wfArray.getJSONObject(0).getLong("id")
            var targetWorkflowName = wfArray.getJSONObject(0).optString("name")
            for (i in 0 until wfArray.length()) {
                val wf = wfArray.getJSONObject(i)
                val n = wf.optString("name").lowercase()
                val p = wf.optString("path").lowercase()
                if (n.contains("apk") || p.contains("apk") || n.contains("android") || n.contains("build")) {
                    targetWorkflowId = wf.getLong("id")
                    targetWorkflowName = wf.optString("name")
                    break
                }
            }

            onLog("> Found workflow: $targetWorkflowName (ID: $targetWorkflowId)")
            onProgress(0.22f, "Dispatching cloud build on '${repo.defaultBranch}'...")
            val dispatchPayload = JSONObject().put("ref", repo.defaultBranch).toString()
            val dispatchUrl = "$API_BASE/repos/${repo.fullName}/actions/workflows/$targetWorkflowId/dispatches"
            val dispatchReq = buildRequest(dispatchUrl, token)
                .post(dispatchPayload.toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(dispatchReq).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 204) {
                    val err = extractErrorMessage(resp.body?.string().orEmpty())
                    return@withContext Result.failure(
                        Exception("Dispatch failed (${resp.code}): $err")
                    )
                }
            }

            onLog("> Workflow dispatched successfully! Waiting for cloud runner...")
            onProgress(0.35f, "Waiting for GitHub Actions runner...")

            var runId: Long? = null
            var runCompleted = false
            for (attempt in 0 until 24) {
                delay(5000)
                val runsUrl = "$API_BASE/repos/${repo.fullName}/actions/workflows/$targetWorkflowId/runs?per_page=3"
                client.newCall(buildRequest(runsUrl, token).build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val runs = JSONObject(resp.body?.string().orEmpty()).optJSONArray("workflow_runs")
                        if (runs != null && runs.length() > 0) {
                            val latest = runs.getJSONObject(0)
                            runId = latest.getLong("id")
                            val status = latest.optString("status")
                            val conclusion = latest.optString("conclusion")
                            onLog("> Run #$runId status: $status ${if (conclusion != "null" && conclusion.isNotBlank()) "($conclusion)" else ""}")
                            val frac = (0.35f + (attempt + 1) * 0.02f).coerceAtMost(0.82f)
                            onProgress(frac, "Cloud build: $status...")
                            if (status == "completed") {
                                if (conclusion != "success") {
                                    return@withContext Result.failure(
                                        Exception("GitHub Actions build finished with conclusion: $conclusion")
                                    )
                                }
                                runCompleted = true
                            }
                        }
                    }
                }
                if (runCompleted) break
            }

            val finalRunId = runId ?: return@withContext Result.failure(
                Exception("Timed out waiting for GitHub Actions run to appear.")
            )

            onProgress(0.86f, "Fetching compiled APK artifact...")
            onLog("> Searching artifacts for run #$finalRunId...")
            val artUrl = "$API_BASE/repos/${repo.fullName}/actions/runs/$finalRunId/artifacts"
            val artResp = client.newCall(buildRequest(artUrl, token).build()).execute()
            val artJson = JSONObject(artResp.body?.string().orEmpty())
            val artifacts = artJson.optJSONArray("artifacts") ?: JSONArray()
            if (artifacts.length() == 0) {
                return@withContext Result.failure(
                    Exception("Build succeeded, but no APK artifact was uploaded by the workflow.")
                )
            }

            var downloadUrl = artifacts.getJSONObject(0).getString("archive_download_url")
            var artifactName = artifacts.getJSONObject(0).optString("name", "app-release")
            for (i in 0 until artifacts.length()) {
                val a = artifacts.getJSONObject(i)
                if (a.optString("name").lowercase().contains("apk")) {
                    downloadUrl = a.getString("archive_download_url")
                    artifactName = a.optString("name")
                    break
                }
            }

            onLog("> Downloading artifact '$artifactName'...")
            onProgress(0.92f, "Downloading & unpacking APK...")
            val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
            val artifactZip = File(apksDir, "artifact.zip")
            client.newCall(buildRequest(downloadUrl, token).build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("Artifact download failed (${resp.code})."))
                }
                resp.body?.byteStream()?.use { input ->
                    FileOutputStream(artifactZip).use { output -> input.copyTo(output) }
                }
            }

            var extractedApk: File? = null
            ZipInputStream(artifactZip.inputStream().buffered()).use { zis ->
                var ze = zis.nextEntry
                while (ze != null) {
                    if (!ze.isDirectory && ze.name.lowercase().endsWith(".apk")) {
                        val outFile = File(apksDir, ze.name.substringAfterLast('/'))
                        FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                        extractedApk = outFile
                        break
                    }
                    zis.closeEntry()
                    ze = zis.nextEntry
                }
            }
            artifactZip.delete()

            val finalApk = extractedApk ?: return@withContext Result.failure(
                Exception("Artifact archive did not contain any .apk file.")
            )
            onProgress(1f, "Verified signed APK ready!")
            onLog("> SUCCESS: Saved ${finalApk.name} (${ApkShareHelper.formatFileSize(finalApk.length())})")
            Result.success(finalApk)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractErrorMessage(body: String): String {
        return try {
            JSONObject(body).optString("message", body.take(120))
        } catch (_: Exception) {
            body.take(120)
        }
    }
}
