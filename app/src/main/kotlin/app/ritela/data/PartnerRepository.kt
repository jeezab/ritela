package app.ritela.data

import androidx.room.withTransaction
import app.ritela.data.sync.ShareParts
import app.ritela.data.sync.SyncApplyRepository
import app.ritela.data.sync.SyncAuthorGrants
import app.ritela.data.sync.SyncCapabilityRow
import app.ritela.data.sync.SyncDraft
import app.ritela.data.sync.SyncEnvelopeCodec
import app.ritela.data.sync.SyncMessageOffer
import app.ritela.domain.Doodle
import app.ritela.domain.EstimatedCyclePhase
import app.ritela.domain.JournalLayout
import app.ritela.domain.PartnerDevice
import app.ritela.domain.PartnerDirectory
import app.ritela.domain.PartnerIdentity
import app.ritela.domain.ShareCategory
import app.ritela.domain.ShareScope
import app.ritela.domain.analyzeCycles
import app.ritela.domain.cycleSceneState
import app.ritela.domain.historySections
import app.ritela.domain.journalSelections
import app.ritela.domain.sync.SyncLimits
import app.ritela.domain.validJournalId
import java.security.KeyPair
import java.time.LocalDate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class PairInvitation(
    val name: String,
    val identity: String,
    val key: String,
    val device: PartnerDevice,
    val version: Int = 2,
    val confirmation: String? = null,
    val signedInvitation: String = "",
    val relayOffer: String? = null
)
data class ReceivedPartnerPacket(val message: PartnerMessage, val duplicate: Boolean)

