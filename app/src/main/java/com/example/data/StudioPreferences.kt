package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "apk_studio_prefs")

data class StudioSettings(
    val isDarkMode: Boolean = true,
    val githubUsername: String = "",
    val githubToken: String = "",
    val buildServerUrl: String = "",
    val defaultPackagePrefix: String = "com.appstudio"
)

class StudioPreferences(private val context: Context) {

    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val GITHUB_USERNAME = stringPreferencesKey("github_username")
        val GITHUB_TOKEN = stringPreferencesKey("github_token")
        val BUILD_SERVER_URL = stringPreferencesKey("build_server_url")
        val DEFAULT_PACKAGE_PREFIX = stringPreferencesKey("default_package_prefix")
    }

    val settingsFlow: Flow<StudioSettings> = context.studioDataStore.data.map { prefs ->
        StudioSettings(
            isDarkMode = prefs[Keys.DARK_MODE] ?: true,
            githubUsername = prefs[Keys.GITHUB_USERNAME].orEmpty(),
            githubToken = prefs[Keys.GITHUB_TOKEN].orEmpty(),
            buildServerUrl = prefs[Keys.BUILD_SERVER_URL].orEmpty(),
            defaultPackagePrefix = prefs[Keys.DEFAULT_PACKAGE_PREFIX] ?: "com.appstudio"
        )
    }

    suspend fun setDarkMode(enabled: Boolean) {
        context.studioDataStore.edit { it[Keys.DARK_MODE] = enabled }
    }

    suspend fun saveGitHubCredentials(username: String, token: String) {
        context.studioDataStore.edit {
            it[Keys.GITHUB_USERNAME] = username.trim()
            it[Keys.GITHUB_TOKEN] = token.trim()
        }
    }

    suspend fun clearGitHubCredentials() {
        context.studioDataStore.edit {
            it.remove(Keys.GITHUB_USERNAME)
            it.remove(Keys.GITHUB_TOKEN)
        }
    }

    suspend fun saveBuildServerUrl(url: String) {
        context.studioDataStore.edit {
            it[Keys.BUILD_SERVER_URL] = url.trim().trimEnd('/')
        }
    }

    suspend fun saveDefaultPackagePrefix(prefix: String) {
        context.studioDataStore.edit {
            it[Keys.DEFAULT_PACKAGE_PREFIX] = prefix.trim().lowercase().trimEnd('.')
        }
    }
}
