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

    suspend fun buildLocalProjectViaGitHubActions(
        context: Context,
        files: Map<String, ByteArray>,
        appName: String,
        token: String,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("GitHub Personal Access Token ('repo' + 'workflow' scopes) required to compile real APKs in the cloud.")
            )
        }
        try {
            onProgress(0.08f, "Verifying GitHub account...")
            val userResp = client.newCall(buildRequest("$API_BASE/user", token).build()).execute()
            val userBody = userResp.body?.string().orEmpty()
            if (!userResp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("GitHub token error (${userResp.code}): ${extractErrorMessage(userBody)}")
                )
            }
            val owner = JSONObject(userBody).getString("login")
            val slug = appName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(20).ifBlank { "app" }
            val repoName = "apkbuild-$slug-${(System.currentTimeMillis() / 1000L) % 100000L}"

            onLog("> Authenticated as @$owner")
            onLog("> Creating private cloud build repo: $owner/$repoName")
            onProgress(0.14f, "Creating private cloud build repo...")

            val createPayload = JSONObject()
                .put("name", repoName)
                .put("description", "APK Builder Pro cloud build for $appName")
                .put("private", true)
                .put("auto_init", true)
                .toString()

            val createResp = client.newCall(
                buildRequest("$API_BASE/user/repos", token)
                    .post(createPayload.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute()
            val createBody = createResp.body?.string().orEmpty()
            if (!createResp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("Could not create build repo (${createResp.code}): ${extractErrorMessage(createBody)}")
                )
            }
            val repoJson = JSONObject(createBody)
            val fullName = repoJson.getString("full_name")
            val branch = repoJson.optString("default_branch", "main")
            val repo = GitHubRepo(
                id = repoJson.optLong("id"),
                name = repoName,
                fullName = fullName,
                defaultBranch = branch,
                isPrivate = true,
                htmlUrl = repoJson.optString("html_url")
            )

            // Wait briefly for auto_init commit ref to become readable
            var baseCommitSha: String? = null
            var baseTreeSha: String? = null
            for (i in 0 until 6) {
                val refResp = client.newCall(buildRequest("$API_BASE/repos/$fullName/git/ref/heads/$branch", token).build()).execute()
                if (refResp.isSuccessful) {
                    val refJson = JSONObject(refResp.body?.string().orEmpty())
                    baseCommitSha = refJson.getJSONObject("object").getString("sha")
                    val cResp = client.newCall(buildRequest("$API_BASE/repos/$fullName/git/commits/$baseCommitSha", token).build()).execute()
                    if (cResp.isSuccessful) {
                        baseTreeSha = JSONObject(cResp.body?.string().orEmpty()).getJSONObject("tree").getString("sha")
                        break
                    }
                }
                delay(1200)
            }
            if (baseCommitSha == null || baseTreeSha == null) {
                return@withContext Result.failure(Exception("GitHub repo initialization timed out. Please retry."))
            }

            onLog("> Uploading ${files.size} project files to GitHub Cloud...")
            onProgress(0.24f, "Uploading ${files.size} files to compiler...")

            val treeArray = JSONArray()
            var uploaded = 0
            for ((path, bytes) in files) {
                val blobPayload = JSONObject()
                    .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .put("encoding", "base64")
                    .toString()
                val blobResp = client.newCall(
                    buildRequest("$API_BASE/repos/$fullName/git/blobs", token)
                        .post(blobPayload.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute()
                val blobBody = blobResp.body?.string().orEmpty()
                if (!blobResp.isSuccessful) {
                    return@withContext Result.failure(
                        Exception("Failed uploading $path (${blobResp.code}): ${extractErrorMessage(blobBody)}")
                    )
                }
                val blobSha = JSONObject(blobBody).getString("sha")
                val mode = if (path == "gradlew") "100755" else "100644"
                treeArray.put(
                    JSONObject()
                        .put("path", path)
                        .put("mode", mode)
                        .put("type", "blob")
                        .put("sha", blobSha)
                )
                uploaded++
                if (uploaded % 5 == 0 || uploaded == files.size) {
                    val frac = 0.24f + (uploaded.toFloat() / files.size.coerceAtLeast(1)) * 0.20f
                    onProgress(frac, "Uploaded $uploaded/${files.size} files...")
                }
            }

            // Create tree, commit & update ref in one atomic push -> triggers GitHub Actions automatically!
            val treePayload = JSONObject()
                .put("base_tree", baseTreeSha)
                .put("tree", treeArray)
                .toString()
            val treeResp = client.newCall(
                buildRequest("$API_BASE/repos/$fullName/git/trees", token)
                    .post(treePayload.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute()
            val treeBody = treeResp.body?.string().orEmpty()
            if (!treeResp.isSuccessful) {
                return@withContext Result.failure(Exception("Git tree creation failed: ${extractErrorMessage(treeBody)}"))
            }
            val newTreeSha = JSONObject(treeBody).getString("sha")

            val commitPayload = JSONObject()
                .put("message", "Build Android APK for $appName")
                .put("tree", newTreeSha)
                .put("parents", JSONArray().put(baseCommitSha))
                .toString()
            val commitResp = client.newCall(
                buildRequest("$API_BASE/repos/$fullName/git/commits", token)
                    .post(commitPayload.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute()
            val commitBody = commitResp.body?.string().orEmpty()
            if (!commitResp.isSuccessful) {
                return@withContext Result.failure(Exception("Git commit failed: ${extractErrorMessage(commitBody)}"))
            }
            val newCommitSha = JSONObject(commitBody).getString("sha")

            val patchRefPayload = JSONObject()
                .put("sha", newCommitSha)
                .put("force", true)
                .toString()
            val patchResp = client.newCall(
                buildRequest("$API_BASE/repos/$fullName/git/refs/heads/$branch", token)
                    .patch(patchRefPayload.toRequestBody("application/json".toMediaType()))
                    .build()
            ).execute()
            if (!patchResp.isSuccessful) {
                val err = extractErrorMessage(patchResp.body?.string().orEmpty())
                return@withContext Result.failure(
                    Exception("Push failed (${patchResp.code}): $err — Check that your token has 'repo' AND 'workflow' scopes!")
                )
            }

            onLog("> Pushed to $fullName! Waiting for GitHub Actions to compile APK (1–2 min)...")
            onProgress(0.46f, "Starting Android cloud compiler...")
            pollAndDownloadApk(context, repo, token, previousRunId = null, onLog = onLog, onProgress = onProgress)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchRepoWebFiles(repo: GitHubRepo, token: String): Map<String, ByteArray> =
        withContext(Dispatchers.IO) {
            val out = LinkedHashMap<String, ByteArray>()
            try {
                val url = repo.zipballUrl.ifBlank {
                    "$API_BASE/repos/${repo.fullName}/zipball/${repo.defaultBranch}"
                }
                client.newCall(buildRequest(url, token).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext out
                    val stream = resp.body?.byteStream() ?: return@withContext out
                    ZipInputStream(stream.buffered()).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val normalized = entry.name.replace('\\', '/')
                                // Strip GitHub zipball root folder ("owner-repo-sha/")
                                val slashIdx = normalized.indexOf('/')
                                val rel = if (slashIdx >= 0) normalized.substring(slashIdx + 1) else normalized
                                val lower = rel.lowercase()
                                if (rel.isNotBlank() && !lower.startsWith(".git") &&
                                    (lower.endsWith(".html") || lower.endsWith(".htm") ||
                                        lower.endsWith(".css") || lower.endsWith(".js") ||
                                        lower.endsWith(".json") || lower.endsWith(".svg") ||
                                        lower.endsWith(".png") || lower.endsWith(".jpg") ||
                                        lower.endsWith(".webp") || lower.endsWith(".woff2"))
                                ) {
                                    out[rel] = zis.readBytes()
                                }
                            }
                            zis.closeEntry()
                            entry = zis.nextEntry
                        }
                    }
                }
            } catch (_: Exception) {
            }
            out
        }

    suspend fun triggerGitHubActionsBuild(
        context: Context,
        repo: GitHubRepo,
        token: String,
        workflowYamlToInject: String? = null,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        if (token.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("GitHub Personal Access Token ('repo' + 'workflow' scopes) is required to build APKs in the cloud.")
            )
        }

        try {
            onProgress(0.10f, "Checking GitHub Actions workflows...")
            onLog("> Querying workflows for ${repo.fullName}...")
            val previousRunId = fetchLatestRunId(repo, token)

            val wfUrl = "$API_BASE/repos/${repo.fullName}/actions/workflows"
            val wfResp = client.newCall(buildRequest(wfUrl, token).build()).execute()
            val wfBody = wfResp.body?.string().orEmpty()
            if (!wfResp.isSuccessful) {
                return@withContext Result.failure(Exception("GitHub API ${wfResp.code}: ${extractErrorMessage(wfBody)}"))
            }

            val wfArray = JSONObject(wfBody).optJSONArray("workflows") ?: JSONArray()
            if (wfArray.length() == 0) {
                if (workflowYamlToInject == null) {
                    return@withContext Result.failure(
                        IllegalStateException("No APK build workflow found in ${repo.fullName}.")
                    )
                }
                onLog("> No workflow found — automatically adding .github/workflows/build-apk.yml...")
                onProgress(0.22f, "Installing APK build workflow in repo...")
                val putPayload = JSONObject()
                    .put("message", "Add automatic Android APK build workflow")
                    .put("content", Base64.encodeToString(workflowYamlToInject.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                    .put("branch", repo.defaultBranch)
                    .toString()
                val putUrl = "$API_BASE/repos/${repo.fullName}/contents/.github/workflows/build-apk.yml"
                val putResp = client.newCall(
                    buildRequest(putUrl, token)
                        .put(putPayload.toRequestBody("application/json".toMediaType()))
                        .build()
                ).execute()
                if (!putResp.isSuccessful) {
                    val err = extractErrorMessage(putResp.body?.string().orEmpty())
                    return@withContext Result.failure(
                        Exception("Could not add workflow (${putResp.code}): $err — Ensure token has 'repo' + 'workflow' scopes.")
                    )
                }
                onLog("> Workflow added! Waiting for cloud build to start (1–2 min)...")
                onProgress(0.35f, "Waiting for cloud runner...")
                return@withContext pollAndDownloadApk(context, repo, token, previousRunId, onLog, onProgress)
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

            onLog("> Found workflow: $targetWorkflowName")
            onProgress(0.24f, "Dispatching cloud build on '${repo.defaultBranch}'...")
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

            onLog("> Cloud build triggered! Compiling Android APK (usually 1–2 min)...")
            onProgress(0.35f, "Waiting for GitHub Actions runner...")
            pollAndDownloadApk(context, repo, token, previousRunId, onLog, onProgress)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun fetchLatestRunId(repo: GitHubRepo, token: String): Long? {
        return try {
            val url = "$API_BASE/repos/${repo.fullName}/actions/runs?per_page=1"
            client.newCall(buildRequest(url, token).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val runs = JSONObject(resp.body?.string().orEmpty()).optJSONArray("workflow_runs")
                if (runs != null && runs.length() > 0) runs.getJSONObject(0).getLong("id") else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun pollAndDownloadApk(
        context: Context,
        repo: GitHubRepo,
        token: String,
        previousRunId: Long?,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Result<File> {
        var runId: Long? = null
        var runCompleted = false
        var lastStatusLogged = ""

        // Poll up to 6 minutes (72 * 5s)
        for (attempt in 0 until 72) {
            delay(5000)
            val runsUrl = "$API_BASE/repos/${repo.fullName}/actions/runs?per_page=5"
            client.newCall(buildRequest(runsUrl, token).build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val runs = JSONObject(resp.body?.string().orEmpty()).optJSONArray("workflow_runs")
                    if (runs != null && runs.length() > 0) {
                        var candidate: JSONObject? = null
                        for (i in 0 until runs.length()) {
                            val r = runs.getJSONObject(i)
                            if (previousRunId == null || r.getLong("id") != previousRunId) {
                                candidate = r
                                break
                            }
                        }
                        if (candidate != null) {
                            runId = candidate.getLong("id")
                            val status = candidate.optString("status")
                            val conclusion = candidate.optString("conclusion")
                            val elapsedSec = (attempt + 1) * 5
                            val statusKey = "$status/$conclusion"
                            if (statusKey != lastStatusLogged || elapsedSec % 20 == 0) {
                                onLog("> Build run #$runId: $status${if (conclusion != "null" && conclusion.isNotBlank()) " ($conclusion)" else ""} [${elapsedSec}s]")
                                lastStatusLogged = statusKey
                            }
                            val frac = (0.48f + (attempt + 1) * 0.008f).coerceAtMost(0.86f)
                            onProgress(frac, "Compiling APK: $status (${elapsedSec}s)...")
                            if (status == "completed") {
                                if (conclusion != "success") {
                                    val htmlUrl = candidate.optString("html_url")
                                    return Result.failure(
                                        Exception("Cloud build failed ($conclusion). Logs: $htmlUrl")
                                    )
                                }
                                runCompleted = true
                            }
                        } else {
                            val elapsedSec = (attempt + 1) * 5
                            onProgress(0.45f, "Queueing GitHub runner (${elapsedSec}s)...")
                        }
                    }
                }
            }
            if (runCompleted) break
        }

        val finalRunId = runId ?: return Result.failure(
            Exception("Timed out waiting for GitHub Actions build run to start.")
        )

        onProgress(0.89f, "Downloading compiled APK artifact...")
        onLog("> Fetching APK artifact from run #$finalRunId...")
        val artUrl = "$API_BASE/repos/${repo.fullName}/actions/runs/$finalRunId/artifacts"
        val artResp = client.newCall(buildRequest(artUrl, token).build()).execute()
        val artJson = JSONObject(artResp.body?.string().orEmpty())
        val artifacts = artJson.optJSONArray("artifacts") ?: JSONArray()
        if (artifacts.length() == 0) {
            return Result.failure(
                Exception("Build finished, but no .apk artifact was uploaded by the workflow.")
            )
        }

        var downloadUrl = artifacts.getJSONObject(0).getString("archive_download_url")
        var artifactName = artifacts.getJSONObject(0).optString("name", "app-debug-apk")
        for (i in 0 until artifacts.length()) {
            val a = artifacts.getJSONObject(i)
            if (a.optString("name").lowercase().contains("apk")) {
                downloadUrl = a.getString("archive_download_url")
                artifactName = a.optString("name")
                break
            }
        }

        onLog("> Downloading '$artifactName'...")
        onProgress(0.93f, "Unpacking real .apk file...")
        val apksDir = File(context.cacheDir, "apks").apply { mkdirs() }
        val artifactZip = File(apksDir, "artifact.zip")
        client.newCall(buildRequest(downloadUrl, token).build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                return Result.failure(Exception("Artifact download failed (${resp.code})."))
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

        val finalApk = extractedApk ?: return Result.failure(
            Exception("Artifact archive did not contain any .apk file.")
        )
        onProgress(1f, "Real signed APK ready!")
        onLog("> SUCCESS: Built ${finalApk.name} (${ApkShareHelper.formatFileSize(finalApk.length())})")
        return Result.success(finalApk)
    }

    private fun extractErrorMessage(body: String): String {
        return try {
            JSONObject(body).optString("message", body.take(120))
        } catch (_: Exception) {
            body.take(120)
        }
    }
}
