package com.example.data

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Token-free public GitHub API helper for searching accounts by username,
 * adding a selected account, browsing public repositories, and fetching
 * web files so the On-Device APK Engine can compile them locally.
 */
object GitHubService {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    private const val API_BASE = "https://api.github.com"

    private fun buildRequest(url: String): Request.Builder {
        return Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "APKBuilderPro-Android")
    }

    suspend fun searchAccounts(query: String): Result<List<GitHubUser>> = withContext(Dispatchers.IO) {
        try {
            val clean = query.trim().removePrefix("@")
            if (clean.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Enter a GitHub username to search."))
            }

            val encoded = URLEncoder.encode(clean, "UTF-8")
            val url = "$API_BASE/search/users?q=$encoded&per_page=20"
            val resp = client.newCall(buildRequest(url).build()).execute()
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return@withContext Result.failure(
                    Exception("GitHub search failed (${resp.code}): ${extractErrorMessage(body)}")
                )
            }

            val json = JSONObject(body)
            val items = json.optJSONArray("items") ?: JSONArray()
            val results = ArrayList<GitHubUser>(items.length())
            for (i in 0 until items.length()) {
                val u = items.getJSONObject(i)
                val login = u.optString("login")
                if (login.isNotBlank()) {
                    results.add(
                        GitHubUser(
                            login = login,
                            name = null,
                            avatarUrl = u.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" },
                            htmlUrl = u.optString("html_url", "https://github.com/$login"),
                            accountType = u.optString("type", "User")
                        )
                    )
                }
            }
            // Sort exact login matches to the top
            val sorted = results.sortedByDescending {
                when {
                    it.login.equals(clean, ignoreCase = true) -> 2
                    it.login.startsWith(clean, ignoreCase = true) -> 1
                    else -> 0
                }
            }
            Result.success(sorted)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchProfileAndRepos(username: String): Result<Pair<GitHubUser, List<GitHubRepo>>> =
        withContext(Dispatchers.IO) {
            try {
                val cleanUser = username.trim().removePrefix("@")
                if (cleanUser.isEmpty()) {
                    return@withContext Result.failure(IllegalArgumentException("Select a GitHub account first."))
                }

                val profileResp = client.newCall(buildRequest("$API_BASE/users/$cleanUser").build()).execute()
                val profileBody = profileResp.body?.string().orEmpty()
                if (!profileResp.isSuccessful) {
                    return@withContext Result.failure(
                        Exception("Could not load @$cleanUser (${profileResp.code}): ${extractErrorMessage(profileBody)}")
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
                    htmlUrl = pJson.optString("html_url", "https://github.com/$resolvedLogin"),
                    accountType = pJson.optString("type", "User")
                )

                val reposUrl = "$API_BASE/users/$resolvedLogin/repos?sort=updated&per_page=100"
                val reposResp = client.newCall(buildRequest(reposUrl).build()).execute()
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
                    val fullName = r.optString("full_name")
                    val branch = r.optString("default_branch", "main")
                    repos.add(
                        GitHubRepo(
                            id = r.optLong("id"),
                            name = r.optString("name"),
                            fullName = fullName,
                            description = r.optString("description").takeIf { it.isNotBlank() && it != "null" },
                            language = r.optString("language").takeIf { it.isNotBlank() && it != "null" },
                            defaultBranch = branch,
                            isPrivate = r.optBoolean("private", false),
                            stargazersCount = r.optInt("stargazers_count", 0),
                            updatedAt = r.optString("updated_at").take(10),
                            htmlUrl = r.optString("html_url"),
                            zipballUrl = "$API_BASE/repos/$fullName/zipball/$branch"
                        )
                    )
                }

                Result.success(user to repos)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun inspectRepo(repo: GitHubRepo): InspectedProject = withContext(Dispatchers.IO) {
        val entries = mutableListOf<ProjectEntry>()
        var hasManifest = false
        var hasGradle = false
        var hasIndexHtml = false
        var detectedPackage: String? = null
        var detectedAppName: String? = repo.name
        var detectedVersion: String? = "1.0.0"
        val warnings = mutableListOf<String>()

        try {
            val contentsUrl = "$API_BASE/repos/${repo.fullName}/contents?ref=${repo.defaultBranch}"
            val resp = client.newCall(buildRequest(contentsUrl).build()).execute()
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
                        lower == "package.json" || lower == "androidmanifest.xml"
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
                    if (lower == "index.html" || lower == "index.htm") hasIndexHtml = true
                }
            }

            val gradleText = fetchFileText(repo, "app/build.gradle.kts")
                ?: fetchFileText(repo, "app/build.gradle")
            if (gradleText != null) {
                hasGradle = true
                Regex("""applicationId\s*[=:]?\s*["']([a-zA-Z0-9_.]+)["']""").find(gradleText)?.let {
                    detectedPackage = it.groupValues[1]
                }
                Regex("""versionName\s*[=:]?\s*["']([^"']+)["']""").find(gradleText)?.let {
                    detectedVersion = it.groupValues[1]
                }
            }

            val manifestText = fetchFileText(repo, "app/src/main/AndroidManifest.xml")
            if (manifestText != null) {
                hasManifest = true
                if (detectedPackage == null) {
                    Regex("""package\s*=\s*["']([a-zA-Z0-9_.]+)["']""").find(manifestText)?.let {
                        detectedPackage = it.groupValues[1]
                    }
                }
            }

            val stringsText = fetchFileText(repo, "app/src/main/res/values/strings.xml")
            if (stringsText != null) {
                Regex("""<string\s+name\s*=\s*["']app_name["'][^>]*>([^<]+)</string>""").find(stringsText)?.let {
                    detectedAppName = it.groupValues[1].trim()
                }
            }

            if (hasIndexHtml) {
                fetchFileText(repo, "index.html")?.let { html ->
                    Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        .find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }?.let {
                            detectedAppName = it
                        }
                }
            }
        } catch (e: Exception) {
            warnings.add("Partial repo inspection: ${e.localizedMessage}")
        }

        if (detectedPackage == null) {
            warnings.add("Package name not detected — auto-generated or editable before building.")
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
            hasGitHubWorkflow = false,
            linkedRepo = repo,
            warnings = warnings
        )
    }

    suspend fun fetchRepoWebFiles(repo: GitHubRepo): Map<String, ByteArray> =
        withContext(Dispatchers.IO) {
            val out = LinkedHashMap<String, ByteArray>()
            try {
                val url = repo.zipballUrl.ifBlank {
                    "$API_BASE/repos/${repo.fullName}/zipball/${repo.defaultBranch}"
                }
                client.newCall(buildRequest(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext out
                    val stream = resp.body?.byteStream() ?: return@withContext out
                    var totalBytes = 0L
                    val maxTotalBytes = 80L * 1024L * 1024L
                    ZipInputStream(stream.buffered()).use { zis ->
                        var entry = zis.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                val normalized = entry.name.replace('\\', '/').trimStart('/')
                                val slashIdx = normalized.indexOf('/')
                                var rel = if (slashIdx >= 0) normalized.substring(slashIdx + 1) else normalized
                                while (rel.startsWith("./")) rel = rel.removePrefix("./")
                                val lower = rel.lowercase()
                                val skip = lower.startsWith(".git") ||
                                    lower.startsWith("node_modules/") ||
                                    lower.contains("/node_modules/") ||
                                    rel.contains("..")
                                if (rel.isNotBlank() && !skip && isWebAsset(lower)) {
                                    val bytes = zis.readBytes()
                                    if (totalBytes + bytes.size <= maxTotalBytes) {
                                        totalBytes += bytes.size
                                        out[rel] = bytes
                                    }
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

    private fun isWebAsset(lower: String): Boolean {
        return lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml") ||
            lower.endsWith(".css") || lower.endsWith(".js") || lower.endsWith(".mjs") ||
            lower.endsWith(".json") || lower.endsWith(".svg") || lower.endsWith(".png") ||
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".gif") ||
            lower.endsWith(".webp") || lower.endsWith(".ico") || lower.endsWith(".woff") ||
            lower.endsWith(".woff2") || lower.endsWith(".ttf") || lower.endsWith(".mp3") ||
            lower.endsWith(".mp4") || lower.endsWith(".ogg") || lower.endsWith(".wasm")
    }

    private fun fetchFileText(repo: GitHubRepo, path: String): String? {
        val url = "$API_BASE/repos/${repo.fullName}/contents/$path?ref=${repo.defaultBranch}"
        return try {
            client.newCall(buildRequest(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string().orEmpty())
                val content = json.optString("content").replace("\n", "")
                if (content.isBlank()) null else String(Base64.decode(content, Base64.DEFAULT), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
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
