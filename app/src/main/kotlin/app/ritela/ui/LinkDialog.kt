package app.ritela.ui

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.ritela.R
import app.ritela.RitelaApplication
import app.ritela.data.ProfileSession
import app.ritela.data.sync.RelayHttpFailure
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LinkDialog(session: ProfileSession, visible: Boolean, chat: () -> Unit) {
    val flow = session.invitationFlow
    val target by flow.openChat.collectAsStateWithLifecycle()
    LaunchedEffect(target, visible) { if (target != null && visible) chat() }
    val request = LocalPartnerFileRequest.current ?: return
    val incoming by request.link.collectAsStateWithLifecycle()
    val shown by flow.show.collectAsStateWithLifecycle()
    val status by flow.current.collectAsStateWithLifecycle()
    var error by remember(session) { mutableStateOf<Int?>(null) }
    var progress by remember(session) { mutableStateOf<Int?>(null) }
    var retryDelay by remember(session) { mutableLongStateOf(0L) }
    var busy by remember(session) { mutableStateOf(false) }
    var restored by remember(session) { mutableStateOf(false) }
    suspend fun attempt(block: suspend () -> Unit) {
        try {
            withContext(Dispatchers.IO) { block() }
            error = null
            retryDelay = 0L
        } catch (e: CancellationException) {
            throw e
        } catch (failure: RelayHttpFailure) {
            retryDelay = failure.retryAfterMillis
            error = relayMessage(failure.reason)
        } catch (_: IOException) {
            error = R.string.sync_network
        } catch (_: Exception) {
            error = R.string.link_error
        }
    }
    LaunchedEffect(session) {
        attempt { flow.restore() }
        restored = true
        if (flow.current.value != null) flow.show.value = true
    }
    LaunchedEffect(incoming) { if (incoming != null) flow.show.value = true }
    if (!shown || !restored) return
    val current = status
    val context = LocalContext.current
    val profiles = (context.applicationContext as RitelaApplication).profiles.registry.profiles
        .collectAsStateWithLifecycle()
    val name = profiles.value.firstOrNull { it.id == session.profileId }?.name.orEmpty()
    val sync = syncSettingsState(session.syncSettings)
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val other = incoming?.let { current != null && !flow.matches(it) } == true
    LaunchedEffect(owner, current != null, current?.closed, sync.active, other) {
        if (current == null || current.closed || !sync.active || other) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (flow.current.value != null) {
                snapshotFlow { busy }.first { !it }
                if (flow.current.value == null) break
                attempt { flow.refresh() }
                delay(if (error != null) maxOf(12000L, retryDelay) else 5000L)
            }
        }
    }
    fun runAction(stage: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        progress = stage
        error = null
        scope.launch {
            try {
                attempt(block)
            } finally {
                progress = null
                busy = false
            }
        }
    }
    fun close() {
        if (!busy) {
            request.link.value = null
            flow.show.value = false
            error = null
        }
    }
    PartnerModal(
        stringResource(
            if (current?.owner == true ||
                (incoming == null && current == null)
            ) {
                R.string.link_invite
            } else {
                R.string.link_join
            }
        ),
        ::close
    ) {
        Text(stringResource(R.string.link_profile, name))
        val registration = (sync as? SyncSettingsLoad.Ready)?.value
        val message = when {
            sync == SyncSettingsLoad.Failed -> R.string.storage_error

            busy -> null

            error != null -> error

            !sync.active && registration?.relayProblem == true -> relayMessage(
                registration.relayError
            )

            else -> null
        }
        message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        progress?.let { Text(stringResource(it)) }
        when {
            other -> {
                Text(stringResource(R.string.link_other))
                Button({ request.link.value = null }) { Text(stringResource(R.string.link_close)) }
            }

            current?.closed == true -> Text(stringResource(R.string.link_closed))

            !sync.active || current == null -> {
                Text(
                    stringResource(
                        if (!sync.active) R.string.sync_consent else R.string.link_private
                    )
                )
                val invite = incoming
                Button({
                    val stage = if (invite ==
                        null
                    ) {
                        R.string.link_creating
                    } else {
                        R.string.link_joining
                    }
                    runAction(if (sync.active) stage else R.string.sync_connecting) {
                        if (!sync.active && !session.syncSettings.activate()) return@runAction
                        if (current == null) {
                            withContext(Dispatchers.Main.immediate) { progress = stage }
                            flow.start(invite)
                        }
                        request.link.compareAndSet(invite, null)
                    }
                }, Modifier.fillMaxWidth(), enabled = !busy && sync is SyncSettingsLoad.Ready) {
                    Text(
                        stringResource(
                            when {
                                !sync.active -> R.string.sync_consent_confirm
                                invite != null -> R.string.link_join
                                else -> R.string.link_invite
                            }
                        )
                    )
                }
            }

            current.url != null -> {
                Text(stringResource(R.string.link_wait))
                Button({
                    val send = Intent(
                        Intent.ACTION_SEND
                    ).setType("text/plain").putExtra(Intent.EXTRA_TEXT, current.url)
                    runCatching {
                        context.startActivity(Intent.createChooser(send, null))
                    }.onFailure {
                        error = R.string.link_error
                    }
                }, Modifier.fillMaxWidth(), enabled = !busy) {
                    Text(stringResource(R.string.link_share))
                }
            }

            current.peer != null -> {
                Text(current.peer.name, style = MaterialTheme.typography.titleLarge)
                Text(current.code.orEmpty(), style = MaterialTheme.typography.headlineMedium)
                Text(
                    stringResource(
                        if (current.confirmed) R.string.link_wait_ok else R.string.link_compare
                    )
                )
                if (!current.confirmed) {
                    Button({
                        runAction(R.string.link_confirming) { flow.confirm(current) }
                    }, Modifier.fillMaxWidth(), enabled = !busy) {
                        Text(stringResource(R.string.link_confirm))
                    }
                }
            }

            else -> if (message == null && !busy) {
                Text(stringResource(R.string.link_checking))
            }
        }
        if (!other &&
            current != null
        ) {
            TextButton({
                runAction(R.string.link_cancelling) {
                    flow.cancel()
                    request.link.value = null
                }
            }, enabled = !busy) {
                Text(
                    stringResource(
                        if (current.closed) R.string.link_close else R.string.link_cancel
                    )
                )
            }
        } else if (!other) {
            TextButton(::close, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        }
    }
}
