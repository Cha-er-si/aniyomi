package eu.kanade.tachiyomi.ui.more

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.repository.AuthRepository
import eu.kanade.domain.sync.CloudSyncJob
import eu.kanade.domain.sync.interactor.CloudSyncManager
import eu.kanade.domain.sync.model.SyncStatus
import eu.kanade.domain.sync.service.SyncPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.Screen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class AuthScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val screenModel = rememberScreenModel { AuthScreenModel(context.applicationContext) }
        val authState by screenModel.authState.collectAsState()
        val syncStatus by screenModel.syncStatus.collectAsState()
        val uiState by screenModel.uiState.collectAsState()

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = "Account",
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState()),
            ) {
                when (val state = authState) {
                    is AuthState.SignedOut -> {
                        SignedOutContent(
                            uiState = uiState,
                            onSignIn = screenModel::signIn,
                            onSignUp = screenModel::signUp,
                            onClearMessages = screenModel::clearMessages,
                        )
                    }

                    is AuthState.SignedIn -> {
                        SignedInContent(
                            displayName = state.user.displayName.orEmpty(),
                            email = state.user.email,
                            userId = state.user.id,
                            uiState = uiState,
                            syncStatus = syncStatus,
                            onUpdateProfile = screenModel::updateProfile,
                            onSyncIntervalChange = screenModel::setSyncInterval,
                            onSyncNow = screenModel::syncNow,
                            onSignOut = screenModel::signOut,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SignedOutContent(
    uiState: AuthUiState,
    onSignIn: (email: String, password: String) -> Unit,
    onSignUp: (email: String, password: String, displayName: String) -> Unit,
    onClearMessages: () -> Unit,
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    TabRow(selectedTabIndex = selectedTab) {
        Tab(
            selected = selectedTab == 0,
            onClick = {
                selectedTab = 0
                onClearMessages()
            },
            text = { Text("Sign in") },
        )
        Tab(
            selected = selectedTab == 1,
            onClick = {
                selectedTab = 1
                onClearMessages()
            },
            text = { Text("Sign up") },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (selectedTab == 1) {
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text("Display name (optional)") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = null,
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
                enabled = !uiState.isLoading,
            )
        }

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Email,
                    contentDescription = null,
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Next,
            ),
            modifier = Modifier.fillMaxWidth(),
            enabled = !uiState.isLoading,
        )

        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            singleLine = true,
            visualTransformation = if (passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = { passwordVisible = !passwordVisible }) {
                    Icon(
                        imageVector = if (passwordVisible) {
                            Icons.Outlined.VisibilityOff
                        } else {
                            Icons.Outlined.Visibility
                        },
                        contentDescription = if (passwordVisible) "Hide password" else "Show password",
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier.fillMaxWidth(),
            enabled = !uiState.isLoading,
        )

        if (uiState.errorMessage != null) {
            Text(
                text = uiState.errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = {
                if (selectedTab == 0) {
                    onSignIn(email, password)
                } else {
                    onSignUp(email, password, displayName)
                }
            },
            enabled = !uiState.isLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (uiState.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Text(if (selectedTab == 0) "Sign in" else "Create account")
            }
        }

        Text(
            text = "Sign in to sync your library, chapters, and reading history across devices.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SignedInContent(
    displayName: String,
    email: String,
    userId: String,
    uiState: AuthUiState,
    syncStatus: SyncStatus,
    onUpdateProfile: (String) -> Unit,
    onSyncIntervalChange: (Int) -> Unit,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
) {
    var editedName by remember(displayName) { mutableStateOf(displayName) }
    var showIntervalDialog by remember { mutableStateOf(false) }

    TextPreferenceWidget(
        title = displayName.ifBlank { email },
        subtitle = email,
        icon = Icons.Outlined.AccountCircle,
    )
    TextPreferenceWidget(
        title = "Account ID",
        subtitle = userId,
    )

    HorizontalDivider()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = editedName,
            onValueChange = { editedName = it },
            label = { Text("Display name") },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.Person,
                    contentDescription = null,
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            enabled = !uiState.isLoading,
        )

        if (uiState.errorMessage != null) {
            Text(
                text = uiState.errorMessage,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (uiState.infoMessage != null) {
            Text(
                text = uiState.infoMessage,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Button(
            onClick = { onUpdateProfile(editedName) },
            enabled = !uiState.isLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Save profile")
        }

        OutlinedButton(
            onClick = onSignOut,
            enabled = !uiState.isLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Sign out")
        }
    }

    HorizontalDivider()

    TextPreferenceWidget(
        title = "Cloud Sync",
        subtitle = formatLastSynced(uiState.lastSyncedAtEpochSeconds),
        icon = Icons.Outlined.CloudSync,
    )

    TextPreferenceWidget(
        title = "Automatic sync frequency",
        subtitle = formatSyncInterval(uiState.syncIntervalHours),
        onPreferenceClick = { showIntervalDialog = true },
    )

    if (showIntervalDialog) {
        AlertDialog(
            onDismissRequest = { showIntervalDialog = false },
            title = { Text("Automatic sync frequency") },
            text = {
                Column {
                    SYNC_INTERVAL_OPTIONS.forEach { (hours, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSyncIntervalChange(hours)
                                    showIntervalDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = uiState.syncIntervalHours == hours,
                                onClick = {
                                    onSyncIntervalChange(hours)
                                    showIntervalDialog = false
                                },
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showIntervalDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (syncStatus) {
            is SyncStatus.Error -> {
                Text(
                    text = syncStatus.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            is SyncStatus.Success -> {
                val r = syncStatus.result
                val prefsNote = if (r.preferencesSynced) ", prefs synced" else ""
                Text(
                    text = "Synced — Pulled ${r.totalPulled} · Pushed ${r.totalPushed} records\n" +
                        "Manga: pulled ${r.pulledMangas}/${r.pulledChapters}/${r.pulledHistory}, pushed ${r.pushedMangas}/${r.pushedChapters}/${r.pushedHistory}\n" +
                        "Anime: pulled ${r.pulledAnimes}/${r.pulledEpisodes}/${r.pulledAnimeHistory}, pushed ${r.pushedAnimes}/${r.pushedEpisodes}/${r.pushedAnimeHistory}\n" +
                        "Categories: pulled ${r.pulledMangaCategories + r.pulledAnimeCategories}, pushed ${r.pushedMangaCategories + r.pushedAnimeCategories}$prefsNote",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            else -> {}
        }

        Button(
            onClick = onSyncNow,
            enabled = syncStatus !is SyncStatus.Syncing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (syncStatus is SyncStatus.Syncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Text("Sync now")
            }
        }
    }
}

private val SYNC_INTERVAL_OPTIONS = listOf(
    0 to "Disabled",
    6 to "Every 6 hours",
    12 to "Every 12 hours",
    24 to "Daily",
    48 to "Every 2 days",
    168 to "Weekly",
)

private fun formatSyncInterval(hours: Int): String {
    return SYNC_INTERVAL_OPTIONS.firstOrNull { it.first == hours }?.second
        ?: "Every $hours hours"
}

private fun formatLastSynced(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Never synced"
    val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())
    return "Last synced: ${formatter.format(Instant.ofEpochSecond(epochSeconds))}"
}

private data class AuthUiState(
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val lastSyncedAtEpochSeconds: Long = 0L,
    val syncIntervalHours: Int = 0,
)

private class AuthScreenModel(
    private val context: Context,
    private val authRepository: AuthRepository = Injekt.get(),
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private val cloudSyncManager: CloudSyncManager = Injekt.get(),
) : ScreenModel {

    val authState: StateFlow<AuthState> = authRepository.state
    val syncStatus: StateFlow<SyncStatus> = cloudSyncManager.status

    private val _uiState = MutableStateFlow(
        AuthUiState(
            lastSyncedAtEpochSeconds = syncPreferences.lastSyncedAtEpochSeconds().get(),
            syncIntervalHours = syncPreferences.syncInterval().get(),
        ),
    )
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    fun setSyncInterval(hours: Int) {
        syncPreferences.syncInterval().set(hours)
        syncPreferences.autoSyncEnabled().set(hours > 0)
        _uiState.update { it.copy(syncIntervalHours = hours) }
        CloudSyncJob.setupTask(context, hours)
    }

    fun signIn(email: String, password: String) {
        screenModelScope.launchIO {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            val result = authRepository.signIn(email, password)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = result.exceptionOrNull()?.message,
                )
            }
            if (result.isSuccess) {
                CloudSyncJob.setupTask(context)
                syncNow()
            }
        }
    }

    fun signUp(email: String, password: String, displayName: String) {
        screenModelScope.launchIO {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            val result = authRepository.signUp(email, password, displayName.ifBlank { null })
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = result.exceptionOrNull()?.message,
                )
            }
            if (result.isSuccess) {
                CloudSyncJob.setupTask(context)
                syncNow()
            }
        }
    }

    fun updateProfile(displayName: String) {
        screenModelScope.launchIO {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            val result = authRepository.updateProfile(displayName.ifBlank { null })
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = result.exceptionOrNull()?.message,
                    infoMessage = if (result.isSuccess) "Profile updated." else null,
                )
            }
        }
    }

    fun syncNow() {
        screenModelScope.launchIO {
            cloudSyncManager.syncNow().onSuccess { result ->
                _uiState.update {
                    it.copy(lastSyncedAtEpochSeconds = result.syncedAtEpochSeconds)
                }
            }
        }
    }

    fun signOut() {
        screenModelScope.launchIO {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, infoMessage = null) }
            CloudSyncJob.cancelTask(context)
            val result = authRepository.signOut()
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = result.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }
}
