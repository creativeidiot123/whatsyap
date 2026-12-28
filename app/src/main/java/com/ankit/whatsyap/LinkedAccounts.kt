package com.ankit.whatsyap

import android.app.Application
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal enum class LinkPhase {
    Empty, Opening, Pairing, Online, Offline, Cooling, Outdated, Stopping, Unlinked, LocalOnly, Blocked, Failed, Unavailable
}

// No credentials in the projection. Pairing material exists only until the next SDK event or expiry.
internal class LinkStatus(
    val phase: LinkPhase,
    val qr: WebState.Pairing? = null,
    val saved: Boolean = false,
    /** While cooling, when the wait ends. While linked, until when no new chat can be started. 0 for neither. */
    val until: Long = 0,
)

/** The accounts that are linked, in slot order. The first one needs no color to tell it apart. */
internal fun linkedInbox(slots: List<AccountState?>): List<AccountState> = slots.filterNotNull().mapIndexed { index, state ->
    if (index == 0) state.copy(account = state.account.copy(first = true)) else state
}

internal class LinkedAccounts(app: Application, private val scope: CoroutineScope, val host: WebHost) {
    private val slots = List(4) { LinkSlot(app, it, scope, host) }
    val accounts = combine(slots.map { it.inbox }) { states -> linkedInbox(states.asList()) }
    suspend fun restored(): Boolean {
        val phases = combine(slots.map { it.status }) { values -> values.map { it.phase } }
            .first { LinkPhase.Opening !in it }
        return phases.any { it in listOf(LinkPhase.Online, LinkPhase.Offline, LinkPhase.Cooling) }
    }
    val links = combine(slots.map { it.shown }) { it.toList() }
        .stateIn(scope, SharingStarted.Eagerly, slots.map { it.status.value })

    init {
        host.watch(accounts, combine(slots.map { it.phoneLinking }) { it.any { active -> active } })
        slots.forEach { it.open(restoreOnly = true) }
    }

    fun find(id: String) = slots.firstNotNullOfOrNull { it.writer?.takeIf { w -> w.account.id == id } }
    fun onlineSession(id: String): WebConnection? = slots.firstNotNullOfOrNull { it.onlineSession(id) }
    /** Also while it is offline, when only what is saved on this phone can be read. */
    fun session(id: String): WebConnection? = slots.firstNotNullOfOrNull { it.session(id) }
    /** Outlives the screen, because closing the app closes its chat too. */
    fun leaveChat(key: ThreadKey, wanted: () -> Boolean) {
        val followed = session(key.accountId)?.followed ?: return
        scope.launch { optionalWork("closed chat") { followed.leave(key.chatId, wanted) } }
    }
    /** For work started by a notification, when the process may only just be starting. */
    suspend fun awaitWriter(id: String): AccountWriter? {
        accounts.first { rows -> rows.any { it.account.id == id } }
        return find(id)
    }
    fun slotOf(id: String): Int? = slots.indexOfFirst { it.writer?.account?.id == id }.takeIf { it >= 0 }
    fun connect(index: Int, pairPhone: String? = null) = slots[index].open(restoreOnly = false, pairPhone = pairPhone)
    fun requestPairCode(index: Int, phone: String) = slots[index].requestPairCode(phone)
    fun cancelPairCode(index: Int) = slots[index].cancelPairCode()
    fun reconnect(index: Int) = slots[index].reconnect()
    fun cancel(index: Int) = slots[index].stop(unlink = false)
    fun unlink(index: Int) = slots[index].stop(unlink = true)
    fun remove(index: Int) = slots[index].remove()
}

// Lives beside session.db, so retiring a slot also retires its startup history.
// Count interrupted automatic opens only until the first readable inbox, even offline.
private class RestoreAttempts(directory: File) {
    private val marker = File(directory, "opening")

    fun begin(): Boolean {
        if (marker.length() >= 2) return false
        marker.appendBytes(byteArrayOf(1))
        return true
    }

    fun ready() {
        if (marker.exists()) check(marker.delete())
    }
}

// Request (up to 60s), code validity (180s), then the phone's confirmation (60s).
internal const val PHONE_LINK_LIMIT_MS = 300_000L

private const val MAX_FUTILE_SESSIONS = 3

