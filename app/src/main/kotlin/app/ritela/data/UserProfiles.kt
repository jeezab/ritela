package app.ritela.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import app.ritela.RitelaApplication
import app.ritela.ui.PeriodViewModel
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class UserProfile(val id: String, val name: String)

/** Identity only: each profile owns a separate database. */
class ProfileRegistry(private val preferences: SharedPreferences) {
    private val catalog = preferences.getString("catalog", null)?.let(::JSONObject)
        ?: JSONObject().put("active", FIRST_ID).put(
            "users",
            JSONArray().put(JSONObject().put("id", FIRST_ID).put("name", DEFAULT_NAME))
        ).also { persist(it.toString()) }
    private val users = MutableStateFlow(readUsers(catalog))
    val profiles = users.asStateFlow()
    private var pending = catalog.optJSONArray("deleted")?.let { values ->
        (0 until values.length()).map { values.getString(it) }
    } ?: emptyList()
    var activeId: String = catalog.getString("active")
        private set

    init {
        require(users.value.any { it.id == activeId })
        require(
            pending.all { id ->
                UUID.fromString(id).toString() == id && users.value.none { it.id == id }
            }
        )
        if (catalog.optInt("nameVersion", 0) == 0) {
            var name = DEFAULT_NAME
            var suffix = 2
            while (users.value.any { it.id != FIRST_ID && it.name.equals(name, true) }) {
                name = "$DEFAULT_NAME (${suffix++})"
            }
            write(
                users.value.map {
                    if (it.id == FIRST_ID && it.name == "Я") it.copy(name = name) else it
                },
                activeId
            )
        }
    }

    @Synchronized fun add(name: String): UserProfile {
        val profile = UserProfile(UUID.randomUUID().toString(), validName(name))
        write(users.value + profile, activeId)
        return profile
    }

    @Synchronized fun rename(id: String, name: String) {
        require(users.value.any { it.id == id })
        val value = validName(name, id)
        write(users.value.map { if (it.id == id) it.copy(name = value) else it }, activeId)
    }

    @Synchronized fun select(id: String) {
        require(users.value.any { it.id == id })
        write(users.value, id)
    }

    @Synchronized fun delete(id: String, replacement: UserProfile? = null) {
        require(users.value.any { it.id == id })
        val remaining = users.value.filterNot { it.id == id }
        val values = if (remaining.isEmpty()) {
            val fresh = requireNotNull(replacement)
            require(UUID.fromString(fresh.id).toString() == fresh.id && fresh.id != FIRST_ID)
            require(fresh.id != id && fresh.id !in pending && fresh.name == DEFAULT_NAME)
            listOf(fresh)
        } else {
            remaining
        }
        val selected = if (activeId == id) values.first().id else activeId
        write(values, selected, pending + id)
    }

    @Synchronized fun pendingDeletions(): List<String> = pending.toList()

    @Synchronized fun completeDeletion(id: String) {
        write(users.value, activeId, pending.filterNot { it == id })
    }

    private fun validName(name: String, excluding: String? = null): String {
        val value = name.trim()
        require(value.isNotEmpty() && value.length <= 80)
        require(users.value.none { it.id != excluding && it.name.equals(value, ignoreCase = true) })
        return value
    }

    private fun write(
        values: List<UserProfile>,
        active: String,
        deletions: List<String> = pending
    ) {
        val json = JSONObject().put("active", active).put("nameVersion", 1)
            .put("deleted", JSONArray(deletions)).put(
                "users",
                JSONArray().apply {
                    values.forEach { put(JSONObject().put("id", it.id).put("name", it.name)) }
                }
            )
        persist(json.toString())
        activeId = active
        pending = deletions
        users.value = values
    }

    // KTX edit returns Unit; switching must check the synchronous commit result.
    @android.annotation.SuppressLint("UseKtx")
    private fun persist(json: String) {
        val transaction = preferences.edit()
        transaction.putString("catalog", json)
        check(transaction.commit())
    }

    private fun readUsers(json: JSONObject): List<UserProfile> {
        val array = json.getJSONArray("users")
        return (0 until array.length()).map {
            val row = array.getJSONObject(it)
            UserProfile(row.getString("id"), row.getString("name")).also { profile ->
                require(UUID.fromString(profile.id).toString() == profile.id)
                require(profile.name.isNotBlank())
            }
        }.also { require(it.isNotEmpty() && it.map(UserProfile::id).distinct().size == it.size) }
    }

    companion object {
        const val DEFAULT_NAME = "qwerty"
        const val FIRST_ID = "00000000-0000-0000-0000-000000000001"
    }
}

