package com.ankit.whatsyap

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class InboxModel(app: Application) : AndroidViewModel(app) {
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    fun dismissError() { _error.value = null }

    private fun report(account: Account, message: Int) {
        val label = accounts.value.firstOrNull { it.account.id == account.id }?.account?.label ?: account.label
        _error.value = label + " · " + getApplication<Application>().getString(message)
    }

    internal val linked = linkedAccounts(app)
    internal fun peerProfiles(accounts: List<AccountState>) = accounts.associate { state ->
        val id = state.account.id
        id to linked.session(id)?.peerProfiles
    }

    internal val saves = MediaSaves(app, viewModelScope, linked::find)
    internal val releases = ReleaseCheck(app, viewModelScope)
    internal val accountSettings = AccountSettings(viewModelScope, session = linked::onlineSession,
        onPreviews = { id, on -> prefsStore.setPreviews(id, on) })
    private val prefsStore = AppPreferencesStore(app)
    internal fun previews(id: String) = prefsStore.previews(id)
    val prefs = prefsStore.state
    fun setTheme(value: AppThemePreference) = prefsStore.setTheme(value)
    fun setHaptics(enabled: Boolean) = prefsStore.setHaptics(enabled)
    fun setAlertText(show: Boolean) {
        prefsStore.setAlertText(show)
        if (!show) MessageAlerts.forget(getApplication())
    }
    fun setQuietClosedChats(on: Boolean) = prefsStore.setQuietClosedChats(on)
    fun setShowUnreadFilter(show: Boolean) = prefsStore.setShowUnreadFilter(show)
    val accounts = linked.accounts
        .onEach(accountSettings::retainAccounts)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private fun writer(id: String): AccountWriter? = linked.find(id)
    internal val extras = ChatExtras(app, viewModelScope, ::writer, ::report)

    internal val statusPosts = StatusPosts(app, viewModelScope, ::writer, ::report)
    internal val channels = Channels(app, viewModelScope, ::writer, ::report)
    internal val communities = CommunityRefresh(viewModelScope, ::writer, SavedGroups(app.cacheDir))
        .also { accounts.onEach(it::restore).launchIn(viewModelScope) }
    internal val typing = TypingBoard(viewModelScope, accounts, ::writer).also { it.start() }

    // Every account's work runs in its own coroutine, so one failure only reports that account.
    private fun <T : AccountWriter> run(session: T, failure: Int, action: suspend T.() -> Unit) =
        viewModelScope.launch {
            try { session.action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { report(session.account, failure) }
        }

    private fun write(accountId: String, action: suspend ChatStore.() -> Unit) {
        val target = writer(accountId) ?: return
        run(target, R.string.error_save) { write(action) }
    }

    // Timers pause while the device sleeps, so check again whenever the app returns.
    fun expireDue() {
        for (state in accounts.value) {
            val target = writer(state.account.id) ?: continue
            run(target, R.string.error_expire) {
                val now = SystemClock.now()
                if (account.live) MediaFiles(getApplication<Application>(), account.id).expire(store, now)
                else write { expire(now) }
            }
        }
    }

    fun history(key: ThreadKey, limit: Int): Flow<List<Message>> {
        val session = writer(key.accountId) ?: return flowOf(emptyList())
        return session.store.history(key.chatId, limit).catch {
            report(session.account, R.string.error_load)
            emit(emptyList())
        }
    }

    internal val firstPage = FirstPage(::history)

    internal fun sharedMedia(key: ThreadKey): Flow<List<Message>> =
        writer(key.accountId)?.takeIf { it.account.live }?.store?.sharedMedia(key.chatId)
            ?.catch { emit(emptyList()) } ?: flowOf(emptyList())

    fun pinnedMessages(key: ThreadKey): Flow<List<Message>> {
        val session = writer(key.accountId) ?: return flowOf(emptyList())
        return session.store.pinnedMessages(key.chatId).catch { emit(emptyList()) }
    }

    fun markRead(key: ThreadKey) {
        val session = writer(key.accountId) ?: return
        if (!session.account.live) {
            write(key.accountId) { markRead(key.chatId) }
            return
        }
        run(session, R.string.error_read_status) {
            store.readAll(key.chatId)
            cancelAlert(key)
        }
    }

    /** When the other side of a chat comes online or leaves, or how many of a group are online. */
    internal fun presence(key: ThreadKey): Flow<PeerPresence> {
        val session = linked.find(key.accountId) ?: return emptyFlow()
        return (session.signals?.activity ?: return emptyFlow())
            .filter { it.activity == PeerActivity.Online || it.activity == PeerActivity.Offline }
            .filter { event ->
                val state = accounts.value.firstOrNull { it.account.id == key.accountId }
                state != null && session.chatOf(state, event.chat) == key.chatId
            }
    }

    /** How many of the newest messages must be loaded to include this one, or null when it is gone. */
    internal suspend fun depth(key: ThreadKey, id: String): Int? {
        val store = writer(key.accountId)?.store ?: return null
        return if (store.message(key.chatId, id)?.hidden != false) null else store.newerThan(key.chatId, id) + 1
    }

    internal suspend fun searchChat(key: ThreadKey, term: String): List<Message> =
        writer(key.accountId)?.store?.searchWithPeople(key.chatId, term, contacts(key.accountId), 200).orEmpty()

    private fun contacts(accountId: String) = accounts.value.firstOrNull { it.account.id == accountId }?.contacts ?: ContactBook.Empty

    /** Messages in every visible account. Locked chats are left out by the query itself. */
    internal suspend fun searchAll(selected: String?, term: String): List<MessageHit> {
        if (term.trim().length < 2) return emptyList()
        return inbox(accounts.value, selected).groupBy { it.account.id }.flatMap { (id, rows) ->
            val chats = rows.associateBy { it.chat.id }
            writer(id)?.store?.searchWithPeople(null, term, contacts(id), 50).orEmpty().mapNotNull { hit ->
                chats[hit.chatId]?.let { MessageHit(it, hit) }
            }
        }.sortedByDescending { it.message.time }.take(50)
    }

    internal fun groupReceipts(key: ThreadKey, id: String): Flow<List<GroupReceipt>> =
        writer(key.accountId)?.store?.groupReceipts(key.chatId, id)?.catch { emit(emptyList()) } ?: flowOf(emptyList())

    fun setTimer(key: ThreadKey, seconds: Int) {
        val session = writer(key.accountId) ?: return
        run(session, R.string.error_timer) {
            check(signals?.signal(key.chatId, ChatAction.SetTimer, ids = seconds.toString()) == true)
            write { setTimer(key.chatId, seconds, SystemClock.now()) }
        }
    }

    // Locked chats close again once the app has been out of sight for a while. Not at once, or
    // picking a photo for one would throw the draft away.
    private val _unlocked = MutableStateFlow(false)
    internal val unlocked = _unlocked.asStateFlow()
    private var leftAt = 0L
    internal fun unlockChats() { _unlocked.value = true }
    internal fun left() { leftAt = android.os.SystemClock.elapsedRealtime() }
    internal fun returned() {
        if (android.os.SystemClock.elapsedRealtime() - leftAt > RELOCK_MS) _unlocked.value = false
    }

    internal suspend fun subscribe(key: ThreadKey) {
        linked.find(key.accountId)?.signals?.follow(key.chatId)
    }

    internal fun leaveChat(key: ThreadKey) {
        val app = getApplication<Application>()
        linked.leaveChat(key) { AppPreferencesStore.quietClosedChats(app) }
    }

    fun chatActivity(key: ThreadKey, action: ChatAction) {
        val session = linked.find(key.accountId) ?: return
        // Nobody needs an error for a typing indicator that didn't go out.
        viewModelScope.launch { optionalWork("typing status") { session.signals?.signal(key.chatId, action) } }
    }
    internal suspend fun direct(id: String, number: String): ThreadKey? {
        val target = linked.find(id) ?: return null
        return try {
            target.openDirect(number).takeIf { linked.find(id) === target }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            report(target.account, R.string.link_open_error)
            null
        }
    }

    internal suspend fun openContact(item: ContactPickerItem): ThreadKey? {
        item.existingChatId?.let { return ThreadKey(item.account.id, it) }
        val target = writer(item.account.id) ?: return null
        return try {
            target.openContact(item.jid, item.alias).takeIf { writer(item.account.id) === target }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            report(target.account, R.string.link_open_error)
            null
        }
    }

    fun seeStatus(account: Account, id: String) {
        val session = writer(account.id) ?: return
        val status = accounts.value.firstOrNull { it.account.id == account.id }?.statuses?.find { it.id == id } ?: return
        run(session, R.string.error_status) {
            if (account.live && signals?.signal("status@broadcast", ChatAction.Read, status.author, id) != true) return@run
            store.markStatusSeen(id)
        }
    }
    internal suspend fun retention(key: ThreadKey?) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val app = getApplication<Application>()
        Retention(MediaCache.defaultDays(app), key?.let { MediaCache.overrideDays(app, MediaCache.key(it.accountId, it.chatId)) })
    }

    private val storageVersion = MutableStateFlow(0)
    internal val storageChanges = storageVersion.asStateFlow()
    internal suspend fun storage(details: Boolean): StorageUsage {
        val current = accounts.value.filter { it.account.live }
        val owners = current.associate { it.account.id to linked.find(it.account.id) }
        return readStorage(getApplication<Application>(), current, details, owners::get)
    }

    private fun changeStorage(action: suspend (Application) -> Unit) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            try { action(app) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _error.value = app.getString(R.string.media_days_error) }
            finally { storageVersion.value++ }
        }
    }

    internal fun keepDownloads(key: ThreadKey?, days: Int?) = changeStorage {
        MediaCache.setDays(it, key?.let { k -> MediaCache.key(k.accountId, k.chatId) }, days)
    }
    internal fun setWifi(value: Boolean) = changeStorage { MediaCache.setWifi(it, value) }
    internal fun setLimit(value: Int) = changeStorage { MediaCache.setLimit(it, value) }
    internal fun clearMedia(key: ThreadKey?) = changeStorage { app ->
        if (!MediaCache.clear(app, key?.let { MediaCache.key(it.accountId, it.chatId) }))
            _error.value = app.getString(R.string.storage_in_use)
    }

    private fun cancelAlert(key: ThreadKey) {
        getApplication<Application>()
            .getSystemService(android.app.NotificationManager::class.java)
            ?.cancel(key.alertToken(), ALERT_ID)
    }

    private fun runChatBatch(
        keys: List<ThreadKey>,
        failure: Int,
        remote: suspend AccountWriter.(String) -> Boolean,
        local: suspend ChatStore.(String) -> Unit,
        afterEach: (ThreadKey) -> Unit = {},
        afterAccount: suspend AccountWriter.() -> Unit = {},
    ) {
        for ((accountId, group) in keys.distinct().groupBy { it.accountId }) {
            val session = writer(accountId) ?: continue
            run(session, failure) {
                for (key in group) {
                    if (account.live) check(remote(key.chatId))
                    write { local(key.chatId) }
                    afterEach(key)
                }
                afterAccount()
            }
        }
    }

    fun pinCommunity(key: ThreadKey, fallbackTitle: String = "") =
        write(key.accountId) { toggleCommunityPin(key.chatId, fallbackTitle) }

    fun pin(key: ThreadKey) {
        val session = writer(key.accountId) ?: return
        if (!session.account.live) {
            write(key.accountId) { togglePin(key.chatId) }
            return
        }
        run(session, R.string.error_pin_chat) {
            val value = !(store.find(key.chatId)?.pinned ?: return@run)
            check(signals?.signal(key.chatId, if (value) ChatAction.Pin else ChatAction.Unpin) == true)
            write { pin(key.chatId, value) }
        }
    }

    fun pinAll(keys: List<ThreadKey>, pinned: Boolean) = runChatBatch(
        keys = keys,
        failure = R.string.error_pin_chat,
        remote = { chatId -> signals?.signal(chatId, if (pinned) ChatAction.Pin else ChatAction.Unpin) == true },
        local = { chatId -> pin(chatId, pinned) },
    )

    fun archiveAll(keys: List<ThreadKey>, archived: Boolean) = archive(keys, archived, undoable = true)

    /** Puts back only the chats that the last action moved. */
    fun undoArchive() {
        val last = extras.undo.value ?: return
        extras.forgetUndo()
        archive((last.keys - last.pinned).toList(), !last.archived, undoable = false)
        val now = SystemClock.now()
        // Pinning takes a chat out of the archive too, for WhatsApp in the same step.
        runChatBatch(
            keys = last.pinned.toList(),
            failure = R.string.error_archive,
            remote = { chatId -> signals?.signal(chatId, ChatAction.Pin) == true },
            local = { chatId -> setArchivedLocal(chatId, false, now); pin(chatId, true) },
        )
    }

    private fun archive(keys: List<ThreadKey>, archived: Boolean, undoable: Boolean) {
        val now = SystemClock.now()
        val known = accounts.value.flatMap { state -> state.summaries.map { ThreadKey(state.account.id, it.chat.id) to it.chat } }.toMap()
        extras.forgetUndo()
        runChatBatch(
            keys = keys.filter { known[it]?.archived != archived },
            failure = R.string.error_archive,
            remote = { chatId -> signals?.signal(chatId, if (archived) ChatAction.Archive else ChatAction.Unarchive) == true },
            local = { chatId -> setArchivedLocal(chatId, archived, now) },
            afterEach = { key ->
                if (archived) cancelAlert(key)
                if (undoable) extras.moved(key, archived, known[key]?.pinned == true)
            },
        )
    }

    fun muteAll(keys: List<ThreadKey>, untilMs: Long) {
        val now = SystemClock.now()
        val unmute = untilMs <= 0L
        val storedUntil = if (unmute) 0L else untilMs
        val payload = if (untilMs == Long.MAX_VALUE) "-1" else untilMs.toString()
        runChatBatch(
            keys = keys,
            failure = R.string.error_mute,
            remote = { chatId ->
                if (unmute) signals?.signal(chatId, ChatAction.Unmute) == true
                else signals?.signal(chatId, ChatAction.Mute, ids = payload) == true
            },
            local = { chatId -> setMutedLocal(chatId, storedUntil, now) },
            afterEach = { key -> if (!unmute) cancelAlert(key) },
        )
    }

    fun setChatsRead(keys: List<ThreadKey>, read: Boolean) {
        val now = SystemClock.now()
        runChatBatch(
            keys = keys,
            failure = R.string.error_read_status,
            remote = { chatId -> signals?.signal(chatId, if (read) ChatAction.MarkChatRead else ChatAction.MarkChatUnread) == true },
            local = { chatId -> setChatReadLocal(chatId, read, now) },
            afterEach = { key -> if (read) cancelAlert(key) },
        )
    }

    fun markAllRead(selectedAccount: String?) {
        val targets = inbox(accounts.value, selectedAccount)
            .filter { !it.chat.archived && it.chat.unread > 0 }
            .map { it.key }
        if (targets.isNotEmpty()) setChatsRead(targets, read = true)
    }

    internal fun leaveGroup(key: ThreadKey) {
        val target = writer(key.accountId) ?: return
        val session = linked.onlineSession(key.accountId)
        val failure = R.string.peer_uncertain
        run(target, failure) {
            if (session == null || session.store.find(key.chatId)?.canLeave != true ||
                linked.onlineSession(key.accountId) !== session) report(account, failure)
            else session.leaveGroup(key.chatId)
        }
    }

    fun clearChat(key: ThreadKey) {
        val now = SystemClock.now()
        runChatBatch(
            keys = listOf(key),
            failure = R.string.error_clear,
            remote = { chatId -> signals?.signal(chatId, ChatAction.ClearChat) == true },
            local = { chatId -> clearChatLocal(chatId, now, deleteChat = false) },
            afterEach = ::cancelAlert,
            afterAccount = {
                if (account.live) optionalWork("media cleanup") { MediaFiles(getApplication<Application>(), account.id).prune(store) }
            },
        )
    }

    fun deleteChats(keys: List<ThreadKey>) {
        val now = SystemClock.now()
        runChatBatch(
            keys = keys,
            failure = R.string.error_delete_chat,
            remote = { chatId -> signals?.signal(chatId, ChatAction.DeleteChat) == true },
            local = { chatId -> clearChatLocal(chatId, now, deleteChat = true) },
            afterEach = ::cancelAlert,
            afterAccount = {
                if (account.live) optionalWork("media cleanup") { MediaFiles(getApplication<Application>(), account.id).prune(store) }
            },
        )
    }

    fun deleteMessages(key: ThreadKey, messages: List<Message>, forEveryone: Boolean) {
        val session = writer(key.accountId) ?: return
        val targets = messages.filterNot { it.revoked }
        if (targets.isEmpty()) return
        run(session, if (forEveryone) R.string.error_delete_everyone else R.string.error_delete_message) {
            // The answer can take a while. Once confirmed, a delete is finished even if the screen is gone,
            // or the message would stay here after it went for everyone else.
            withContext(NonCancellable) {
                var removedAny = false
                try {
                    for (message in targets) {
                        // What never left the phone only has to go here.
                        if (account.live && (forEveryone || message.delivery !in listOf(Delivery.Pending, Delivery.Failed))) {
                            val action = when {
                                forEveryone && message.mine -> ChatAction.RevokeMessage
                                forEveryone -> ChatAction.RevokeMemberMessage
                                message.mine -> ChatAction.DeleteMineForMe
                                else -> ChatAction.DeleteIncomingForMe
                            }
                            check(signals?.signal(key.chatId, action, sender = if (message.mine) "" else message.author, ids = message.id) == true)
                        }
                        write {
                            if (forEveryone) revokeMessageLocal(key.chatId, message.id)
                            else hideMessageLocal(key.chatId, message.id)
                        }
                        removedAny = true
                    }
                } finally {
                    if (removedAny && account.live) {
                        optionalWork("media cleanup") { MediaFiles(getApplication<Application>(), account.id).prune(store) }
                    }
                }
            }
        }
    }

    fun editMessage(key: ThreadKey, messageId: String, text: String, onResult: (Boolean) -> Unit) {
        val session = writer(key.accountId) ?: return onResult(false)
        val body = text.trim()
        if (body.isBlank() || body.encodeToByteArray().size > 65536) return onResult(false)
        viewModelScope.launch {
            try {
                if (session.account.live) {
                    check(session.signals?.edit(key.chatId, messageId, body) == true)
                }
                session.write { editOwnMessageLocal(key.chatId, messageId, body) }
                onResult(true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report(session.account, R.string.error_edit)
                onResult(false)
            }
        }
    }

    fun starMessages(key: ThreadKey, messages: List<Message>, starred: Boolean) {
        val session = writer(key.accountId) ?: return
        val targets = messages.filter { canReactOrPinMessage(it, session.account.live) && it.starred != starred }
        if (targets.isEmpty()) return
        run(session, R.string.error_star) {
            val isGroup = key.chatId.endsWith("@g.us")
            for (message in targets) {
                val current = store.message(key.chatId, message.id)?.takeUnless { it.revoked } ?: continue
                if (current.starred == starred) continue
                if (account.live) {
                    val action = when {
                        starred && current.mine -> ChatAction.StarMine
                        starred -> ChatAction.StarIncoming
                        current.mine -> ChatAction.UnstarMine
                        else -> ChatAction.UnstarIncoming
                    }
                    val sender = if (!current.mine && isGroup) current.author else ""
                    check(signals?.signal(key.chatId, action, sender = sender, ids = current.id) == true)
                }
                write { setStarredLocal(key.chatId, current.id, starred) }
            }
        }
    }

    fun pinMessage(key: ThreadKey, message: Message, durationSecs: Long?) {
        val session = writer(key.accountId) ?: return
        if (!canReactOrPinMessage(message, session.account.live)) return
        val until = durationSecs?.let { SystemClock.now() + it * 1000L } ?: 0L
        run(session, R.string.error_pin_message) {
            val current = store.message(key.chatId, message.id)?.takeUnless { it.revoked } ?: return@run
            if (account.live) {
                val mineFlag = if (current.mine) "1" else "0"
                val sender = if (!current.mine && key.chatId.endsWith("@g.us")) current.author else ""
                val ok = if (durationSecs != null) {
                    signals?.signal(key.chatId, ChatAction.PinMessage, sender = sender,
                        ids = "${current.id}\n$mineFlag\n$durationSecs") == true
                } else {
                    signals?.signal(key.chatId, ChatAction.UnpinMessage, sender = sender,
                        ids = "${current.id}\n$mineFlag") == true
                }
                check(ok)
            }
            write { setPinnedLocal(key.chatId, current.id, until) }
        }
    }

    fun reactMessage(key: ThreadKey, message: Message, emoji: String) {
        val session = writer(key.accountId) ?: return
        if (!canReactOrPinMessage(message, session.account.live)) return
        run(session, R.string.error_react) {
            val current = store.message(key.chatId, message.id)?.takeUnless { it.revoked } ?: return@run
            val existing = parseMessageReactions(current.reactions)["You"]
            val nextEmoji = if (existing == emoji) "" else emoji
            if (account.live) {
                val mineFlag = if (current.mine) "1" else "0"
                val sender = if (!current.mine && key.chatId.endsWith("@g.us")) current.author else ""
                check(signals?.signal(key.chatId, ChatAction.ReactMessage, sender = sender,
                    ids = "${current.id}\n$mineFlag\n$nextEmoji") == true)
            }
            write { setReactionLocal(key.chatId, current.id, "You", nextEmoji) }
        }
    }

    fun forwardMessages(
        sourceAccountId: String,
        targets: List<ThreadKey>,
        messages: List<Message>,
        onResult: (Boolean) -> Unit,
    ) {
        val destinations = targets.distinct()
        val session = writer(sourceAccountId) ?: return onResult(false)
        val items = messages.filter { canForwardMessage(it, session.account.live) }
        if (destinations.isEmpty() || items.isEmpty()) return onResult(false)
        viewModelScope.launch {
            try {
                // The picker keeps to this already. Nothing goes out when it is broken anyway.
                val groups = destinations.count { writer(it.accountId)?.store?.find(it.chatId)?.groupChat == true }
                check(forwardLimit(items).allows(destinations.size, groups))
                val app = getApplication<Application>()
                val files = if (session.account.live) MediaFiles(app, session.account.id) else null
                for (dest in destinations) {
                    val destSession = checkNotNull(writer(dest.accountId))
                    check(destSession.signals?.readOnly(dest.chatId) != true)
                    val destFiles = if (destSession.account.live) {
                        if (dest.accountId == session.account.id) files else MediaFiles(app, destSession.account.id)
                    } else null
                    for (message in items) {
                        val media = message.media
                        val note = message.note
                        // Your own words aren't "forwarded" when you send them on.
                        val hops = if (message.mine && message.forwarded == 0) 0 else message.forwarded + 1
                        if (media != null && files != null && destFiles != null) {
                            val (copy, spec) = files.copyOf(session, message)
                            try { destSession.writeOutgoing(dest.chatId) { destFiles.queue(this, dest.chatId, copy, spec, forwarded = hops) } }
                            finally { copy.delete() }
                        } else if (note.isNotEmpty() && media == null) {
                            destSession.sendNote(dest, note, forwarded = hops)
                        } else {
                            val body = message.copyableText()
                            if (body.isNotEmpty()) destSession.send(dest, body, reply = null, forwarded = hops, link = message.link, keepDraft = true)
                        }
                    }
                }
                onResult(true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report(session.account, R.string.error_forward)
                onResult(false)
            }
        }
    }

    fun muteStatus(accountId: String, authorJid: String, muted: Boolean) {
        val session = writer(accountId) ?: return
        if (!session.account.live) return
        run(session, R.string.error_mute) {
            check(signals?.signal(authorJid, if (muted) ChatAction.MuteStatus else ChatAction.UnmuteStatus) == true)
        }
    }

    fun reconnectAccount(accountId: String) {
        linked.slotOf(accountId)?.let(linked::reconnect)
    }

    fun unlinkAccount(accountId: String) {
        linked.slotOf(accountId)?.let(linked::unlink)
    }
    fun retry(key: ThreadKey, id: String) {
        val session = writer(key.accountId) ?: return
        run(session, R.string.message_status_failed) {
            writeOutgoing(key.chatId) { retry(key.chatId, id) }
        }
    }
    fun draft(key: ThreadKey, text: String, reply: String?) = write(key.accountId) {
        saveDraft(key.chatId, text, reply)
    }

    fun send(key: ThreadKey, text: String, reply: String?, link: String = "", onResult: (Boolean) -> Unit) {
        val session = writer(key.accountId) ?: return onResult(false)
        viewModelScope.launch {
            try {
                session.send(key, text, reply, link = link)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                report(session.account, R.string.error_queue)
                onResult(false)
                return@launch
            }
            onResult(true)
        }
    }

    fun editAccount(id: String, label: String, color: Int?) {
        val name = label.trim()
        if (name.isBlank() || name.length > ACCOUNT_NAME_LIMIT) return
        write(id) { saveAppearance(AccountAppearance(label = name, color = color)) }
    }
}

private const val RELOCK_MS = 60_000L

internal fun ThreadKey.alertToken(): String = "whatsyap.message." + java.util.UUID.nameUUIDFromBytes(
    "$accountId/$chatId".encodeToByteArray()
)
