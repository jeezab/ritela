package app.ritela.data

import android.content.Context
import app.ritela.BuildConfig
import app.ritela.RitelaApplication
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class LinkSession(
    private val session: ProfileSession,
    private val database: RitelaDatabase,
    private val context: Context
) {
    class Status(
        val owner: Boolean,
        val url: String?,
        val peer: PairInvitation?,
        val code: String?,
        val confirmed: Boolean,
        val closed: Boolean = false
    )
    private val lock = Mutex()
    private val repository get() = session.partner
    private val preferences get() = session.partnerPreferences
    private val relay get() = session.relay
    val current = MutableStateFlow<Status?>(null)
    data class ChatTarget(
        val id: String,
        val identity: String,
        val device: String,
        val review: Boolean = false
    )
    val openChat = MutableStateFlow<ChatTarget?>(null)
    val show = MutableStateFlow(false)
    fun matches(link: InviteLink) = active?.slot == link.slot
    private var active: InviteLink? = null
    private var owner = false
    private var firstUse = false
    private fun name(): String {
        val manager = (context as RitelaApplication).profiles
        check(manager.session.value.token == session.token)
        return manager.registry.profiles.value.first { it.id == session.profileId }.name
    }

    suspend fun restore() = lock.withLock {
        if (active != null) return@withLock
        val saved = preferences.pendingLink.first() ?: return@withLock
        val data = JSONObject(saved)
        active = InviteLink.restore(repository.identity(), data.getString("key"))
        owner = data.getBoolean("owner")
        firstUse = data.getBoolean("new")
        current.value =
            Status(
                owner,
                if (owner) active?.url(BuildConfig.RELAY_ORIGIN) else null,
                null,
                null,
                false
            )
    }

    suspend fun start(invite: InviteLink?) = lock.withLock {
        val link = invite ?: InviteLink.create()
        val previous = active
        if (previous != null) {
            require(invite == null || invite.slot == previous.slot)
            show.value = true
            return@withLock
        }
        val fresh = invite != null && isNew()
        val payload = link.offer(repository, name())
        val wrapped = link.wrap(repository.identity())
        relay.linkRequest(link.slot, if (invite == null) "create" else "join", payload)
        owner = invite == null
        firstUse = fresh
        preferences.keepLink(
            JSONObject().put("key", wrapped).put("owner", owner).put("new", fresh).toString()
        )
        active = link
        current.value =
            Status(
                owner,
                if (owner) link.url(BuildConfig.RELAY_ORIGIN) else null,
                null,
                null,
                false
            )
        show.value = true
    }

    private suspend fun isNew(): Boolean {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val mode = preferences.mode.first { it.ready || it.failed }
        return !mode.failed && !mode.show && !mode.recipient && mode.selected == null &&
            info.firstInstallTime == info.lastUpdateTime &&
            System.currentTimeMillis() - info.firstInstallTime in 0..86400000L &&
            repository.snapshot().contacts.isEmpty() && database.periods().snapshot().isEmpty() &&
            database.dayLogs().snapshot().isEmpty()
    }

    suspend fun refresh() = lock.withLock {
        val link = active ?: return@withLock
        val data = relay.linkRequest(link.slot)
        val state = data.getString("state")
        if (state == "closed") {
            current.value = Status(owner, null, null, null, false, true)
            return@withLock
        }
        if (state == "waiting") return@withLock
        require(state == "compare" || state == "connected")
        val peer = link.inspect(repository, data.getString("peer"))
        val code = repository.verificationCode(peer)
        val approved = data.getBoolean("confirmed")
        if (state == "connected") {
            check(approved && peer.confirmation != null)
            val stored = JSONObject(requireNotNull(preferences.pendingLink.first()))
            require(stored.getString("context") == peer.confirmation)
            val recipient = firstUse && isNew()
            name()
            repository.completeLink(link, peer)
            val contact = repository.snapshot().contacts.first {
                peer.identity in it.identities &&
                    !it.group
            }
            relay.retry()
            preferences.finishLink(contact.id, recipient)
            session.wakeAfterLink()
            active = null
            current.value = null
            show.value = false
            openChat.value = ChatTarget(contact.id, peer.identity, peer.device.id)
        } else {
            current.value = Status(owner, null, peer, code, approved)
        }
    }

    suspend fun confirm(status: Status) = lock.withLock {
        val link = requireNotNull(active)
        val peer = requireNotNull(status.peer)
        val visible = requireNotNull(current.value)
        require(
            visible.peer?.device == peer.device && visible.code == status.code && !visible.confirmed
        )
        val binding = pairingContext(repository.identity(), peer)
        val data = JSONObject(requireNotNull(preferences.pendingLink.first()))
        preferences.keepLink(data.put("context", binding).toString())
        relay.linkRequest(link.slot, "confirm", link.offer(repository, name(), peer))
        current.value = Status(owner, null, peer, status.code, true)
    }

    suspend fun cancel() = lock.withLock {
        val link = active ?: return@withLock
        if (current.value?.closed != true) relay.linkRequest(link.slot, "cancel")
        preferences.keepLink(null)
        active = null
        current.value = null
        show.value = false
    }
}