private fun profileDatabaseName(id: String): String {
    require(UUID.fromString(id).toString() == id)
    return if (id == ProfileRegistry.FIRST_ID) "ritela.db" else "ritela-$id.db"
}

class ProfileSession(context: Context, val profileId: String) : ViewModelStoreOwner {
    val token = UUID.randomUUID().toString()
    override val viewModelStore = ViewModelStore()
    private val database = Room.databaseBuilder(
        context,
        RitelaDatabase::class.java,
        profileDatabaseName(profileId)
    ).addMigrations(
        RitelaDatabase.MIGRATION_1_2,
        RitelaDatabase.MIGRATION_2_3,
        RitelaDatabase.MIGRATION_3_4,
        RitelaDatabase.MIGRATION_4_5,
        RitelaDatabase.MIGRATION_5_6,
        RitelaDatabase.MIGRATION_6_7,
        RitelaDatabase.MIGRATION_7_8,
        RitelaDatabase.MIGRATION_8_9,
        RitelaDatabase.MIGRATION_9_10,
        RitelaDatabase.MIGRATION_10_11
    ).build()
    val periods = PeriodRepository(database.periods())
    val days = DayLogRepository(database.dayLogs())
    val journal = JournalRepository(database.journal())
    val settings = SettingsRepository(
        preferences = if (profileId == ProfileRegistry.FIRST_ID) {
            context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        } else {
            null
        },
        dao = database.profileSettings(),
        initialLanguage = if (profileId == ProfileRegistry.FIRST_ID &&
            Build.VERSION.SDK_INT >= 33
        ) {
            context.getSystemService(android.app.LocaleManager::class.java)
                .applicationLocales.toLanguageTags().substringBefore(',')
                .substringBefore('-').takeIf { it in listOf("ru", "en") } ?: "system"
        } else {
            "system"
        }
    )
    internal val invitationFlow by lazy {
        LinkSession(this, database, context.applicationContext)
    }
    val partnerPreferences = PartnerPreferences(context.applicationContext, profileId)
    val savedDoodles = SavedDoodleLibrary(context.applicationContext, profileId)

