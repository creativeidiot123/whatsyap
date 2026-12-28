package com.ankit.whatsyap

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Which chats a filter starts from. [Picked] has only the chats in [ChatFilter.always]. */
enum class FilterKind { All, People, Groups, Picked }

/**
 * One place in the row above the chat list. Accounts and the archive have a place in the row like any filter,
 * but no rule that can be changed.
 */
data class ChatFilter(
    val id: String,
    /** Blank for a filter that came with the app and still has its own, translated name. */
    val name: String = "",
    val hidden: Boolean = false,
    val kind: FilterKind = FilterKind.All,
    /** Empty means every account, also ones linked later. */
    val accounts: Set<String> = emptySet(),
    val unread: Boolean = false,
    val unmuted: Boolean = false,
    /** Shown whatever the rule says, and the other way round. */
    val always: Set<ThreadKey> = emptySet(),
    val never: Set<ThreadKey> = emptySet(),
) {
    /** The account this place belongs to, or null for a filter. */
    val account get() = if (id.startsWith(ACCOUNT)) id.removePrefix(ACCOUNT) else null
    val own get() = id.startsWith(OWN)
    val editable get() = own || this.id in listOf(GROUPS, PEOPLE, UNREAD)
    val complete get() = (name.isNotBlank() || !own) && (kind != FilterKind.Picked || always.isNotEmpty())

    /** Without what the editor no longer shows, so a hidden choice can't come back later. */
    fun tidy() = if (kind != FilterKind.Picked) copy(name = name.trim())
        else ChatFilter(id, name.trim(), hidden, kind, always = always)

    /** Whether it can show anything of this account at all. */
    fun reaches(accountId: String) = always.any { it.accountId == accountId } ||
        kind != FilterKind.Picked && (accounts.isEmpty() || accountId in accounts)

    fun shows(row: InboxRow): Boolean = when {
        id == ARCHIVED -> row.chat.archived
        never.has(row) -> false
        always.has(row) -> true
        kind == FilterKind.Picked -> false
        accounts.isNotEmpty() && row.account.id !in accounts -> false
        unread && row.chat.unread == 0 -> false
        unmuted && row.chat.isMutedNow() -> false
        else -> kind == FilterKind.All || row.chat.groupChat == (kind == FilterKind.Groups)
    }

    companion object {
        const val GROUPS = "groups"
        const val PEOPLE = "people"
        const val UNREAD = "unread"
        const val ARCHIVED = "archived"
        private const val LOCKED = "locked"
        private const val ACCOUNT = "account/"
        private const val OWN = "own/"

        /** No filter at all, which is what the inbox shows first. */
        val All = ChatFilter("")
        val Groups = ChatFilter(GROUPS, kind = FilterKind.Groups)
        val People = ChatFilter(PEOPLE, kind = FilterKind.People)
        val Unread = ChatFilter(UNREAD, unread = true)
        val Archived = ChatFilter(ARCHIVED)
        /** Opened from the menu only, so it never has a place in the row. */
        val Locked = ChatFilter(LOCKED)

        fun new() = ChatFilter(OWN + java.util.UUID.randomUUID())
        fun of(account: String) = ChatFilter(ACCOUNT + account)
    }
}

/** A chat can be saved under a phone number and later be known by its hidden address, or the other way round. */
internal fun Set<ThreadKey>.has(row: InboxRow): Boolean {
    if (isEmpty()) return false
    if (row.key in this) return true
    val contact = row.contacts.find(row.chat.id) ?: return false
    return ThreadKey(row.account.id, contact.id) in this ||
        contact.alias.isNotEmpty() && ThreadKey(row.account.id, contact.alias) in this
}

internal fun Set<ThreadKey>.without(row: InboxRow): Set<ThreadKey> {
    val contact = row.contacts.find(row.chat.id)
    return filterNotTo(LinkedHashSet()) {
        it.accountId == row.account.id && (it.chatId == row.chat.id || it.chatId == contact?.id || it.chatId == contact?.alias)
    }
}