/** Contacts/grants and inbox/outbox are scoped to the existing user's Room database. */
class PartnerRepository(
    private val database: RitelaDatabase,
    private val loadKeys: () -> LocalPartnerKeys,
    private val saveKeys: (LocalPartnerKeys) -> Unit,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val dao = database.partner()
    val directory = dao.directory().map {
        it?.let { PartnerCodec.directory(it.json) }
            ?: PartnerDirectory()
    }
    internal var relaySetup: (suspend (String, String, JSONObject) -> Unit)? = null
    internal var relayInvitation: (suspend (String, PairInvitation?) -> String)? = null
    internal var relayPairing: (suspend (PairInvitation) -> Unit)? = null
    internal var deliverPairing: (suspend (String, String) -> Unit)? = null
    private var shownName = ""

    fun rememberName(value: String) {
        if (value.isNotBlank()) shownName = value
    }
    internal var relayWake: (suspend () -> Unit)? = null
    internal var automaticIncoming: (suspend (String, String, JSONObject) -> Unit)? = null
    private val syncApply = SyncApplyRepository(database, ::validateData)
    private val syncMessages = app.ritela.data.sync.SyncMessageQueue(database)
    val messages = combine(dao.messages(), database.syncReceive().states()) { history, states ->
        history.map { message ->
            if (message.kind == "SYNC_CAPS" &&
                message.body.isNotEmpty() && JSONObject(message.body).has("authorRequest") &&
                !JSONObject(message.body).getJSONObject("authorRequest").optBoolean("renewal")
            ) {
                message.copy(kind = "SYNC_REQUEST")
            } else {
                message
            }
        } + states.map {
            PartnerMessage(
                "sync-projection:${it.identity}", it.identity, "", false, "SYNC_PROJECTION",
                it.received, it.received, it.snapshot, "", delivered = true, hiddenFromChat = true
            )
        }
    }

    /** Explicit manual exchange only; no network or automatic opt-in. */
    suspend fun prepareSyncCapabilities(identity: String, device: String): PartnerMessage =
        database.withTransaction {
            val remote = snapshot().identities.single { it.id == identity }.devices.single {
                it.id == device && it.enabled && it.mutualConfirmed
            }
            val context = "${remote.localNonce}:${remote.remoteNonce}"
            val previous = database.syncReceive().capability(identity, device)
            val capabilities = SyncEnvelopeCodec.capabilities()
                .put("senderNonce", remote.localNonce).put("recipientNonce", remote.remoteNonce)
            val result = prepare(identity, device, "SYNC_CAPS", capabilities)
            database.syncReceive().capability(
                SyncCapabilityRow(
                    identity,
                    device,
                    context,
                    true,
                    previous?.context == context && previous.accepted
                )
            )
            result
        }

    suspend fun prepareRelaySetup(
        identity: String,
        device: String,
        offer: JSONObject
    ): PartnerMessage = prepareRelayControl(identity, device, offer).first

    internal suspend fun prepareRelayControl(
        identity: String,
        device: String,
        offer: JSONObject,
        extra: JSONObject = JSONObject()
    ): Pair<PartnerMessage, JSONObject> = database.withTransaction {
        val remote = snapshot().identities.single { it.id == identity }.devices.single {
            it.id ==
                device
        }
        val payload = SyncEnvelopeCodec.capabilities().put("senderNonce", remote.localNonce)
            .put("recipientNonce", remote.remoteNonce).put("relay", offer)
        extra.keys().forEach { key ->
            require(key in setOf("authorRequest", "authorApproval", "connectionReply"))
            payload.put(key, extra.get(key))
        }
        val message = prepare(identity, device, "SYNC_CAPS", payload)
        val old = database.syncReceive().capability(identity, device)
        val context = "${remote.localNonce}:${remote.remoteNonce}"
        database.syncReceive().capability(
            SyncCapabilityRow(
                identity,
                device,
                context,
                true,
                old?.context == context && old.accepted
            )
        )
        message to payload
    }

    suspend fun initializeSyncAuthor(): String = SyncAuthorGrants(database).initialize(identity())

    suspend fun approveSyncAuthor(identity: String, grant: String) {
        database.withTransaction {
            syncApply.approveAuthor(
                snapshot().identities.single { it.id == identity && it.exchangeEnabled },
                grant
            )
        }
    }

    /** Encoder for the queue and explicit manual adapters; never invoked on profile open. */
    suspend fun encodeSyncDraft(draft: SyncDraft): ByteArray {
        val keys = identity()
        return database.withTransaction {
            requireSyncCapabilities(draft.peerIdentity, draft.peerDevice)
            val state = database.syncState().authorities().single()
            check(
                state.state == "ACTIVE" && state.ownerIdentity == keys.identityId &&
                    state.authorDevice == keys.deviceId
            )
            val content = SyncEnvelopeCodec.encode(
                draft,
                state.generation,
                requireNotNull(state.grantDigest)
            )
            val scope = PartnerCodec.scope(content.getJSONObject("scope"))
            require(
                scope.categories.isNotEmpty() && snapshot().identities.single {
                    it.id == draft.peerIdentity
                }.grants.permits(scope)
            )
            SyncEnvelopeCodec.decode(content)
            prepare(
                draft.peerIdentity,
                draft.peerDevice,
                "SYNC",
                content,
                packetId = draft.packetId
            ).envelope.toByteArray().also { require(it.size <= SyncLimits.ENVELOPE_BYTES) }
        }
    }

    private suspend fun requireSyncCapabilities(identity: String, device: String) {
        val remote = snapshot().identities.single { it.id == identity && it.exchangeEnabled }
            .devices.single { it.id == device && it.enabled && it.mutualConfirmed }
        val capability = database.syncReceive().capability(identity, device)
        check(
            capability != null && capability.offered && capability.accepted &&
                capability.context == "${remote.localNonce}:${remote.remoteNonce}"
        )
    }

    /** Keep the row ID to make re-import idempotent, even after contents were erased. */
    suspend fun deleteMessage(id: String, eraseSharedData: Boolean = false) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                database.withTransaction {
                    val message = requireNotNull(dao.message(id))
                    if (message.kind == "SYNC_CAPS" &&
                        message.body.isNotEmpty() &&
                        JSONObject(message.body).has("authorRequest")
                    ) {
                        dao.hide(id)
                        return@withTransaction
                    }
                    require(message.kind in setOf("DATA", "DOODLE"))
                    syncMessages.cancel(id)
                    rememberDoodle(message)
                    if (eraseSharedData || !message.hasSharedData()) dao.erase(id) else dao.hide(id)
                }
            }
        }
    private suspend fun rememberDoodle(message: PartnerMessage) {
        if (message.kind == "DOODLE" || (
                message.kind == "DATA" &&
                    message.body.isNotEmpty() && JSONObject(message.body).has("doodle")
                )
        ) {
            database.syncReceive().doodle(app.ritela.data.sync.SyncDoodleReceiptRow(message.id))
        }
    }
    suspend fun identity(): LocalPartnerKeys = withContext(Dispatchers.IO) { loadKeys() }
    private suspend fun automaticGrants(identity: String, chosen: ShareScope): ShareScope {
        var result = chosen
        for (link in database.syncState().links().filter {
            it.peerIdentity == identity &&
                it.automaticEnabled == 1 &&
                it.scopeJson != null
        }) {
            result =
                app.ritela.domain.PartnerSharing.union(
                    result,
                    PartnerCodec.scope(JSONObject(requireNotNull(link.scopeJson)))
                )
        }
        return result
    }
    suspend fun snapshot(): PartnerDirectory =
        dao.snapshot()?.let { PartnerCodec.directory(it.json) } ?: PartnerDirectory()
    private suspend fun mutate(
        afterSave: suspend () -> Unit = {},
        change: (PartnerDirectory) -> PartnerDirectory
    ) = mutex.withLock {
        database.withTransaction {
            dao.save(PartnerDirectoryRow(json = PartnerCodec.directory(change(snapshot()))))
            syncMessages.pending()
            afterSave()
        }
    }
    suspend fun invitation(name: String, target: PairInvitation? = null): String {
        rememberName(name)
        val keys = identity()
        val confirmed = target?.let { invite ->
            snapshot().identities.firstOrNull { it.id == invite.identity }?.devices
                ?.firstOrNull { it.id == invite.device.id && it.enabled }?.verificationContext
        }
        val invitation = keys.invitation(name, confirmed)
        return relayInvitation?.invoke(invitation, target) ?: invitation
    }
    suspend fun inspectInvitation(invitation: String): PairInvitation =
        withContext(Dispatchers.IO) {
            require(invitation.toByteArray().size <= PartnerInvitationFile.MAX_BYTES)
            val envelope = JSONObject(invitation)
            val raw = envelope.getString("body")
            val body = JSONObject(raw)
            val version = body.getInt("v")
            require(body.getString("format") == "ritela.pair" && version in 1..2)
            val key = body.getString("identity")
            val id = PartnerCrypto.id(key)
            val deviceId = body.getString("device").also {
                require(UUID.fromString(it).toString() == it)
            }
            val deviceKey = body.getString("key")
            val certificate = body.getString("certificate")
            val nonce = body.getString("nonce").also {
                require(UUID.fromString(it).toString() == it)
            }
            require(id != identity().identityId || deviceId != identity().deviceId)
            require(
                PartnerCrypto.verify(
                    PartnerCrypto.publicKey(key),
                    "$id:$deviceId:$deviceKey",
                    certificate
                )
            )
            require(
                PartnerCrypto.verify(
                    PartnerCrypto.publicKey(deviceKey, "EC"),
                    raw,
                    envelope.getString("signature")
                )
            )
            val name = body.getString("name").also { require(it.length in 1..80) }
            val known = snapshot().identities.firstOrNull { it.id == id }
            require(known == null || known.publicKey == key)
            known?.devices?.firstOrNull {
                it.id == deviceId
            }?.let { require(it.publicKey == deviceKey) }
            PairInvitation(
                name,
                id,
                key,
                PartnerDevice(deviceId, deviceKey, certificate, identity().nonce, nonce),
                version,
                body.optString("confirmed").takeIf { it.isNotEmpty() },
                invitation,
                body.optString("relay").takeIf { it.isNotEmpty() }
            )
        }

    /** Only explicit local consent creates trust; a signed full-context receipt proves peer consent. */
    suspend fun pair(invitation: PairInvitation) {
        require(!JSONObject(JSONObject(invitation.signedInvitation).getString("body")).has("link"))
        commitPair(invitation, true)
    }

    internal suspend fun completeLink(link: InviteLink, invitation: PairInvitation) {
        require(
            JSONObject(
                JSONObject(invitation.signedInvitation).getString("body")
            ).getString("link") ==
                link.slot
        )
        require(invitation.confirmation == pairingContext(identity(), invitation))
        commitPair(invitation, false)
    }

    private suspend fun commitPair(invitation: PairInvitation, sendReply: Boolean) {
        require(invitation == inspectInvitation(invitation.signedInvitation))
        require(invitation.version == 2)
        require(PartnerCrypto.id(invitation.key) == invitation.identity)
        require(
            PartnerCrypto.verify(
                PartnerCrypto.publicKey(invitation.key),
                "${invitation.identity}:${invitation.device.id}:${invitation.device.publicKey}",
                invitation.device.certificate
            )
        )
        val keys = identity()
        val nonce = keys.nonce
        val context = pairingContext(keys, invitation)
        require(invitation.confirmation == null || invitation.confirmation == context)
        mutate(afterSave = {
            if (!sendReply) {
                val offer = JSONObject(requireNotNull(invitation.relayOffer))
                require(!offer.has("setup"))
                requireNotNull(relayPairing).invoke(invitation)
            }
        }) { directory ->
            require(
                directory.identities.size < 64 ||
                    directory.identities.any { it.id == invitation.identity }
            )
            directory.add(
                PartnerIdentity(
                    invitation.identity,
                    invitation.key,
                    invitation.name,
                    listOf(
                        invitation.device.copy(
                            localNonce = nonce,
                            verificationContext = context,
                            mutualConfirmed =
                                invitation.confirmation == context
                        )
                    )
                )
            )
        }
        if (!sendReply) return
        relayPairing?.invoke(invitation)
        runCatching {
            val reply = invitation(shownName.ifBlank { invitation.name }, invitation)
            deliverPairing?.invoke(
                app.ritela.data.sync.pairingSlot(
                    invitation.device.id,
                    invitation.device.remoteNonce
                ),
                reply
            )
        }
    }

    /** A signed confirmation arrived over the internet. Trust starts only after it matches. */
    suspend fun acceptMailbox(raw: String) {
        val parsed = inspectInvitation(raw)
        if (parsed.confirmation == null) return
        val known = snapshot().identities.firstOrNull { it.id == parsed.identity }
            ?.devices?.firstOrNull { it.id == parsed.device.id && it.enabled }
        if (known == null || known.mutualConfirmed ||
            known.verificationContext != parsed.confirmation
        ) {
            return
        }
        pair(parsed)
    }

    suspend fun verificationCode(invitation: PairInvitation): String =
        pairingCode(pairingContext(identity(), invitation))

    /** Known devices are checked automatically, without resetting grants or creating duplicates. */
    suspend fun acceptKnown(invitation: PairInvitation): Boolean {
        val known =
            snapshot().identities.firstOrNull { it.id == invitation.identity && it.exchangeEnabled }
                ?: return false
        val device =
            known.devices.firstOrNull { it.id == invitation.device.id && it.enabled }
                ?: return false
        if (device.publicKey != invitation.device.publicKey ||
            device.remoteNonce != invitation.device.remoteNonce
        ) {
            return false
        }
        if (device.verificationContext == null) return device.mutualConfirmed
        if (device.verificationContext != pairingContext(identity(), invitation)) return false
        if (device.mutualConfirmed) {
            relayPairing?.invoke(invitation)
            return true
        }
        if (invitation.confirmation != device.verificationContext) return false
        pair(invitation)
        return true
    }

    suspend fun grant(identity: String, scope: ShareScope) = mutate { directory ->
        require(
            directory.identities.single { it.id == identity }.devices.any {
                it.enabled &&
                    it.mutualConfirmed
            }
        )
        directory.copy(
            identities = directory.identities.map {
                if (it.id == identity) it.copy(grants = scope.normalized()) else it
            }
        )
    }
    suspend fun enable(identity: String, value: Boolean) = mutate { directory ->
        directory.copy(
            identities = directory.identities.map {
                if (it.id == identity) it.copy(exchangeEnabled = value) else it
            }
        )
    }
    suspend fun enableDevice(identity: String, device: String, value: Boolean) {
        if (!value) {
            withContext(Dispatchers.IO) {
                saveKeys(loadKeys().copy(nonce = UUID.randomUUID().toString()))
            }
        }
        mutate { directory ->
            directory.copy(
                identities = directory.identities.map {
                    if (it.id ==
                        identity
                    ) {
                        it.copy(
                            devices = it.devices.map { d ->
                                if (d.id ==
                                    device
                                ) {
                                    require(!value || d.mutualConfirmed)
                                    d.copy(
                                        enabled = value,
                                        mutualConfirmed = if (value) d.mutualConfirmed else false
                                    )
                                } else {
                                    d
                                }
                            }
                        )
                    } else {
                        it
                    }
                }
            )
        }
    }
    suspend fun rename(contact: String, name: String) = mutate { directory ->
        require(name.trim().length in 1..80)
        require(directory.contacts.any { it.id == contact })
        directory.copy(
            contacts = directory.contacts.map {
                if (it.id == contact) it.copy(name = name.trim()) else it
            }
        )
    }
    suspend fun merge(a: String, b: String, name: String, group: Boolean) =
        mutate { it.merge(a, b, name, group) }
    suspend fun split(contact: String) = mutate { it.split(contact) }
    suspend fun remove(contact: String) {
        withContext(Dispatchers.IO) {
            saveKeys(loadKeys().copy(nonce = UUID.randomUUID().toString()))
        }
        mutate { it.remove(contact) }
    }
    suspend fun clearReceived(identity: String) {
        database.withTransaction {
            dao.clearReceived(identity)
            syncApply.clear(identity)
        }
    }

    suspend fun preview(scope: ShareScope): JSONObject = database.withTransaction {
        val selection = app.ritela.domain.PartnerSharing.outgoing(scope)
        val json = JSONObject().put("scope", PartnerCodec.scope(selection))
        val periods = database.periods().snapshot()
        val history = ShareCategory.PERIODS in selection.categories
        if (history) {
            val sharedPeriods = periods.filter { selection.includes(it.startDay) }
            json.put(
                "periods",
                JSONArray(
                    sharedPeriods.map {
                        JSONObject().put("id", it.id).put("start", it.startDay).put(
                            "end",
                            it.endDay ?: JSONObject.NULL
                        )
                            .put("updated", it.updatedAt)
                    }
                )
            )
        }
        if (ShareCategory.FORECASTS in selection.categories) {
            val analysis = analyzeCycles(periods.map { it.toPeriod() }, LocalDate.now())
            json.put(
                "forecasts",
                JSONArray(
                    analysis.forecasts.map {
                        JSONObject().put(
                            "start",
                            it.predictedStartDate.toEpochDay()
                        ).put("lower", it.lowerBound.toEpochDay())
                            .put(
                                "upper",
                                it.upperBound.toEpochDay()
                            ).put("ovulation", it.predictedStartDate.minusDays(14).toEpochDay())
                            .put("ovulationLower", it.lowerBound.minusDays(16).toEpochDay())
                            .put("ovulationUpper", it.upperBound.minusDays(10).toEpochDay())
                    }
                )
            )
            if (selection.includeCycle ||
                (history && periods.any { selection.includes(it.startDay) })
            ) {
                json.put(
                    "cycleDay",
                    analysis.cycleDay ?: JSONObject.NULL
                ).put("phase", cycleSceneState(analysis, LocalDate.now()).phase.name)
            }
            json.put("duration", analysis.periodDuration)
                .put("asOf", LocalDate.now().toEpochDay())
                .put("calculatedAt", System.currentTimeMillis())
                .put("algorithm", "ritela-local-1")
                .put(
                    "cycleLength",
                    analysis.forecasts.firstOrNull()?.cycleMedian ?: JSONObject.NULL
                )
        }
        val diary = ShareCategory.DIARY in selection.categories
        if (diary || ShareCategory.SECTIONS in selection.categories ||
            ShareCategory.TAGS in selection.categories
        ) {
            json.put(
                "days",
                JSONArray(
                    database.dayLogs().snapshot().mapNotNull { entity ->
                        if (!selection.includes(entity.day)) return@mapNotNull null
                        val log = entity.toLog()
                        val filtered = log.journalSelections().mapValues { (section, tags) ->
                            when {
                                diary ||
                                    (
                                        ShareCategory.SECTIONS in selection.categories &&
                                            section in selection.sections
                                        ) -> tags

                                ShareCategory.TAGS in selection.categories -> tags.intersect(
                                    selection.tags[section].orEmpty()
                                )

                                else -> emptySet()
                            }
                        }.filterValues { it.isNotEmpty() }
                        val note = if (diary ||
                            (
                                ShareCategory.SECTIONS in selection.categories &&
                                    "note" in selection.sections
                                )
                        ) {
                            log.note
                        } else {
                            ""
                        }
                        if (filtered.isEmpty() &&
                            note.isEmpty()
                        ) {
                            null
                        } else {
                            JSONObject().put("day", entity.day)
                                .put(
                                    "sections",
                                    JSONObject().apply {
                                        filtered.forEach { (id, tags) ->
                                            put(id, JSONArray(tags.toList()))
                                        }
                                    }
                                ).put("note", note)
                        }
                    }
                )
            )
            // Share only names needed for selected data, never unselected sensitive tag names.
            val layout =
                database.journal().snapshot()?.let { JournalCodec.decode(it.config) }
                    ?: JournalLayout()
            json.put(
                "labels",
                JSONObject().apply {
                    layout.historySections().forEach { section ->
                        if (diary || section.id in selection.sections ||
                            section.id in selection.tags
                        ) {
                            put(
                                section.id,
                                JSONObject().put("title", section.title).put(
                                    "tags",
                                    JSONObject().apply {
                                        section.tags.filter {
                                            diary || section.id in selection.sections ||
                                                it.id in selection.tags[section.id].orEmpty()
                                        }
                                            .forEach { put(it.id, it.title) }
                                    }
                                )
                            )
                        }
                    }
                }
            )
        }
        json
    }
    suspend fun prepareData(
        identity: String,
        device: String,
        selection: ShareScope
    ): PartnerMessage {
        val normalized = app.ritela.domain.PartnerSharing.outgoing(selection)
        require(normalized.categories.isNotEmpty())
        return prepare(identity, device, "DATA", preview(normalized), normalized)
    }
    suspend fun prepareDoodle(identity: String, device: String, doodle: Doodle): PartnerMessage =
        prepare(identity, device, "DOODLE", PartnerCodec.doodle(doodle), queueIntent = true)

    // Older receivers require a nonempty DATA scope. This is only a wire label:
    // never call preview(), change diary grants or remember a selection for chat text.
    suspend fun prepareText(identity: String, device: String, text: String): PartnerMessage {
        val note = app.ritela.domain.SavedDoodles.note(text)
        require(note.isNotBlank())
        return prepare(
            identity,
            device,
            "DATA",
            PartnerCodec.chatBody(note),
            queueIntent = true
        )
    }

    /** Called only after the user confirms the recipient and preview for this exchange. */
    suspend fun confirmData(
        identity: String,
        device: String,
        selection: ShareScope,
        note: String = "",
        doodle: Doodle? = null
    ): PartnerMessage = prepare(
        identity,
        device,
        "DATA",
        JSONObject(),
        selection,
        confirmed = true,
        note = note,
        doodle = doodle,
        queueIntent = true
    )
    private suspend fun prepare(
        identity: String,
        device: String,
        kind: String,
        content: JSONObject,
        selection: ShareScope? = null,
        confirmed: Boolean = false,
        note: String = "",
        doodle: Doodle? = null,
        packetId: String? = null,
        queueIntent: Boolean = false
    ): PartnerMessage = withContext(Dispatchers.IO) {
        run {
            database.withTransaction {
                val directory = snapshot()
                val contact = directory.identities.single { it.id == identity }
                check(contact.exchangeEnabled)
                val chosen = if (confirmed) {
                    val layout =
                        database.journal().snapshot()?.let { JournalCodec.decode(it.config) }
                            ?: JournalLayout()
                    app.ritela.domain.PartnerSharing.remembered(requireNotNull(selection), layout)
                        .also { require(it.categories.isNotEmpty()) }
                } else {
                    selection?.also { require(contact.grants.permits(it)) }
                }
                val payload = if (confirmed) {
                    preview(requireNotNull(chosen)).also { json ->
                        val text = app.ritela.domain.SavedDoodles.note(note)
                        if (text.isNotEmpty()) json.put("note", text)
                        doodle?.let { json.put("doodle", PartnerCodec.doodle(it)) }
                    }
                } else {
                    content
                }
                val remote = contact.devices.single {
                    it.id == device && it.enabled &&
                        it.mutualConfirmed
                }
                val keys = loadKeys()
                val id = packetId ?: UUID.randomUUID().toString()
                val created = now()
                val envelope = manualEnvelope(keys, contact, remote, kind, id, created, payload)
                val parts = if (kind == "DATA" || kind == "DOODLE") {
                    ShareParts.split(payload, id)?.takeIf { it.size > 1 }
                } else {
                    null
                }
                require(parts != null || envelope.toByteArray().size <= PartnerCrypto.MAX_PACKET)
                val storedEnvelope = if (envelope.toByteArray().size <= PartnerCrypto.MAX_PACKET) {
                    envelope
                } else {
                    ""
                }
                PartnerMessage(
                    id, identity, device, true, kind, created, created,
                    JSONObject(payload.toString()).apply {
                        if (kind ==
                            "SYNC_CAPS"
                        ) {
                            remove("relay")
                        }
                    }.toString(),
                    storedEnvelope
                ).also {
                    dao.insert(it)
                    rememberDoodle(it)
                    if (confirmed) {
                        dao.save(
                            PartnerDirectoryRow(
                                json = PartnerCodec.directory(
                                    directory.copy(
                                        identities = directory.identities.map { partner ->
                                            if (partner.id == identity) {
                                                partner.copy(
                                                    grants = automaticGrants(
                                                        identity,
                                                        requireNotNull(chosen)
                                                    ),
                                                    lastSelection = chosen
                                                )
                                            } else {
                                                partner
                                            }
                                        }
                                    )
                                )
                            )
                        )
                    }
                    if (queueIntent && parts != null && syncMessages.accepting(it, parts.size)) {
                        check(syncMessages.hold(it) == SyncMessageOffer.QUEUED)
                        for (part in parts) {
                            val partId = UUID.randomUUID().toString()
                            val partEnvelope = manualEnvelope(
                                keys,
                                contact,
                                remote,
                                kind,
                                partId,
                                created,
                                part
                            )
                            require(partEnvelope.toByteArray().size <= PartnerCrypto.MAX_PACKET)
                            val partMessage = PartnerMessage(
                                partId, identity, device, true, kind, created, created,
                                part.toString(), partEnvelope, hiddenFromChat = true
                            )
                            dao.insert(partMessage)
                            check(syncMessages.offer(partMessage) == SyncMessageOffer.QUEUED)
                        }
                    } else if (queueIntent) {
                        syncMessages.offer(it)
                    }
                }
            }
        }
    }

    private fun manualEnvelope(
        keys: LocalPartnerKeys,
        contact: PartnerIdentity,
        remote: PartnerDevice,
        kind: String,
        id: String,
        created: Long,
        payload: JSONObject
    ): String {
        val body = JSONObject().put("format", "ritela.partner").put("v", 1).put("id", id)
            .put("from", keys.identityId).put("device", keys.deviceId).put("to", contact.id)
            .put("targetDevice", remote.id).put("link", remote.remoteNonce).put("kind", kind)
            .put("created", created).put("content", payload).toString()
        val secret = PartnerCrypto.random(32)
        val iv = PartnerCrypto.random(12)
        val key = SecretKeySpec(secret, "AES")
        val wrapped = try {
            PartnerCrypto.wrap(PartnerCrypto.publicKey(contact.publicKey), secret)
        } finally {
            secret.fill(0)
        }
        val ciphertext = PartnerCrypto.crypt(
            Cipher.ENCRYPT_MODE,
            key,
            iv,
            "ritela.partner:1",
            body.toByteArray()
        )
        val header = JSONObject().put("format", "ritela.partner.encrypted").put("v", 1)
            .put("from", keys.identityId).put("device", keys.deviceId).put("to", contact.id)
            .put("targetDevice", remote.id).put("key", PartnerCrypto.b64(wrapped))
            .put("iv", PartnerCrypto.b64(iv)).put("data", PartnerCrypto.b64(ciphertext)).toString()
        return JSONObject().put("header", header).put(
            "signature",
            PartnerCrypto.sign(PartnerCrypto.privateKey(keys.devicePrivate, "EC"), header)
        ).toString()
    }

    suspend fun receive(bytes: ByteArray): ReceivedPartnerPacket = withContext(Dispatchers.IO) {
        mutex.withLock {
            require(bytes.size in 1..PartnerCrypto.MAX_PACKET)
            val envelope = JSONObject(bytes.toString(Charsets.UTF_8))
            val headerRaw = envelope.getString("header")
            val header = JSONObject(headerRaw)
            require(
                header.getString("format") == "ritela.partner.encrypted" && header.getInt("v") == 1
            )
            val keys = loadKeys()
            require(
                header.getString("to") == keys.identityId &&
                    header.getString("targetDevice") == keys.deviceId
            )
            database.withTransaction {
                val sender = snapshot().identities.single {
                    it.id == header.getString("from") &&
                        it.exchangeEnabled
                }
                val device = sender.devices.single {
                    it.id == header.getString("device") &&
                        it.enabled && it.mutualConfirmed
                }
                require(
                    PartnerCrypto.verify(
                        PartnerCrypto.publicKey(device.publicKey, "EC"),
                        headerRaw,
                        envelope.getString("signature")
                    )
                )
                val secret = PartnerCrypto.unwrap(
                    PartnerCrypto.privateKey(keys.identityPrivate),
                    PartnerCrypto.bytes(header.getString("key"))
                )
                val decrypted = try {
                    PartnerCrypto.crypt(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(secret, "AES"),
                        PartnerCrypto.bytes(header.getString("iv")),
                        "ritela.partner:1",
                        PartnerCrypto.bytes(header.getString("data"))
                    )
                } finally {
                    secret.fill(0)
                }
                val body = try {
                    JSONObject(decrypted.toString(Charsets.UTF_8))
                } finally {
                    decrypted.fill(0)
                }
                require(body.getString("format") == "ritela.partner" && body.getInt("v") == 1)
                listOf("from", "device", "to", "targetDevice").forEach {
                    require(body.getString(it) == header.getString(it))
                }
                require(body.getString("link") == device.localNonce)
                receiveAuthenticated(
                    sender,
                    device,
                    body.getString("id"),
                    body.getString("kind"),
                    body.getJSONObject("content"),
                    body.getLong("created"),
                    bytes,
                    bytes.toString(Charsets.UTF_8)
                )
            }
        }
    }

    private suspend fun receiveAuthenticated(
        sender: app.ritela.domain.PartnerIdentity,
        device: app.ritela.domain.PartnerDevice,
        id: String,
        kind: String,
        content: JSONObject,
        created: Long,
        bytes: ByteArray,
        stored: String
    ): ReceivedPartnerPacket {
        require(UUID.fromString(id).toString() == id)
        val digest = app.ritela.data.sync.SyncEnvelopeCodec.digest(
            app.ritela.data.sync.canonicalJson(
                JSONObject().put("kind", kind).put("created", created)
                    .put("content", content)
            ).toByteArray()
        )
        val previous = dao.message(id)
        val hpke = stored.startsWith("ritela.hpke:")
        val wireDigest = app.ritela.data.sync.SyncEnvelopeCodec.digest(bytes)
        if (previous != null) {
            require(
                !previous.outgoing && previous.identity == sender.id &&
                    previous.device == device.id &&
                    previous.kind == kind
            )
            if (previous.envelope.isNotEmpty() &&
                previous.envelope.startsWith("ritela.hpke:") == stored.startsWith("ritela.hpke:")
            ) {
                require(previous.envelope == stored)
            }
            val receipt = database.relay().received(id)
            if (receipt == null && kind == "SYNC" && !hpke) {
                require(database.syncReceive().packet(id)?.digest == wireDigest)
            }
            if (receipt !=
                null
            ) {
                require(
                    receipt.identity == sender.id && receipt.device == device.id &&
                        receipt.digest == digest
                )
                val oldWire = if (hpke) receipt.hpkeDigest else receipt.manualDigest
                require(oldWire == null || oldWire == wireDigest)
                if (oldWire == null) {
                    database.relay().received(
                        if (hpke) {
                            receipt.copy(hpkeDigest = wireDigest)
                        } else {
                            receipt.copy(manualDigest = wireDigest)
                        }
                    )
                }
            } else if (previous.body.isNotEmpty()) {
                require(
                    previous.created == created &&
                        app.ritela.data.sync.canonicalJson(JSONObject(previous.body)) ==
                        app.ritela.data.sync.canonicalJson(content)
                )
            }
            return ReceivedPartnerPacket(previous, true)
        }
        require(database.relay().received(id) == null)
        val keepDigest = database.relay().receivedCount() < 65536
        require(keepDigest || !stored.startsWith("ritela.hpke:"))
        require(kind in listOf("DATA", "DOODLE", "ACK", "OPENED", "SYNC_CAPS", "SYNC"))
        if (kind == "SYNC") {
            require(bytes.size <= SyncLimits.ENVELOPE_BYTES)
            requireSyncCapabilities(sender.id, device.id)
            automaticIncoming?.invoke(sender.id, device.id, content)
            // The live projection is separate from the conversation.
            syncApply.receive(id, sender.id, device.id, bytes, content, now())
        }
        if (kind == "DOODLE") PartnerCodec.doodle(content)
        if (kind == "DATA") validateData(content)
        if (kind == "SYNC_CAPS") {
            SyncEnvelopeCodec.validateCapabilities(content)
            app.ritela.data.sync.SyncControlValidation.validate(content, sender, device)
            require(
                content.getString("senderNonce") == device.remoteNonce &&
                    content.getString("recipientNonce") == device.localNonce
            )
            if (content.has(
                    "relay"
                )
            ) {
                requireNotNull(
                    relaySetup
                ).invoke(sender.id, device.id, content.getJSONObject("relay"))
            }
            val context = "${device.localNonce}:${device.remoteNonce}"
            val old = database.syncReceive().capability(sender.id, device.id)
            database.syncReceive().capability(
                SyncCapabilityRow(
                    sender.id,
                    device.id,
                    context,
                    old?.context == context && old.offered,
                    true
                )
            )
        }
        if (kind == "ACK" || kind == "OPENED") {
            val original = dao.message(content.getString("message"))
            require(
                original != null && original.outgoing && original.identity == sender.id &&
                    original.device == device.id
            )
            if (kind == "ACK" && original.kind == "SYNC") {
                val ids = content.getJSONArray("applied")
                require(ids.length() <= SyncLimits.ACK_IDS)
                for (i in 0 until ids.length()) {
                    val applied = requireNotNull(dao.message(ids.getString(i)))
                    require(
                        applied.outgoing && applied.kind == "SYNC" &&
                            applied.identity == sender.id && applied.device == device.id
                    )
                    dao.delivered(applied.id)
                    database.syncQueue().cancel(applied.id)
                }
            } else if (kind == "ACK") {
                dao.delivered(original.id)
                syncMessages.acknowledged(original.id, sender.id, device.id)
            } else {
                require(
                    original.kind == "DOODLE" ||
                        (
                            original.kind == "DATA" && original.body.isNotEmpty() &&
                                JSONObject(original.body).has("doodle")
                            ) ||
                        (
                            original.kind == "DATA" && original.body.isEmpty() &&
                                database.syncReceive().hasDoodle(original.id) == 1
                            )
                )
                dao.delivered(original.id)
                dao.opened(original.id)
                syncMessages.acknowledged(original.id, sender.id, device.id)
            }
        }
        val storedBody = JSONObject(content.toString()).apply {
            if (kind == "SYNC_CAPS") remove("relay")
        }
        val message =
            PartnerMessage(
                id, sender.id, device.id, false, kind,
                created.also {
                    require(it in 0..253402300799999L)
                },
                now(),
                storedBody.toString(),
                stored,
                delivered = true,
                hiddenFromChat = kind in setOf("DATA", "DOODLE") &&
                    ShareParts.transport(storedBody)
            )
        dao.insert(message)
        if (message.hiddenFromChat) assembleShare(sender, device, storedBody)
        if (keepDigest) {
            database.relay().received(
                app.ritela.data.sync.RelayReceivedRow(
                    id,
                    sender.id,
                    device.id,
                    digest,
                    manualDigest = wireDigest.takeUnless { hpke },
                    hpkeDigest = wireDigest.takeIf { hpke }
                )
            )
        }
        return ReceivedPartnerPacket(message, false)
    }

    suspend fun sealRelay(id: String, route: String, hpke: String): ByteArray {
        val message = retry(id)
        val local = identity()
        val remote = snapshot().identities.single { it.id == message.identity }.devices.single {
            it.id ==
                message.device
        }
        return app.ritela.data.sync.PartnerEnvelopeCrypto.seal(
            local,
            message.identity,
            message.device,
            remote.remoteNonce,
            route,
            id,
            hpke,
            JSONObject().put("kind", message.kind)
                .put("created", message.created).put("payload", JSONObject(message.body))
        )
    }

    suspend fun receiveRelay(
        keyset: com.google.crypto.tink.KeysetHandle,
        peer: String,
        route: String,
        id: String,
        bytes: ByteArray
    ): ReceivedPartnerPacket? = mutex.withLock {
        database.withTransaction {
            val sender = snapshot().identities.single { it.id == peer && it.exchangeEnabled }
            val value = app.ritela.data.sync.PartnerEnvelopeCrypto.open(
                keyset,
                identity(),
                sender,
                route,
                id,
                bytes
            )
            val device = sender.devices.single { it.id == value.getString("device") }
            val content = value.getJSONObject("content")
            // Drain legacy relay records without persisting, applying or issuing a delivery receipt.
            // Their transport page can also contain independent chat messages.
            if (content.getString("kind") == "SYNC" &&
                !content.getJSONObject("payload").getJSONObject("scope").has("since")
            ) {
                return@withTransaction null
            }
            receiveAuthenticated(
                sender,
                device,
                id,
                content.getString("kind"),
                content.getJSONObject("payload"),
                content.getLong("created"),
                bytes,
                "ritela.hpke:" + PartnerCrypto.b64(bytes)
            )
        }
    }

    suspend fun acknowledgement(message: PartnerMessage): PartnerMessage {
        require(!message.outgoing)
        val content = JSONObject().put("message", message.id)
        if (message.kind == "SYNC") {
            val own = database.syncReceive().packet(message.id)
            val applied = database.syncReceive().appliedIds(message.identity, message.device)
            val ids = if (own?.applied == 1) {
                (listOf(message.id) + applied).distinct().take(SyncLimits.ACK_IDS)
            } else {
                applied
            }
            content.put(
                "applied",
                org.json.JSONArray(ids)
            )
        }
        return database.withTransaction {
            val pending = syncMessages.pending().map { it.id }.toSet()
            val previous = dao.history(message.identity).firstOrNull {
                it.outgoing && it.kind == "ACK" && it.device == message.device &&
                    it.id in pending && !it.hiddenFromChat && it.envelope.isNotEmpty() &&
                    it.body == content.toString()
            }
            if (previous != null) {
                syncMessages.offer(previous)
                previous
            } else {
                prepare(message.identity, message.device, "ACK", content, queueIntent = true)
            }
        }
    }
    private val openingMutex = Mutex()
    suspend fun openDoodle(id: String, reply: Boolean = true): PartnerMessage? =
        openingMutex.withLock {
            // A file reply is optional. Bluetooth still returns ACK on the same connection.
            run {
                val message = dao.message(id) ?: error("Unknown doodle")
                require(
                    message.kind in setOf("DATA", "DOODLE") &&
                        !message.outgoing && message.body.isNotEmpty()
                )
                val content = JSONObject(message.body)
                val doodle = if (message.kind ==
                    "DATA"
                ) {
                    content.getJSONObject("doodle")
                } else {
                    content
                }
                require(
                    PartnerCodec.doodle(doodle).canOpen(
                        message.received,
                        now()
                    )
                )
                val previousReceipt = dao.history(message.identity).firstOrNull {
                    it.outgoing && it.kind == "OPENED" && it.body.isNotEmpty() &&
                        JSONObject(it.body).optString("message") == id
                }
                if (message.opened && (previousReceipt != null || !reply)) return@run null
                val contact = snapshot().identities.firstOrNull { it.id == message.identity }
                val canReply = reply && contact?.exchangeEnabled == true && contact.devices.any {
                    it.id == message.device && it.enabled && it.mutualConfirmed
                }
                val receipt = if (canReply) {
                    previousReceipt ?: prepare(
                        message.identity,
                        message.device,
                        "OPENED",
                        JSONObject().put("message", id),
                        queueIntent = true
                    )
                } else {
                    null
                }
                dao.opened(id)
                receipt
            }
        }
    suspend fun retry(id: String): PartnerMessage {
        val message = requireNotNull(dao.message(id))
        require(message.outgoing && !message.hiddenFromChat && message.envelope.isNotEmpty())
        val keys = identity()
        val header = JSONObject(JSONObject(message.envelope).getString("header"))
        require(
            header.getString("from") == keys.identityId &&
                header.getString("device") == keys.deviceId
        )
        val directory = snapshot()
        val identity = directory.identities.single {
            it.id == message.identity && it.exchangeEnabled
        }
        require(
            identity.devices.any {
                it.id == message.device && it.enabled && it.mutualConfirmed
            }
        )
        if (message.kind == "DATA") {
            val body = JSONObject(message.body)
            val scope = PartnerCodec.scope(body.getJSONObject("scope"))
            val chatOnly = PartnerCodec.isChatBody(body)
            require(chatOnly || identity.grants.permits(scope))
        }
        if (message.kind == "SYNC") {
            requireSyncCapabilities(message.identity, message.device)
            val author = database.syncState().authorities().single()
            val content = JSONObject(message.body)
            check(
                author.state == "ACTIVE" && author.authorDevice == keys.deviceId &&
                    author.ownerIdentity == keys.identityId &&
                    author.generation == content.getLong("generation") &&
                    author.grantDigest == content.getString("grant")
            )
            require(identity.grants.permits(PartnerCodec.scope(content.getJSONObject("scope"))))
            database.syncState().links().singleOrNull {
                it.peerIdentity == message.identity && it.peerDevice == message.device
            }?.let { require(it.scopeEpoch == content.getLong("epoch")) }
        }
        return message
    }
    suspend fun exportIdentity(password: CharArray): ByteArray = withContext(Dispatchers.IO) {
        try {
            val keys = loadKeys()
            val salt = PartnerCrypto.random(16)
            val iv = PartnerCrypto.random(12)
            val plain = JSONObject().put(
                "public",
                keys.identityPublic
            ).put("private", keys.identityPrivate).toString().toByteArray()
            val encrypted = try {
                PartnerCrypto.crypt(
                    Cipher.ENCRYPT_MODE,
                    PartnerCrypto.passwordKey(password, salt),
                    iv,
                    "ritela.identity:1",
                    plain
                )
            } finally {
                plain.fill(0)
            }
            JSONObject().put(
                "format",
                "ritela.identity"
            ).put("v", 1).put("salt", PartnerCrypto.b64(salt))
                .put(
                    "iv",
                    PartnerCrypto.b64(iv)
                ).put("data", PartnerCrypto.b64(encrypted)).toString().toByteArray()
        } finally {
            password.fill('\u0000')
        }
    }
    suspend fun restoreIdentity(bytes: ByteArray, password: CharArray) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    require(bytes.size <= 16000)
                    val json = JSONObject(bytes.toString(Charsets.UTF_8))
                    require(json.getString("format") == "ritela.identity" && json.getInt("v") == 1)
                    // Restoring requires a fresh profile to avoid orphaning live links.
                    require(snapshot().identities.isEmpty())
                    val plain = PartnerCrypto.crypt(
                        Cipher.DECRYPT_MODE,
                        PartnerCrypto.passwordKey(
                            password,
                            PartnerCrypto.bytes(json.getString("salt"))
                        ),
                        PartnerCrypto.bytes(json.getString("iv")),
                        "ritela.identity:1",
                        PartnerCrypto.bytes(json.getString("data"))
                    )
                    val restored = try {
                        JSONObject(plain.toString(Charsets.UTF_8))
                    } finally {
                        plain.fill(0)
                    }
                    val public = PartnerCrypto.publicKey(restored.getString("public"))
                    val private = PartnerCrypto.privateKey(restored.getString("private"))
                    require(
                        PartnerCrypto.verify(
                            public,
                            "restore",
                            PartnerCrypto.sign(private, "restore")
                        )
                    )
                    val replacement = LocalPartnerKeys.create(KeyPair(public, private))
                    // Persist the fence before changing the vault: a crash cannot bootstrap g=1
                    // from a restored identity. Manual v1 pairing/exchange remains available.
                    database.withTransaction {
                        database.syncState().ensureDefaults()
                        val authority = database.syncState().authorities().single()
                        require(authority.generation == 0L)
                        database.syncState().saveAuthority(
                            app.ritela.data.sync.SyncAuthorityRow(state = "RECOVERY_REQUIRED")
                        )
                    }
                    saveKeys(replacement)
                } finally {
                    password.fill('\u0000')
                }
            }
        }
    private suspend fun assembleShare(
        sender: PartnerIdentity,
        device: PartnerDevice,
        content: JSONObject
    ) {
        val batch = content.getString("batch")
        if (dao.message(batch) != null) return
        val expected = content.getInt("parts")
        val stored = dao.history(sender.id).filter { message ->
            !message.outgoing && message.device == device.id && message.hiddenFromChat &&
                message.body.isNotEmpty() && runCatching {
                    val body = JSONObject(message.body)
                    body.optString("batch") == batch && body.optInt("parts") == expected
                }.getOrDefault(false)
        }
        if (stored.map { JSONObject(it.body).getInt("part") }.toSet() !=
            (0 until expected).toSet()
        ) {
            return
        }
        val merged = ShareParts.merge(stored.map { JSONObject(it.body) })
        val kind = stored.map { it.kind }.toSet().single()
        if (kind == "DOODLE") {
            PartnerCodec.doodle(merged)
        } else {
            require(kind == "DATA")
            validateData(merged)
        }
        dao.insert(
            PartnerMessage(
                batch, sender.id, device.id, false, kind,
                stored.minOf { it.created }, now(), merged.toString(), "", delivered = true
            )
        )
    }

    private fun validateData(content: JSONObject) {
        val scope = PartnerCodec.scope(content.getJSONObject("scope"))
        require(scope.categories.isNotEmpty())
        fun day(value: Long) {
            require(value in -25567L..376199L)
        }
        content.optJSONArray("periods")?.let { array ->
            require(
                (ShareCategory.PERIODS in scope.categories && array.length() <= 10000) ||
                    (ShareCategory.FORECASTS in scope.categories && array.length() <= 1)
            )
            PartnerCodec.objects(array).forEach {
                UUID.fromString(it.getString("id"))
                day(it.getLong("start"))
                if (!it.isNull("end")) {
                    day(it.getLong("end"))
                    require(it.getLong("end") >= it.getLong("start"))
                }
                require(it.getLong("updated") >= 0)
            }
        }
        content.optJSONArray("days")?.let { array ->
            require(
                scope.categories.any {
                    it in
                        listOf(ShareCategory.DIARY, ShareCategory.SECTIONS, ShareCategory.TAGS)
                }
            )
            require(array.length() <= 10000)
            PartnerCodec.objects(array).forEach { entry ->
                day(entry.getLong("day"))
                require(entry.getString("note").length <= 5000)
                val sections = entry.getJSONObject("sections")
                require(sections.length() <= 64)
                sections.keys().asSequence().forEach { id ->
                    require(validJournalId(id))
                    val tags = PartnerCodec.strings(sections.getJSONArray(id))
                    require(tags.size <= 64 && tags.all(::validJournalId))
                }
            }
        }
        content.optJSONArray("forecasts")?.let { array ->
            require(ShareCategory.FORECASTS in scope.categories && array.length() <= 366)
            PartnerCodec.objects(array).forEach {
                listOf("start", "lower", "upper", "ovulation").forEach { key ->
                    day(it.getLong(key))
                }
                require(it.getLong("start") in it.getLong("lower")..it.getLong("upper"))
            }
        }
        content.optJSONObject("settings")?.let {
            require(ShareCategory.SETTINGS in scope.categories)
            require(it.getString("language") in listOf("system", "ru", "en"))
            ThemeMode.valueOf(it.getString("theme"))
        }
        if (content.has("batch")) {
            val count = content.getInt("parts")
            require(count in 2..10000 && content.getInt("part") in 0 until count)
            require(
                UUID.fromString(content.getString("batch")).toString() == content.getString("batch")
            )
        }
        if (content.has("note")) {
            require(
                content.getString("note").length in 1..app.ritela.domain.SavedDoodles.NOTE_LIMIT
            )
        }
        if (content.has("doodle")) PartnerCodec.doodle(content.getJSONObject("doodle"))
        require(
            content.keys().asSequence().all {
                it in setOf(
                    "scope", "periods", "days", "labels", "forecasts",
                    "cycleDay", "duration", "settings", "phase", "asOf",
                    "calculatedAt", "algorithm", "cycleLength", "note", "doodle",
                    "batch", "part", "parts"
                )
            }
        )
        content.optJSONObject("labels")?.let { labels ->
            require(labels.length() <= 64)
            labels.keys().asSequence().forEach { id ->
                require(validJournalId(id))
                val section = labels.getJSONObject(id)
                require(section.getString("title").length <= 200)
                val tags = section.getJSONObject("tags")
                require(tags.length() <= 64)
                tags.keys().asSequence().forEach { tag ->
                    require(validJournalId(tag) && tags.getString(tag).length <= 200)
                }
            }
        }
        if (content.has("phase")) EstimatedCyclePhase.valueOf(content.getString("phase"))
        if (content.has("asOf")) day(content.getLong("asOf"))
        if (content.has("duration")) require(content.getInt("duration") in 1..60)
        if (content.has("calculatedAt")) require(content.getLong("calculatedAt") >= 0)
        if (content.has("algorithm")) require(content.getString("algorithm").length in 1..80)
        if (!content.isNull("cycleLength")) require(content.getInt("cycleLength") in 1..400000)
        if (!content.isNull("cycleDay")) require(content.getLong("cycleDay") in 1..400000)
    }
}
