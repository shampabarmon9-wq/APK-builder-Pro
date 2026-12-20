package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ads.UnityAdsManager
import com.example.ads.UnityBannerAdBar
import com.example.data.BuildEngineMode
import com.example.ui.screens.*
import com.example.ui.theme.APKBuilderProTheme
import com.example.viewmodel.BuilderViewModel
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        UnityAdsManager.initialize(this)
        setContent {
            val viewModel: BuilderViewModel = viewModel()
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val snackbarHostState = remember { SnackbarHostState() }
            val lifecycleOwner = LocalLifecycleOwner.current

            LaunchedEffect(uiState.snackbarMessage) {
                val msg = uiState.snackbarMessage ?: return@LaunchedEffect
                snackbarHostState.showSnackbar(msg)
                viewModel.clearSnackbar()
            }

            // Show Unity Interstitial Ads periodically while the app is active in foreground
            LaunchedEffect(Unit) {
                delay(45_000L)
                while (true) {
                    if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                    }
                    delay(90_000L)
                }
            }

            APKBuilderProTheme(darkTheme = settings.isDarkMode) {
                val navController = rememberNavController()

                fun navigateTop(route: Any) {
                    navController.navigate(route) {
                        popUpTo(HomeRoute) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                    UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    Scaffold(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        snackbarHost = { SnackbarHost(snackbarHostState) },
                        containerColor = MaterialTheme.colorScheme.background
                    ) { _ ->
                        NavHost(
                            navController = navController,
                            startDestination = HomeRoute,
                            modifier = Modifier.fillMaxSize()
                        ) {
                            composable<HomeRoute> {
                                HomeScreen(
                                    uiState = uiState,
                                    settings = settings,
                                    onPickHtml = { uri -> viewModel.inspectLocalFile(uri, forceHtml = true) },
                                    onPickZip = { uri -> viewModel.inspectLocalFile(uri, forceHtml = false) },
                                    onClearProject = { viewModel.clearProject() },
                                    onOpenProjectConfig = { navController.navigate(ProjectConfigRoute) },
                                    onStartConvert = {
                                        if (uiState.projectConfig.isPackageNameValid ||
                                            uiState.selectedEngineMode == BuildEngineMode.EXPORT_BUNDLE
                                        ) {
                                            navController.navigate(BuildRoute)
                                            viewModel.startBuild {
                                                UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                                                navController.navigate(SuccessRoute) {
                                                    popUpTo(HomeRoute)
                                                }
                                            }
                                        } else {
                                            navController.navigate(ProjectConfigRoute)
                                        }
                                    },
                                    onOpenWebPreview = { navController.navigate(WebPreviewRoute) },
                                    onSelectEngineMode = { viewModel.selectEngineMode(it) },
                                    onOpenGitHub = { navigateTop(GitHubRoute) },
                                    onOpenExplorer = { navigateTop(ExplorerRoute) },
                                    onOpenLogs = { navigateTop(LogsRoute) },
                                    onOpenSettings = { navController.navigate(SettingsRoute) }
                                )
                            }

                            composable<GitHubRoute> {
                                GitHubScreen(
                                    uiState = uiState,
                                    settings = settings,
                                    onConnect = { u, t -> viewModel.connectGitHub(u, t) },
                                    onDisconnect = { viewModel.disconnectGitHub() },
                                    onQueryChange = { viewModel.updateGitHubQuery(it) },
                                    onSelectRepo = { repo ->
                                        viewModel.selectGitHubRepo(repo) {
                                            navController.navigate(ProjectConfigRoute)
                                        }
                                    },
                                    onOpenHome = { navigateTop(HomeRoute) },
                                    onOpenExplorer = { navigateTop(ExplorerRoute) },
                                    onOpenLogs = { navigateTop(LogsRoute) }
                                )
                            }

                            composable<ExplorerRoute> {
                                ExplorerScreen(
                                    uiState = uiState,
                                    onInspectEntry = { viewModel.inspectExplorerEntry(it) },
                                    onDismissPreview = { viewModel.dismissExplorerPreview() },
                                    onOpenConfig = { navController.navigate(ProjectConfigRoute) },
                                    onOpenHome = { navigateTop(HomeRoute) },
                                    onOpenGitHub = { navigateTop(GitHubRoute) },
                                    onOpenLogs = { navigateTop(LogsRoute) }
                                )
                            }

                            composable<ProjectConfigRoute> {
                                ProjectConfigScreen(
                                    uiState = uiState,
                                    settings = settings,
                                    onNavigateBack = { navController.popBackStack() },
                                    onUpdateConfig = { transform -> viewModel.updateProjectConfig(transform) },
                                    onSaveConfig = { viewModel.saveProjectConfig() },
                                    onSelectEngineMode = { viewModel.selectEngineMode(it) },
                                    onBuildAndroidApp = {
                                        navController.navigate(BuildRoute)
                                        viewModel.startBuild {
                                            UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                                            navController.navigate(SuccessRoute) {
                                                popUpTo(HomeRoute)
                                            }
                                        }
                                    },
                                    onOpenStudioSettings = { navController.navigate(SettingsRoute) }
                                )
                            }

                            composable<BuildRoute> {
                                BuildScreen(
                                    uiState = uiState,
                                    onNavigateBack = { navController.popBackStack() },
                                    onOpenSettings = { navController.navigate(SettingsRoute) },
                                    onOpenGitHub = { navigateTop(GitHubRoute) },
                                    onSwitchToExportBundle = {
                                        viewModel.selectEngineMode(BuildEngineMode.EXPORT_BUNDLE)
                                        viewModel.startBuild {
                                            UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                                            navController.navigate(SuccessRoute) {
                                                popUpTo(HomeRoute)
                                            }
                                        }
                                    },
                                    onRetryBuild = {
                                        viewModel.startBuild {
                                            UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                                            navController.navigate(SuccessRoute) {
                                                popUpTo(HomeRoute)
                                            }
                                        }
                                    }
                                )
                            }

                            composable<SuccessRoute> {
                                SuccessScreen(
                                    uiState = uiState,
                                    onNavigateHome = {
                                        UnityAdsManager.showInterstitialIfReady(this@MainActivity)
                                        navController.navigate(HomeRoute) {
                                            popUpTo(0)
                                        }
                                    }
                                )
                            }

                            composable<LogsRoute> {
                                LogsScreen(
                                    uiState = uiState,
                                    onClearHistory = { viewModel.clearBuildHistory() },
                                    onOpenHome = { navigateTop(HomeRoute) },
                                    onOpenGitHub = { navigateTop(GitHubRoute) },
                                    onOpenExplorer = { navigateTop(ExplorerRoute) }
                                )
                            }

                            composable<SettingsRoute> {
                                SettingsScreen(
                                    settings = settings,
                                    onNavigateBack = { navController.popBackStack() },
                                    onToggleDarkMode = { viewModel.setDarkMode(it) },
                                    onSaveServerUrl = { viewModel.saveBuildServerUrl(it) },
                                    onSavePackagePrefix = { viewModel.savePackagePrefix(it) },
                                    onOpenGitHub = { navigateTop(GitHubRoute) }
                                )
                            }

                            composable<WebPreviewRoute> {
                                WebPreviewScreen(
                                    uiState = uiState,
                                    onNavigateBack = { navController.popBackStack() },
                                    onOpenConfig = { navController.navigate(ProjectConfigRoute) }
                                )
                            }
                        }
                    }

                    // Persistent Unity Banner Ad (BP_Banner_Android) anchored at the very bottom of every screen
                    UnityBannerAdBar()
                }
            }
        }
    }
}
