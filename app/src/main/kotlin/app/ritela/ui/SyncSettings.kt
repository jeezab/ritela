package app.ritela.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ritela.R
import app.ritela.RitelaApplication
import app.ritela.data.sync.SyncSettingsRepository
import app.ritela.data.sync.SyncSettingsSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun SyncSettings() {
    val manager = (LocalContext.current.applicationContext as RitelaApplication).profiles
    val active by manager.session.collectAsStateWithLifecycle()
    val session = LocalProfileSession.current ?: active
    val connection = syncSettingsState(session.syncSettings)
    var showing by rememberSaveable(session.token) { mutableStateOf(false) }
    SettingsGroup {
        SettingsRow(
            stringResource(R.string.sync_title),
            R.drawable.ic_shield,
            modifier = Modifier.testTag("sync-settings"),
            value = stringResource(
                when {
                    connection.active -> R.string.sync_internet_enabled
                    connection is SyncSettingsLoad.Ready -> R.string.sync_manual
                    else -> R.string.sync_settings_summary
                }
            )
        ) {
            showing = true
        }
    }
    if (showing) SyncSettingsDialog(session.syncSettings, onClose = { showing = false })
}

internal fun relayMessage(reason: String?): Int = when (reason) {
    "CLOCK_WINDOW" -> R.string.sync_clock

    "REGISTRATION_CAPACITY" -> R.string.sync_capacity

    "REGISTRATION_DISABLED" -> R.string.sync_unavailable

    "HTTP_429" -> R.string.sync_limit

    "NETWORK", "HTTP_408" -> R.string.sync_network

    "HTTP_401", "HTTP_403" -> R.string.sync_denied

    "HTTP_409" -> R.string.sync_conflict

    else -> if (reason?.startsWith("HTTP_5") ==
        true
    ) {
        R.string.sync_server
    } else {
        R.string.sync_connection_problem
    }
}

internal sealed interface SyncSettingsLoad {
    val active: Boolean
        get() = this is Ready && value.registered && value.internetRequested

    data object Loading : SyncSettingsLoad
    data object Failed : SyncSettingsLoad
    data class Ready(val value: SyncSettingsSnapshot) : SyncSettingsLoad
}

@Composable
internal fun syncSettingsState(repository: SyncSettingsRepository): SyncSettingsLoad {
    val flow = remember(repository) {
        repository.snapshots.map<SyncSettingsSnapshot, SyncSettingsLoad> {
            SyncSettingsLoad.Ready(it)
        }
            .catch { emit(SyncSettingsLoad.Failed) }
    }
    val state by flow.collectAsStateWithLifecycle(initialValue = SyncSettingsLoad.Loading)
    return state
}

@Composable
internal fun SyncSettingsDialog(repository: SyncSettingsRepository, onClose: () -> Unit) {
    val state = syncSettingsState(repository)
    var connecting by remember(repository) { mutableStateOf(false) }
    var working by remember(repository) { mutableStateOf(false) }
    var error by remember(repository) { mutableStateOf(false) }
    var activation by remember(repository) { mutableStateOf(false) }
    val active = state.active
    var disable by remember(repository) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun perform(action: suspend () -> Unit) {
        scope.launch {
            working = true
            error = false
            try {
                action()
            } catch (
                cancelled: CancellationException
            ) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                working = false
            }
        }
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler(onBack = onClose)
        HomeTheme {
            Column(
                Modifier.fillMaxSize().background(HomeColors.background).systemBarsPadding()
                    .verticalScroll(rememberScrollState()).padding(HomeSpacing.gutter)
                    .testTag("sync-settings-dialog"),
                verticalArrangement = Arrangement.spacedBy(HomeSpacing.gap)
            ) {
                TextButton(
                    onClick = onClose,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("sync-close")
                ) {
                    Text(stringResource(R.string.done))
                }
                Text(
                    stringResource(R.string.sync_title),
                    style = MaterialTheme.typography.headlineMedium
                )
                SettingsGroup {
                    Text(
                        stringResource(
                            if (active) R.string.sync_internet_enabled else R.string.sync_manual
                        ),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(stringResource(R.string.sync_manual_description))
                    OutlinedButton(
                        onClick = { activation = true },
                        enabled = repository.available && !active && !working,
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp).testTag("sync-internet-unavailable")
                    ) {
                        Text(
                            stringResource(
                                if (!repository.available) {
                                    R.string.sync_internet_unavailable
                                } else if (active) {
                                    R.string.sync_internet_enabled
                                } else {
                                    R.string.sync_internet_enable
                                }
                            )
                        )
                    }
                }
                if (connecting) Text(stringResource(R.string.sync_connecting))
                when (val loaded = state) {
                    SyncSettingsLoad.Loading -> Text(stringResource(R.string.loading))

                    SyncSettingsLoad.Failed -> Text(stringResource(R.string.storage_error))

                    is SyncSettingsLoad.Ready -> {
                        if (loaded.value.internetRequested) {
                            SettingsGroup {
                                Text(
                                    stringResource(
                                        if (!repository.available) {
                                            R.string.sync_permission_saved
                                        } else if (!loaded.value.registered) {
                                            R.string.sync_pending
                                        } else {
                                            R.string.sync_link_help
                                        }
                                    )
                                )
                                if (!connecting && loaded.value.relayProblem) {
                                    Text(
                                        stringResource(relayMessage(loaded.value.relayError))
                                    )
                                }
                                OutlinedButton(
                                    onClick = { disable = true },
                                    enabled = !working,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .testTag("sync-disable")
                                ) { Text(stringResource(R.string.sync_disable)) }
                            }
                        }
                    }
                }
                if (error) {
                    Text(
                        stringResource(R.string.storage_error),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                SettingsGroup {
                    Text(
                        stringResource(R.string.sync_privacy_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(stringResource(R.string.sync_privacy_future))
                    Text(stringResource(R.string.sync_privacy_relay))
                    Text(stringResource(R.string.sync_privacy_local))
                }
            }
            if (activation) {
                val dismissActivation = {
                    activation = false
                }
                PartnerModal(
                    stringResource(R.string.sync_internet_enable),
                    dismissActivation,
                    footer = {
                        Column {
                            TextButton(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .testTag("sync-activate-confirm"),
                                onClick = {
                                    activation = false
                                    perform {
                                        connecting = true
                                        try {
                                            repository.activate()
                                        } finally {
                                            connecting = false
                                        }
                                    }
                                }
                            ) { Text(stringResource(R.string.sync_consent_confirm)) }
                            TextButton(
                                onClick = dismissActivation,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) { Text(stringResource(R.string.cancel)) }
                        }
                    }
                ) {
                    Text(stringResource(R.string.sync_consent))
                }
            }
            if (disable) {
                AlertDialog(
                    onDismissRequest = { disable = false },
                    title = { Text(stringResource(R.string.sync_disable)) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(stringResource(R.string.sync_disable_confirmation))
                        }
                    },
                    confirmButton = {
                        TextButton(
                            enabled = !working,
                            modifier = Modifier.testTag(
                                "sync-confirm-action"
                            ),
                            onClick = {
                                disable = false
                                perform { repository.disable() }
                            }
                        ) { Text(stringResource(R.string.sync_confirm)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { disable = false }) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                )
            }
        }
    }
}