/** The whole row in its order, hidden places too. An account that was just linked comes last. */
fun filterRow(saved: List<ChatFilter>, accounts: List<String>): List<ChatFilter> {
    val known = saved.mapTo(HashSet()) { it.id }
    return saved.filter { it.account == null || it.account in accounts } +
        accounts.map(ChatFilter::of).filter { it.id !in known }
}

/** The filters and their order. They stay on this phone: WhatsApp never hears of them. */
internal class ChatFilterStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<List<ChatFilter>> = _state.asStateFlow()

    /** Changes the row as [filterRow] shows it for these accounts. Places of other accounts are kept. */
    fun change(accounts: List<String>, edit: (List<ChatFilter>) -> List<ChatFilter>) = write { saved ->
        val row = filterRow(saved, accounts)
        val shown = row.mapTo(HashSet()) { it.id }
        val next = edit(row).toMutableList()
        saved.forEachIndexed { at, place ->
            if (place.id in shown) return@forEachIndexed
            // Back behind whatever stood before it.
            val before = (at - 1 downTo 0).firstNotNullOfOrNull { i -> next.indexOfFirst { it.id == saved[i].id }.takeIf { it >= 0 } }
            next.add((before ?: -1) + 1, place)
        }
        next
    }

    /**
     * Accounts whose id starts like this were unlinked, so none of their chats may stay behind here. A filter made for
     * such an account stays: without the account in its rule it would suddenly show every chat.
     */
    fun forget(prefix: String) = write { saved ->
        fun Set<ThreadKey>.left() = filterNotTo(LinkedHashSet()) { it.accountId.startsWith(prefix) }
        saved.filter { it.account?.startsWith(prefix) != true }.map { it.copy(always = it.always.left(), never = it.never.left()) }
    }

    // The screen and an unlink can both write, from different threads.
    @Synchronized
    private fun write(edit: (List<ChatFilter>) -> List<ChatFilter>) {
        val next = edit(_state.value)
        if (next == _state.value) return
        prefs.edit().putString(KEY, JSONArray(next.map(ChatFilter::toJson)).toString()).apply()
        _state.value = next
    }

    private fun read(): List<ChatFilter> {
        val builtIn = listOf(ChatFilter.Groups, ChatFilter.People,
            ChatFilter.Unread.copy(hidden = !AppPreferencesStore.showedUnread(app)), ChatFilter.Archived)
        val text = prefs.getString(KEY, null) ?: return builtIn
        val saved = try {
            JSONArray(text).let { all -> List(all.length()) { chatFilter(all.getJSONObject(it)) } }.distinctBy { it.id }
        } catch (error: JSONException) {
            android.util.Log.w("WhatsYap", "Could not read the chat filters: ${error.javaClass.simpleName}")
            return builtIn
        }
        return saved + builtIn.filter { own -> saved.none { it.id == own.id } }
    }

    private companion object {
        const val FILE = "chat_filters"
        const val KEY = "filters"
    }
}

internal fun ChatFilter.toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("hidden", hidden)
    .put("kind", kind.name).put("accounts", JSONArray(accounts)).put("unread", unread).put("unmuted", unmuted)
    .put("always", always.toJson()).put("never", never.toJson())

private fun Set<ThreadKey>.toJson() = JSONArray(map { JSONArray(listOf(it.accountId, it.chatId)) })

internal fun chatFilter(json: JSONObject): ChatFilter {
    fun <T> all(key: String, read: (JSONArray, Int) -> T): Set<T> =
        json.optJSONArray(key)?.let { list -> List(list.length()) { read(list, it) }.toSet() }.orEmpty()
    fun chats(key: String) = all(key) { list, at -> list.getJSONArray(at).let { ThreadKey(it.getString(0), it.getString(1)) } }
    return ChatFilter(json.getString("id"), json.optString("name"), json.optBoolean("hidden"),
        FilterKind.entries.find { it.name == json.optString("kind") } ?: FilterKind.All,
        all("accounts") { list, at -> list.getString(at) }, json.optBoolean("unread"), json.optBoolean("unmuted"),
        chats("always"), chats("never"))
}