    @Volatile private var syncClosed = false
    val relay: app.ritela.data.sync.RelayRuntime by lazy {
        app.ritela.data.sync.RelayRuntime(context.applicationContext, profileId, database, {
            partner
        }, {
            !syncClosed &&
                context.getSharedPreferences(
                    "users",
                    Context.MODE_PRIVATE
                ).getString("catalog", null)
                    ?.let { JSONObject(it).optString("active") == profileId } == true
        }, app.ritela.BuildConfig.RELAY_ORIGIN).also {
            it.prepareAutomatic = { automaticSync.prepare() }
            it.authorizeAutomatic = { id -> automaticSync.authorized(id) }
            it.afterDelivery = { automaticSync.refreshReservations() }
            it.maintainConnections = { relayConnections.maintain() }
        }
    }
    private val syncScheduler by lazy {
        app.ritela.data.sync.SyncScheduler(context.applicationContext, profileId)
    }
    private val foregroundSync by lazy {
        app.ritela.data.sync.ForegroundSync(context.applicationContext, profileId, relay)
    }
    val syncChatVisible = MutableStateFlow(false)
    private val syncWake = kotlinx.coroutines.channels.Channel<Unit>(
        kotlinx.coroutines.channels.Channel.CONFLATED
    )
    fun syncInteraction() = foregroundSync.interacted()
    internal fun wakeAfterLink() {
        // The invitation dialog leaves composition as soon as the chat opens.
        syncWake.trySend(Unit)
    }
    suspend fun syncNow(retry: Boolean = false) {
        foregroundSync.interacted()
        if (retry) relay.retry()
        foregroundSync.send()
        foregroundSync.check()
    }
    suspend fun syncForeground() {
        syncChatVisible.collectLatest { chat ->
            while (!syncClosed) {
                val result = foregroundSync.check()
                val delay =
                    if (result ==
                        app.ritela.data.sync.RelayRun.MORE
                    ) {
                        1000L
                    } else {
                        foregroundSync.interval(chat)
                    }
                if (kotlinx.coroutines.withTimeoutOrNull(delay) {
                        syncWake.receive()
                        true
                    } ==
                    true
                ) {
                    foregroundSync.send()
                }
            }
        }
    }
    val syncSettings = app.ritela.data.sync.SyncSettingsRepository(database, { relay }) {
        relay.cancelRequests()
        syncScheduler.cancel()
    }
    private val partnerVault by lazy { PartnerKeyVault(context.applicationContext, profileId) }
    private val relayConnections by lazy {
        app.ritela.data.sync.RelayConnections(
            database,
            partner,
            relay,
            app.ritela.BuildConfig.RELAY_ORIGIN,
            {
                val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
                manager.getNetworkCapabilities(
                    manager.activeNetwork
                )?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) ==
                    true
            }
        )
    }
    val automaticSync by lazy {
        app.ritela.data.sync.AutomaticSync(database, partner, relay)
    }
    val partner: PartnerRepository by lazy {
        PartnerRepository(database, partnerVault::loadOrCreate, partnerVault::save).also {
            it.relaySetup = { peer, device, value -> relay.acceptSetup(peer, device, value) }
            it.relayInvitation =
                { invitation, target -> relayConnections.invitation(invitation, target) }
            it.relayPairing = { invitation -> relayConnections.accepted(invitation) }
            it.deliverPairing = { slot, body ->
                runCatching { relay.publishPairing(slot, body) }
            }
            it.relayWake = { syncNow() }
            it.automaticIncoming =
                { peer, device, content -> automaticSync.verifyIncoming(peer, device, content) }
        }
    }
    private val partnerKeyScope =
        CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val partnerKeyInitialization = partnerKeyScope.launch {
        try {
            partner.identity()
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: java.security.GeneralSecurityException) {
            // Own records remain usable; Partner reports a vault error when opened.
        } catch (_: java.io.IOException) {
            // Retry on explicit Partner use; never replace an unreadable identity.
        }
    }
    private val syncObservation = partnerKeyScope.launch {
        var previousAutomatic: String? = null
        database.invalidationTracker.createFlow(
            "sync_profile_state",
            "relay_config",
            "relay_routes",
            "relay_packets",
            "sync_message_intents",
            "sync_outbox",
            "sync_changes",
            "sync_links"
        ).map {
            val consent = database.syncState().profileStates().singleOrNull()?.internetEnabled == 1
            val config = database.relay().config()
            val configured = config != null
            Triple(
                consent && configured,
                database.relay().pendingIds() +
                    (if (config?.registered == false) listOf("registration") else emptyList()) +
                    (
                        if (database.syncState().links().any {
                                it.automaticEnabled == 1
                            }
                        ) {
                            listOf("auto:${database.syncJournal().watermark()}")
                        } else {
                            emptyList()
                        }
                        ),
                database.relay().routes().map {
                    it.route
                }
            )
        }.distinctUntilChanged().collect { signal ->
            if (signal.first && !syncClosed) {
                val automatic = signal.second.firstOrNull { it.startsWith("auto:") }
                if (automatic != previousAutomatic) {
                    previousAutomatic = automatic
                    syncWake.trySend(Unit)
                }
                syncScheduler.ensure(signal.second.isNotEmpty())
            } else if (!syncClosed &&
                database.relay().config() != null
            ) {
                relay.cancelRequests()
                syncScheduler.cancel()
            }
        }
    }
    val partnerActive = MutableStateFlow(false)
    val partnerModel by lazy {
        ViewModelProvider(
            this,
            viewModelFactory {
                initializer {
                    app.ritela.ui.PartnerViewModel(
                        context.applicationContext,
                        partner,
                        partnerActive,
                        { peer, device -> relay.prepareSetup(peer, device) },
                        {
                            val profiles = (context.applicationContext as RitelaApplication)
                                .profiles.registry.profiles.value
                            profiles.firstOrNull {
                                it.id ==
                                    profileId
                            }?.name
                                ?: "Ritela"
                        }
                    )
                }
            }
        )[app.ritela.ui.PartnerViewModel::class.java]
    }
    val backups = BackupRepository(database)
    val backupActive = MutableStateFlow(false)
    val model by lazy {
        ViewModelProvider(
            this,
            viewModelFactory {
                initializer { PeriodViewModel(periods, settings, days, journal) }
            }
        )[PeriodViewModel::class.java]
    }

    suspend fun close() {
        syncClosed = true
        syncObservation.cancel()
        syncObservation.join()
        relay.close()
        syncScheduler.cancel()
        withContext(Dispatchers.Main.immediate) { viewModelStore.clear() }
        settings.close()
        partnerKeyInitialization.cancel()
        partnerKeyInitialization.join()
        partnerKeyScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        partnerPreferences.close()
        withContext(Dispatchers.IO) { database.close() }
    }
}

class ProfileManager(private val context: Context) {
    val registry = ProfileRegistry(context.getSharedPreferences("users", Context.MODE_PRIVATE))
    private val active = MutableStateFlow(ProfileSession(context, registry.activeId))
    val session = active.asStateFlow()

