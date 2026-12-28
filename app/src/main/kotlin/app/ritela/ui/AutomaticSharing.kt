package app.ritela.ui

import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ritela.R
import app.ritela.data.PartnerCodec
import app.ritela.data.PartnerMessage
import app.ritela.data.ProfileSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun AutomaticApproval(message: PartnerMessage) {
    val session = LocalProfileSession.current ?: return
    val request = remember(message.body) { JSONObject(message.body).getJSONObject("authorRequest") }
    val selection = remember(message.body) { PartnerCodec.scope(request.getJSONObject("scope")) }
    val formatter = PartnerFormatter(LocalResources.current)
    val scope = rememberCoroutineScope()
    val approved by remember(session, message.id) {
        session.automaticSync.approval(message.id)
    }.collectAsStateWithLifecycle(initialValue = false)
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Text(stringResource(R.string.sync_auto_request), style = MaterialTheme.typography.titleMedium)
    Text(formatter.access(selection))
    if (selection.since == null) {
        Text(stringResource(R.string.share_legacy))
        return
    }
    Text(
        if (selection.since ==
            -25567L
        ) {
            stringResource(R.string.share_all)
        } else {
            stringResource(R.string.share_since, formatter.date(selection.since))
        }
    )
    if (selection.includeCycle) Text(stringResource(R.string.share_current))
    if (selection.tags.isNotEmpty() || selection.sections.isNotEmpty()) {
        Text(
            stringResource(
                R.string.sync_auto_fields,
                selection.tags.values.sumOf { it.size } + selection.sections.size
            )
        )
    }
    if (message.outgoing) {
        Text(
            stringResource(
                if (approved) R.string.sync_auto_approved else R.string.sync_auto_waiting
            )
        )
        return
    }
    Text(
        stringResource(R.string.sync_auto_receive_consent),
        style = MaterialTheme.typography.bodySmall
    )
    Button(
        onClick = {
            working = true
            error = false
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        session.automaticSync.approve(message.id)
                        session.syncNow(retry = true)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = true
                } finally {
                    working = false
                }
            }
        },
        enabled = !working && !approved,
        modifier = Modifier.testTag(
            "sync-auto-approve-${message.id}"
        )
    ) {
        Text(
            stringResource(
                if (approved) R.string.sync_auto_approved else R.string.sync_auto_approve
            )
        )
    }
    if (error) {
        Text(
            stringResource(R.string.sync_problem_validation),
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
internal fun AutomaticSharingControls(peer: String, device: String) {
    val session = LocalProfileSession.current ?: return
    val links by session.automaticSync.links.collectAsStateWithLifecycle(initialValue = emptyList())
    val link = links.firstOrNull {
        it.peerIdentity == peer && it.peerDevice == device &&
            it.automaticEnabled == 1
    }
    if (link != null) {
        val scope = link.scopeJson?.let { PartnerCodec.scope(JSONObject(it)) }
        val formatter = PartnerFormatter(LocalResources.current)
        if (scope?.since == null) {
            Text(stringResource(R.string.share_review))
        } else {
            val messages by session.partner.messages.collectAsStateWithLifecycle(
                initialValue = emptyList()
            )
            val request = messages.firstOrNull {
                it.identity == peer && it.device == device &&
                    it.outgoing &&
                    it.kind == "SYNC_REQUEST" &&
                    JSONObject(it.body).getJSONObject("authorRequest").optLong("epoch") ==
                    link.scopeEpoch
            }
            val approved = request?.let {
                remember(session, it.id) {
                    session.automaticSync.approval(it.id)
                }.collectAsStateWithLifecycle(initialValue = false).value
            } == true
            Text(
                stringResource(
                    if (approved) R.string.sync_auto_active else R.string.sync_auto_waiting
                )
            )
            Text(formatter.access(scope))
            Text(
                if (scope.since ==
                    -25567L
                ) {
                    stringResource(R.string.share_all)
                } else {
                    stringResource(R.string.share_since, formatter.date(scope.since))
                }
            )
        }
        OutlinedButton(
            onClick = {
                session.partnerModel.run { session.automaticSync.pause(peer, device) }
            },
            modifier = Modifier.testTag("sync-auto-pause-$device")
        ) {
            Text(stringResource(R.string.sync_auto_pause))
        }
    }
}

@Composable
internal fun ReviewSharing(session: ProfileSession) {
    val reviewed by session.partnerPreferences.reviewedAccess.collectAsStateWithLifecycle(
        initialValue = true
    )
    val joining by session.invitationFlow.show.collectAsStateWithLifecycle()
    if (reviewed || joining) return
    val links by session.automaticSync.links.collectAsStateWithLifecycle(initialValue = emptyList())
    val legacy = links.filter {
        it.automaticEnabled == 1 && it.scopeJson?.let { raw ->
            PartnerCodec.scope(JSONObject(raw)).since
        } == null
    }
    if (legacy.isEmpty()) return
    val directory by session.partnerModel.directory.collectAsStateWithLifecycle()
    val contacts = directory.contacts.filter {
        !it.group &&
            legacy.any { row -> row.peerIdentity in it.identities }
    }
    if (contacts.isEmpty()) return
    fun later() {
        session.partnerModel.updatePreferences { session.partnerPreferences.acknowledgeReview() }
    }
    PartnerModal(stringResource(R.string.share_check), ::later) {
        Text(stringResource(R.string.share_review))
        contacts.forEach { contact ->
            TextButton({
                session.partnerModel.updatePreferences {
                    session.partnerPreferences.show(true)
                    session.partnerPreferences.select(contact.id)
                    val row = legacy.first { it.peerIdentity in contact.identities }
                    session.invitationFlow.openChat.value = app.ritela.data.LinkSession.ChatTarget(
                        contact.id,
                        row.peerIdentity,
                        row.peerDevice,
                        true
                    )
                    session.partnerPreferences.acknowledgeReview()
                }
            }) { Text(stringResource(R.string.share_review_contact, contact.name)) }
        }
        TextButton(::later) { Text(stringResource(R.string.share_later)) }
    }
}

@Composable
internal fun ActiveSharing(session: ProfileSession) {
    val links by session.automaticSync.links.collectAsStateWithLifecycle(initialValue = emptyList())
    val active = links.filter { it.automaticEnabled == 1 }
    if (active.isEmpty()) return
    val directory by session.partnerModel.directory.collectAsStateWithLifecycle()
    Text(stringResource(R.string.share_visibility), style = MaterialTheme.typography.bodySmall)
    active.forEach { row ->
        val contact = directory.identities.firstOrNull {
            it.id == row.peerIdentity
        } ?: return@forEach
        Text(contact.name, style = MaterialTheme.typography.titleMedium)
        AutomaticSharingControls(row.peerIdentity, row.peerDevice)
    }
}