// The application runs slot commands on Main. WebSession owns IO and shutdown.
internal class LinkSlot(
    private val app: Application,
    private val index: Int,
    private val scope: CoroutineScope,
    private val host: WebHost? = null,
    private val retire: suspend () -> Boolean = {
        withContext(Dispatchers.IO) { WebNative.retire(index, app.noBackupFilesDir.absolutePath) == 1 }
    },
    private val useSession: suspend (suspend (WebConnection) -> Unit) -> Unit = { block ->
        WebSession.use(app, index) { web -> withContext(Dispatchers.Main.immediate) { block(web) } }
    },
) {
    val status = MutableStateFlow(LinkStatus(LinkPhase.Empty))
    val inbox = MutableStateFlow<AccountState?>(null)
    /** The status with what only a linked account knows. */
    val shown = combine(status, inbox.map { it?.newChatsUntil ?: 0L }.distinctUntilChanged()) { link, until ->
        if (until > 0 && link.phase in listOf(LinkPhase.Online, LinkPhase.Offline)) LinkStatus(link.phase, saved = link.saved, until = until)
        else link
    }
    var writer: AccountWriter? = null
        private set
    private var activeWeb: WebConnection? = null
    fun session(id: String): WebConnection? = activeWeb?.takeIf { it.accountId == id }
    fun onlineSession(id: String): WebConnection? = session(id)?.takeIf { it.state.value == WebState.Online }

    private var pendingWeb: WebConnection? = null
    private var desiredPairPhone: String? = null
    private var pairJob: Job? = null
    // Keeps the process connected while the user types the code in WhatsApp. Once linked it stays
    // set until detach, so the service never has to restart from the background.
    val phoneLinking = MutableStateFlow(false)
    private var linkTimer: Job? = null
    private var hadAccount = false
    private var connected = false // This session reached WhatsApp at least once.
    private var job: Job? = null
    private var stop = CompletableDeferred<Boolean>()

    fun open(restoreOnly: Boolean, pairPhone: String? = null) {
        if (job?.isCompleted == false || status.value.phase !in
            listOf(LinkPhase.Empty, LinkPhase.Failed, LinkPhase.Unlinked, LinkPhase.LocalOnly)) return
        desiredPairPhone = if (restoreOnly) null else pairPhone
        status.value = LinkStatus(LinkPhase.Opening, saved = hadAccount)
        stop = CompletableDeferred()
        if (desiredPairPhone != null) holdPhoneLink()
        job = scope.launch {
            var outcome = LinkPhase.Empty
            try {
                val attempts = withContext(Dispatchers.IO) {
                    val directory = File(app.noBackupFilesDir, "web-$index")
                    if (restoreOnly && !File(directory, "session.db").isFile) return@withContext null
                    RestoreAttempts(directory).also { if (restoreOnly) check(it.begin()) }
                } ?: return@launch
                if (restoreOnly) hadAccount = true
                // If the SDK ended the driver for a timed restriction, hand back to its
                // admission gate. Never start a new pairing on recovery, and stop once
                // several sessions in a row ended without reaching WhatsApp.
                var resume = false
                var futile = 0
                do {
                    var endedDuringWait = false
                    connected = false
                    try {
                        useSession { web ->
                            if (!stop.isCompleted && (!(restoreOnly || resume) || web.state.value == WebState.Restored)) {
                                outcome = runSession(web, attempts, allowPairCode = !(restoreOnly || resume))
                                val exit = web.state.value as? WebState.Exited
                                endedDuringWait = exit != null && exit.until > SystemClock.now() &&
                                    exit.until != Long.MAX_VALUE
                            }
                        }
                    } catch (_: SlotBlocked) {
                        outcome = LinkPhase.Blocked
                    }
                    if (restoreOnly && outcome in listOf(LinkPhase.Blocked, LinkPhase.Empty, LinkPhase.Outdated)) {
                        // A known terminal response isn't an interrupted startup.
                        withContext(Dispatchers.IO) { optionalWork("restore cleanup") { attempts.ready() } }
                    }
                    futile = if (connected) 0 else futile + 1
                    if (!endedDuringWait || futile >= MAX_FUTILE_SESSIONS) break
                    resume = true
                    stop = CompletableDeferred()
                } while (true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                outcome = LinkPhase.Unavailable
            } catch (_: Exception) {
                outcome = LinkPhase.Failed
            } finally {
                if (outcome in listOf(LinkPhase.Empty, LinkPhase.Unlinked, LinkPhase.LocalOnly)) hadAccount = false
                val label = inbox.value?.account?.label ?: app.getString(R.string.link_account, index + 1)
                detach()
                status.value = LinkStatus(outcome, saved = hadAccount)
                if (outcome in listOf(LinkPhase.Unlinked, LinkPhase.LocalOnly)) MessageAlerts.forget(app, index)
                if (hadAccount && outcome in listOf(LinkPhase.Blocked, LinkPhase.Failed, LinkPhase.Outdated))
                    host?.accountStopped(index, label)
            }
        }
    }

    private suspend fun runSession(web: WebConnection, attempts: RestoreAttempts, allowPairCode: Boolean): LinkPhase = coroutineScope {
        check(web.start())
        val restored = web.state.value == WebState.Restored
        if (restored) hadAccount = true else pendingWeb = web
        val account = Account(web.accountId, app.getString(R.string.link_account, index + 1))
        val observer = launch {
            web.state.collect { state ->
                if (stop.isCompleted) return@collect
                when (state) {
                    WebState.Fresh, WebState.Waiting -> status.value = LinkStatus(LinkPhase.Opening, saved = hadAccount)
                    is WebState.Pairing -> {
                        if (state.pairCodeIssue != null) releasePhoneLink()
                        status.value = LinkStatus(LinkPhase.Pairing, state, saved = hadAccount)
                    }
                    WebState.Online, WebState.Restored, WebState.Offline, is WebState.Cooling -> {
                        if (state is WebState.Cooling && !state.paired) {
                            status.value = LinkStatus(LinkPhase.Cooling, saved = hadAccount, until = state.until)
                            return@collect
                        }
                        if (writer == null) {
                            hadAccount = true
                            pendingWeb = null
                            desiredPairPhone = null
                            pairJob?.cancel()
                            pairJob = null
                            linkTimer?.cancel()
                            val session = AccountWriter(account, web.store, SystemClock, web, this, web::alias)
                            writer = session
                            activeWeb = web
                            launch { web.deliverMessages() }
                            launch { web.deliverStatuses() }
                            launch { web.deliverReads() }
                            launch { web.matchNames() }
                            launch { observeInbox(web, account, attempts) }
                            host?.let { launch { it.observe(web, session) } }
                        }
                        if (state == WebState.Online) {
                            connected = true
                            host?.accountRecovered(index)
                        }
                        status.value = LinkStatus(when (state) {
                            WebState.Online -> LinkPhase.Online
                            is WebState.Cooling -> LinkPhase.Cooling
                            else -> LinkPhase.Offline
                        }, saved = true, until = (state as? WebState.Cooling)?.until ?: 0)
                    }
                    else -> stop.complete(false)
                }
            }
        }
        val initialPhone = if (allowPairCode && !restored) desiredPairPhone else null
        if (initialPhone != null) {
            launchPairAction("pair code") { it.pairCode(initialPhone) }
        }
        val unlink = stop.await()
        detach()
        observer.cancelAndJoin()
        if (!unlink) return@coroutineScope when (web.state.value) {
            is WebState.Restricted -> LinkPhase.Blocked
            WebState.Outdated -> LinkPhase.Outdated
            WebState.StorageFailure, WebState.PairFailed, WebState.Closed, is WebState.Exited -> LinkPhase.Failed
            else -> LinkPhase.Empty
        }
        val ended = web.unlink()
        if (ended != Shutdown.Failed) host?.accountUnlinked(index)
        when (ended) {
            Shutdown.Closed -> LinkPhase.Unlinked
            Shutdown.LocalOnly -> LinkPhase.LocalOnly
            Shutdown.Failed -> LinkPhase.Failed
        }
    }

    private suspend fun observeInbox(web: WebConnection, account: Account, attempts: RestoreAttempts) {
        var first = true
        combine(
            web.store.summaries(),
            web.store.appearance(),
            web.state,
            web.store.statuses(),
            web.store.contacts().distinctUntilChanged().map(::ContactBook).flowOn(Dispatchers.Default),
        ) { rows, look, state, statuses, contacts ->
            val display = look?.let { account.copy(label = it.label, color = it.color) } ?: account
            AccountState(display, state == WebState.Online, rows, statuses, contacts = contacts)
        }.combine(web.exits?.states ?: flowOf(emptyMap())) { accountState, exits ->
            accountState.copy(exits = exits)
        }.combine(web.newChatsUntil.untilOver()) { accountState, until ->
            accountState.copy(newChatsUntil = until)
        }.collect {
            if (first) {
                withContext(Dispatchers.IO) { attempts.ready() }
                first = false
            }
            if (!stop.isCompleted) inbox.value = it
        }
    }

    private fun detach() {
        writer = null
        activeWeb = null
        pendingWeb = null
        desiredPairPhone = null
        pairJob?.cancel()
        pairJob = null
        inbox.value = null
        releasePhoneLink()
    }

    private fun holdPhoneLink() {
        linkTimer?.cancel()
        phoneLinking.value = true
        linkTimer = scope.launch {
            delay(PHONE_LINK_LIMIT_MS)
            phoneLinking.value = false
        }
    }

    private fun releasePhoneLink() {
        linkTimer?.cancel()
        linkTimer = null
        phoneLinking.value = false
    }

    private fun launchPairAction(name: String, block: suspend (WebConnection) -> Unit) {
        val web = pendingWeb ?: return
        if (writer != null || stop.isCompleted) return
        val previous = pairJob
        pairJob = scope.launch {
            previous?.cancelAndJoin()
            if (pendingWeb !== web || writer != null || stop.isCompleted) return@launch
            optionalWork(name) { block(web) }
        }
    }

    fun requestPairCode(phone: String) {
        if (writer != null || stop.isCompleted) return
        desiredPairPhone = phone
        if (job?.isActive == true) holdPhoneLink()
        launchPairAction("pair code") { it.pairCode(phone) }
    }

    fun cancelPairCode() {
        if (writer != null || stop.isCompleted) return
        desiredPairPhone = null
        releasePhoneLink()
        launchPairAction("cancel pair code") { it.cancelPairCode() }
    }

    fun reconnect() {
        val web = activeWeb ?: return
        scope.launch { optionalWork("reconnect") { web.network(2) } }
    }

    // A logged-out store can't be unlinked or reopened. Retiring it lets this slot link again.
    fun remove() {
        if (job?.isCompleted == false || status.value.phase != LinkPhase.Blocked) return
        status.value = LinkStatus(LinkPhase.Stopping)
        job = scope.launch {
            var removed = false
            try {
                removed = retire()
                if (removed) host?.accountUnlinked(index)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
            } catch (_: Exception) {
            } finally {
                if (removed) hadAccount = false
                status.value = LinkStatus(if (removed) LinkPhase.Empty else LinkPhase.Blocked, saved = hadAccount)
            }
        }
    }

    fun stop(unlink: Boolean) {
        if (job?.isActive != true || stop.isCompleted || unlink != (writer != null)) return
        status.value = LinkStatus(LinkPhase.Stopping)
        detach()
        stop.complete(unlink)
    }
}

// Two FIFO lanes per authenticated identity: text, and uploads that can take minutes.
internal suspend fun WebConnection.deliverMessages(): Unit = coroutineScope {
    launch { deliverLane(media = false) }
    launch { deliverLane(media = true) }
}

private const val RESEND_AFTER_MS = 3_000L

// Only a proven pre-dispatch failure can be retried. It gets one more try by itself, because the
// connection may have dropped mid-send and come back already. After that the user decides.
private suspend fun WebConnection.deliverLane(media: Boolean) {
    var refused: String? = null
    while (currentCoroutineContext().isActive) {
        state.first { it == WebState.Online }
        val item = store.nextPending(media).filterNotNull().first()
        if (state.value != WebState.Online || holdBack(item)) continue
        if (submit(ThreadKey(accountId, item.chatId), item.id) != Submission.Rejected ||
            state.value != WebState.Online) continue
        if (refused == item.id) store.finish(item.chatId, item.id, Delivery.Failed)
        else {
            refused = item.id
            delay(RESEND_AFTER_MS)
        }
    }
}

// Only incoming live rows that were opened locally can enter this queue.
internal suspend fun WebConnection.deliverReads() {
    state.map { it == WebState.Online }.distinctUntilChanged().collectLatest { online ->
        if (!online) return@collectLatest
        var after = 0L
        var failed = false
        while (currentCoroutineContext().isActive) {
            val rows = store.receipts(after).first { after != 0L || it.isNotEmpty() }
            if (rows.isEmpty()) {
                after = 0L
                if (failed) delay(60_000)
                failed = false
                continue
            }
            // Advance past a failed recipient so it cannot starve the next chat.
            after = rows.last().cursor
            val groups = rows.groupBy { it.chatId to if (it.chatId.endsWith("@g.us")) it.author else "" }
            for ((target, batch) in groups) {
                val (chat, sender) = target
                val now = SystemClock.now()
                val ids = batch.filter { '\n' !in it.id && '\r' !in it.id && (it.expiresAt ?: Long.MAX_VALUE) > now }.map { it.id }
                if (ids.isNotEmpty() && !signal(chat, ChatAction.Read, sender, ids.joinToString("\n"))) {
                    failed = true
                } else store.finishReceipts(chat, batch.map { it.id })
            }
        }
    }
}