    init {
        registry.profiles.value.firstOrNull { it.id == registry.activeId }?.name?.let {
            active.value.partner.rememberName(it)
        }
    }
    private val changing = MutableStateFlow(false)
    val switching = changing.asStateFlow()
    private val mutex = Mutex()

    init {
        if (registry.pendingDeletions().isNotEmpty()) {
            CoroutineScope(Dispatchers.IO).launch {
                mutex.withLock { runCatching { purgePending() } }
            }
        }
    }

    suspend fun delete(id: String) = mutex.withLock {
        val previous = active.value
        check(
            !previous.backupActive.value && !previous.partnerActive.value &&
                !previous.model.uiState.value.saving
        )
        val users = registry.profiles.value
        require(users.any { it.id == id })
        val remaining = users.filterNot { it.id == id }
        val replacement = if (remaining.isEmpty()) {
            UserProfile(UUID.randomUUID().toString(), ProfileRegistry.DEFAULT_NAME)
        } else {
            null
        }
        val target = remaining.firstOrNull() ?: requireNotNull(replacement)
        val deletingActive = previous.profileId == id
        changing.value = true
        var next: ProfileSession? = null
        try {
            if (deletingActive) {
                next = withContext(Dispatchers.IO) { ProfileSession(context, target.id) }
                next.settings.awaitReady()
            }
            check(
                !previous.backupActive.value && !previous.partnerActive.value &&
                    !previous.model.uiState.value.saving
            )
            withContext(kotlinx.coroutines.NonCancellable) {
                withContext(Dispatchers.IO) { registry.delete(id, replacement) }
                if (deletingActive) {
                    active.value = requireNotNull(next)
                    previous.close()
                }
                withContext(Dispatchers.IO) { purgePending() }
            }
        } catch (error: Exception) {
            if (active.value === previous) {
                withContext(kotlinx.coroutines.NonCancellable) { next?.close() }
            }
            throw error
        } finally {
            changing.value = false
        }
    }

    private fun purgePending() {
        registry.pendingDeletions().forEach { id ->
            check(id != active.value.profileId && registry.profiles.value.none { it.id == id })
            val name = profileDatabaseName(id)
            val path = context.getDatabasePath(name).canonicalFile
            check(path.parentFile == context.getDatabasePath("ritela.db").canonicalFile.parentFile)
            context.deleteDatabase(name)
            check(
                listOf("", "-wal", "-shm", "-journal").none {
                    java.io.File(path.path + it).exists()
                }
            )
            if (id == ProfileRegistry.FIRST_ID) {
                context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit(commit = true) {
                    clear()
                }
            }
            PartnerKeyVault.delete(context, id)
            app.ritela.data.sync.RelayKeyVault.delete(context, id)
            app.ritela.data.sync.ForegroundSync.clear(context, id)
            val savedDoodles = SavedDoodleLibrary.location(context, id)
            check(savedDoodles.parentFile == context.filesDir)
            check(!savedDoodles.exists() || savedDoodles.delete())
            val savedDoodleBackup = java.io.File(savedDoodles.path + ".bak")
            check(!savedDoodleBackup.exists() || savedDoodleBackup.delete())
            val partnerPrefs = java.io.File(
                context.filesDir,
                "datastore/partner-$id.preferences_pb"
            )
            check(!partnerPrefs.exists() || partnerPrefs.delete())
            val exchangeCache = java.io.File(context.cacheDir, "partner/$id").canonicalFile
            val cacheRoot = java.io.File(context.cacheDir, "partner").canonicalFile
            check(exchangeCache.parentFile == cacheRoot)
            if (exchangeCache.exists()) check(exchangeCache.deleteRecursively())
            registry.completeDeletion(id)
        }
    }

    suspend fun switchTo(id: String) = mutex.withLock {
        val previous = active.value
        if (previous.profileId == id) return@withLock
        check(
            !previous.backupActive.value && !previous.partnerActive.value &&
                !previous.model.uiState.value.saving
        )
        require(registry.profiles.value.any { it.id == id })
        changing.value = true
        var next: ProfileSession? = null
        try {
            next = withContext(Dispatchers.IO) { ProfileSession(context, id) }
            next.settings.awaitReady()
            check(
                !previous.backupActive.value && !previous.partnerActive.value &&
                    !previous.model.uiState.value.saving
            )
            withContext(kotlinx.coroutines.NonCancellable) {
                withContext(Dispatchers.IO) { registry.select(id) }
                active.value = requireNotNull(next)
                previous.close()
            }
        } catch (error: Exception) {
            if (active.value === previous) {
                withContext(kotlinx.coroutines.NonCancellable) { next?.close() }
            }
            throw error
        } finally {
            changing.value = false
        }
    }
}
