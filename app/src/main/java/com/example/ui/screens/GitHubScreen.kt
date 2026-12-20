package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.GitHubRepo
import com.example.data.GitHubUser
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
    onSearchAccounts: (String) -> Unit,
    onSelectAccount: (GitHubUser) -> Unit,
    onAddSelectedAccount: () -> Unit,
    onRefreshAccount: (String) -> Unit,
    onDisconnect: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectRepo: (GitHubRepo) -> Unit,
    onOpenHome: () -> Unit,
    onOpenExplorer: () -> Unit,
    onOpenLogs: () -> Unit
) {
    var usernameInput by remember(settings.githubUsername) { mutableStateOf(settings.githubUsername) }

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
                        Text("GitHub Accounts", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = uiState.githubUser?.let { "@${it.login} • ${uiState.githubRepos.size} public repos" }
                                ?: "Search username & select account (No token needed)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (uiState.githubUser != null) {
                        IconButton(
                            onClick = { onRefreshAccount(uiState.githubUser.login) },
                            modifier = Modifier.testTag("github_refresh_button")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh Repositories")
                        }
                        IconButton(
                            onClick = onDisconnect,
                            modifier = Modifier.testTag("github_disconnect_button")
                        ) {
                            Icon(Icons.Filled.LinkOff, contentDescription = "Remove Account")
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
                // Step 1: Search GitHub Accounts by username (ZERO token required!)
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
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.PersonAdd,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Column {
                                Text("Find GitHub Account", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    "Enter a username to see matching accounts — no token required.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        OutlinedTextField(
                            value = usernameInput,
                            onValueChange = { usernameInput = it },
                            label = { Text("GitHub Username") },
                            placeholder = { Text("e.g. shampabarmon") },
                            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("github_username_input")
                        )

                        if (uiState.gitHubError != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = uiState.gitHubError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        GradientPrimaryButton(
                            text = if (uiState.isSearchingGitHub) "Searching..." else "Search Accounts",
                            icon = Icons.Filled.Search,
                            onClick = { onSearchAccounts(usernameInput) },
                            enabled = !uiState.isSearchingGitHub && usernameInput.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "github_search_button"
                        )
                    }
                }

                if (uiState.isSearchingGitHub || uiState.isLoadingGitHub) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }

                // Step 2: Matching accounts list — tap one to select, then click "Add Account"
                if (uiState.gitHubSearchResults.isNotEmpty()) {
                    item {
                        Text(
                            text = "Select Your Account (${uiState.gitHubSearchResults.size} found)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    items(uiState.gitHubSearchResults, key = { it.login }) { account ->
                        val isSelected = uiState.selectedSearchAccount?.login == account.login
                        StudioCard(
                            onClick = { onSelectAccount(account) },
                            borderColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("account_item_${account.login}")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AsyncImage(
                                    model = account.avatarUrl,
                                    contentDescription = "${account.login} avatar",
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .border(
                                            width = if (isSelected) 2.dp else 1.dp,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                            shape = CircleShape
                                        ),
                                    contentScale = ContentScale.Crop
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "@${account.login}",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = account.accountType,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMono),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = "Selected account",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(24.dp)
                                    )
                                } else {
                                    StatusPill("Tap", MaterialTheme.colorScheme.secondary)
                                }
                            }
                        }
                    }

                    // Step 3: Add Account button when user selects one
                    item {
                        val chosen = uiState.selectedSearchAccount
                        GradientPrimaryButton(
                            text = if (chosen != null) "Add Account (@${chosen.login})" else "Select an Account Above",
                            icon = Icons.Filled.PersonAdd,
                            onClick = onAddSelectedAccount,
                            enabled = chosen != null && !uiState.isLoadingGitHub,
                            modifier = Modifier.fillMaxWidth(),
                            testTag = "github_add_account_button"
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
                            StatusPill("On-Device Build", MaterialTheme.colorScheme.primary)
                        }
                    }
                }

                // Search bar for repos
                item {
                    OutlinedTextField(
                        value = uiState.gitHubRepoQuery,
                        onValueChange = onQueryChange,
                        placeholder = { Text("Search repositories...") },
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
                                text = "No public repositories found.",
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
                                    Text(
                                        text = repo.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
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
