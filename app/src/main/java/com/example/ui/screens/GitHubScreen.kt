package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.GitHubRepo
import com.example.data.StudioSettings
import com.example.ui.components.GradientPrimaryButton
import com.example.ui.components.StatusPill
import com.example.ui.components.StudioBottomBar
import com.example.ui.components.StudioCard
import com.example.ui.components.StudioTab
import com.example.ui.theme.JetBrainsMono
import com.example.viewmodel.BuilderUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubScreen(
    uiState: BuilderUiState,
    settings: StudioSettings,
    onConnect: (String, String) -> Unit,
    onDisconnect: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectRepo: (GitHubRepo) -> Unit,
    onOpenHome: () -> Unit,
    onOpenExplorer: () -> Unit,
    onOpenLogs: () -> Unit
) {
    var usernameInput by remember(settings.githubUsername) { mutableStateOf(settings.githubUsername) }
    var tokenInput by remember(settings.githubToken) { mutableStateOf(settings.githubToken) }
    var showToken by remember { mutableStateOf(false) }

    val filteredRepos = remember(uiState.githubRepos, uiState.gitHubRepoQuery) {
        val q = uiState.gitHubRepoQuery.trim().lowercase()
        if (q.isEmpty()) uiState.githubRepos
        else uiState.githubRepos.filter {
            it.name.lowercase().contains(q) ||
                it.description.orEmpty().lowercase().contains(q) ||
                it.language.orEmpty().lowercase().contains(q)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("GitHub Projects", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = uiState.githubUser?.let { "@${it.login} • ${uiState.githubRepos.size} repos" }
                                ?: "Connect your profile to build repos",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (uiState.githubUser != null) {
                        IconButton(
                            onClick = { onConnect(uiState.githubUser.login, tokenInput) },
                            modifier = Modifier.testTag("github_refresh_button")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh Repositories")
                        }
                        IconButton(
                            onClick = onDisconnect,
                            modifier = Modifier.testTag("github_disconnect_button")
                        ) {
                            Icon(Icons.Filled.LinkOff, contentDescription = "Disconnect GitHub")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            StudioBottomBar(
                currentTab = StudioTab.GITHUB,
                hasProject = uiState.inspectedProject != null,
                repoCount = uiState.githubRepos.size,
                onSelectTab = { tab ->
                    when (tab) {
                        StudioTab.HOME -> onOpenHome()
                        StudioTab.GITHUB -> Unit
                        StudioTab.EXPLORER -> onOpenExplorer()
                        StudioTab.LOGS -> onOpenLogs()
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (uiState.githubUser == null) {
                item {
                    StudioCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Code,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                            }
                            Column {
                                Text("Connect GitHub Profile", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    "Load real repositories and build APKs with GitHub Actions",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        OutlinedTextField(
                            value = usernameInput,
                            onValueChange = { usernameInput = it },
                            label = { Text("GitHub Username") },
                            placeholder = { Text("e.g. octocat") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("github_username_input")
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it },
                            label = { Text("Personal Access Token (Optional)") },
                            placeholder = { Text("ghp_... for private repos & APK builds") },
                            singleLine = true,
                            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showToken = !showToken }) {
                                    Icon(
                                        imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = "Toggle token visibility"
                                    )
                                }
                            },
                            supportingText = {
                                Text("GitHub → Settings → Developer settings → Tokens (classic) with 'repo' & 'workflow' scopes to build real signed APKs.")
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("github_token_input")
                        )

                        if (uiState.gitHubError != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = uiState.gitHubError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        GradientPrimaryButton(
                            text = if (uiState.isLoadingGitHub) "Connecting..." else "Connect & Load Repos",
                            icon = Icons.Filled.Code,
                            onClick = { onConnect(usernameInput, tokenInput) },
                            enabled = !uiState.isLoadingGitHub && (usernameInput.isNotBlank() || tokenInput.isNotBlank()),
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "github_connect_button"
                        )
                    }
                }
            } else {
                // Connected Profile Header
                item {
                    val user = uiState.githubUser
                    StudioCard(borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            AsyncImage(
                                model = user.avatarUrl,
                                contentDescription = "GitHub Avatar",
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape),
                                contentScale = ContentScale.Crop
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = user.name ?: user.login,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "@${user.login}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (!user.bio.isNullOrBlank()) {
                                    Text(
                                        text = user.bio,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill("${uiState.githubRepos.size} Repos", MaterialTheme.colorScheme.primary)
                            StatusPill("${user.followers} Followers", MaterialTheme.colorScheme.secondary)
                            if (settings.githubToken.isNotBlank()) {
                                StatusPill("Token Active", MaterialTheme.colorScheme.primary)
                            } else {
                                StatusPill("Token Needed", MaterialTheme.colorScheme.tertiary)
                            }
                        }
                    }
                }

                // Inline Token Prompt when connected by username only (needed for real Cloud APK builds)
                if (settings.githubToken.isBlank()) {
                    item {
                        StudioCard(
                            borderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.65f),
                            containerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.08f)
                        ) {
                            Text(
                                text = "Add Token to Build Real APKs",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "GitHub → Settings → Developer settings → Personal access tokens → Tokens (classic) → tick 'repo' and 'workflow'.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = tokenInput,
                                onValueChange = { tokenInput = it },
                                label = { Text("GitHub Classic Token (ghp_...)") },
                                singleLine = true,
                                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { showToken = !showToken }) {
                                        Icon(
                                            imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                            contentDescription = "Toggle token visibility"
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("github_inline_token_input")
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            GradientPrimaryButton(
                                text = if (uiState.isLoadingGitHub) "Saving..." else "Save Token & Enable APK Builds",
                                icon = Icons.Filled.Build,
                                onClick = { onConnect(uiState.githubUser.login, tokenInput) },
                                enabled = !uiState.isLoadingGitHub && tokenInput.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                testTag = "github_save_inline_token_button"
                            )
                        }
                    }
                }

                // Search bar
                item {
                    OutlinedTextField(
                        value = uiState.gitHubRepoQuery,
                        onValueChange = onQueryChange,
                        placeholder = { Text("Search your repositories...") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (uiState.isLoadingGitHub) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (filteredRepos.isEmpty()) {
                    item {
                        StudioCard {
                            Text(
                                text = "No repositories match your search.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    items(filteredRepos, key = { it.id }) { repo ->
                        StudioCard(
                            onClick = { onSelectRepo(repo) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("repo_card_${repo.name}")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = repo.name,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (repo.isPrivate) {
                                            Icon(
                                                Icons.Filled.Lock,
                                                contentDescription = "Private Repo",
                                                tint = MaterialTheme.colorScheme.tertiary,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                    if (!repo.description.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = repo.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (!repo.language.isNullOrBlank()) {
                                        StatusPill(repo.language, MaterialTheme.colorScheme.secondary)
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(
                                            Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = repo.stargazersCount.toString(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { onSelectRepo(repo) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Build APK")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
