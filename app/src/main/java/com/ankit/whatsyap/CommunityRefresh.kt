package com.ankit.whatsyap

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val FRESH_MS = 60 * 60_000L
private const val GAP_MS = 60_000L

internal fun communityOf(from: JSONObject): ChatEvent.CommunityMeta? {
    val id = from.optString("id").takeIf { it.endsWith("@g.us") } ?: return null
    val parent = from.optString("parent")
    return ChatEvent.CommunityMeta(id, from.optString("title"), isParent = parent.isEmpty(), parentGroupId = parent,
        isDefaultSubgroup = from.optBoolean("announcements"), description = "", memberCount = from.optInt("members"))
}

private fun communityGroupOf(from: JSONObject): CommunityGroup? {
    val id = from.optString("id").takeIf { it.endsWith("@g.us") } ?: return null
    val title = from.optString("title").ifBlank { return null }
    return CommunityGroup(id, title, from.optInt("members"), from.optBoolean("announcements"))
}

/** A group of a community, as the community lists it. This account may not be in it. */
data class CommunityGroup(val id: String, val title: String, val members: Int, val announcements: Boolean = false)

/** How far joining a group got. A joined group has no entry: it is a chat by then. */
enum class GroupJoin { Joining, Requested, Refused, Failed }

/**
 * Linking a phone brings the communities it has. One that is joined later never arrives by itself, so the
 * Communities tab asks: once an hour, or sooner when a group has appeared that the last answer couldn't know.
 */
internal class CommunityRefresh(
    private val scope: CoroutineScope,
    private val writer: (String) -> AccountWriter?,
    private val saved: SavedGroups? = null,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Asked(val at: Long, val groups: Set<String>) {
        var answered = false
        var job: Job? = null
    }
    private val asked = HashMap<String, Asked>()
    private val listAgain = HashMap<ThreadKey, Long>()
    private val pausedUntil = HashMap<String, Long>()
    private val answered = MutableStateFlow<Set<String>>(emptySet())
    private val _listed = MutableStateFlow<Map<ThreadKey, List<CommunityGroup>>>(emptyMap())

    /** Every group of the communities looked at so far. They are not chats of the account, so they are not in Room. */
    val listed = _listed.asStateFlow()

    private val _joins = MutableStateFlow<Map<ThreadKey, GroupJoin>>(emptyMap())
    val joins = _joins.asStateFlow()

    private val restored = HashSet<String>()

    /** Shows what was known when the app last ran, until WhatsApp answers again. */
    fun restore(accounts: List<AccountState>) {
        val files = saved ?: return
        for (state in accounts) {
            val id = state.account.id
            val session = writer(id)?.takeIf { state.account.live && restored.add(id) } ?: continue
            scope.launch {
                optionalWork("saved community groups") {
                    val found = withContext(Dispatchers.IO) { files.read(id) }
                        .map { (community, answer) -> ThreadKey(id, community) to groupsIn(session, answer) }
                    _listed.update { found.toMap() + it } // An answer from meanwhile is newer.
                }
            }
        }
    }

    private suspend fun groupsIn(session: AccountWriter, answer: JSONArray) =
        (0 until answer.length()).mapNotNull { i -> answer.optJSONObject(i)?.let(::communityGroupOf) }
            .distinctBy { it.id }.filter { session.store.find(it.id)?.locked != true }

    private fun paused(account: String) = now() < (pausedUntil[account] ?: Long.MIN_VALUE)

    // Instead of a list, the engine may say how many seconds WhatsApp wants us to wait.
    private suspend fun answer(session: AccountWriter, request: JSONObject): Any? {
        val found = session.signals?.ask(request)
        val wait = (found as? JSONObject)?.optLong("wait") ?: 0
        if (wait > 0) pausedUntil[session.account.id] = now() + wait * 1000
        return found
    }

    /** Stores the communities and groups this account is in, and returns them. Null when there was no answer. */
    private suspend fun learn(session: AccountWriter): List<ChatEvent.CommunityMeta>? {
        val found = answer(session, ask("communities")) as? JSONArray ?: return null
        val events = (0 until found.length()).mapNotNull { i -> found.optJSONObject(i)?.let(::communityOf) }
        session.write { receive(events, session.clock.now()) }
        return events
    }

    /** Joins a group of a community. Another tap while that runs, or while an admin has to decide, does nothing. */
    fun join(community: ThreadKey, group: CommunityGroup) {
        val key = ThreadKey(community.accountId, group.id)
        val state = _joins.value[key]
        if (state == GroupJoin.Joining || state == GroupJoin.Requested) return
        _joins.update { it + (key to GroupJoin.Joining) }
        scope.launch {
            var result: GroupJoin? = GroupJoin.Failed
            try {
                optionalWork("join group") { result = tryJoin(community, group) }
            } finally {
                val end = result
                _joins.update { if (end == null) it - key else it + (key to end) }
            }
        }
    }

    /** The person has seen why joining didn't work. */
    fun seen(group: ThreadKey) = _joins.update {
        if (it[group] == GroupJoin.Refused || it[group] == GroupJoin.Failed) it - group else it
    }

    private fun endRequests(account: String, groups: Set<String>) = _joins.update { joins ->
        joins.filterNot { (key, join) -> join == GroupJoin.Requested && key.accountId == account && key.chatId in groups }
    }

    // Null means this account is in the group now.
    private suspend fun tryJoin(community: ThreadKey, group: CommunityGroup): GroupJoin? {
        val session = writer(community.accountId)?.takeUnless { paused(community.accountId) } ?: return GroupJoin.Failed
        val reply = answer(session, ask("join_subgroup", "community" to community.chatId, "group" to group.id,
            "announcements" to group.announcements))
        if (reply == "pending") return GroupJoin.Requested
        val chat = when {
            reply == "joined" -> ChatEvent.CommunityMeta(group.id, group.title, isParent = false, parentGroupId = community.chatId,
                isDefaultSubgroup = group.announcements, description = "", memberCount = group.members)
            // The answer may have been lost, or another device was faster. The groups we are in settle it.
            paused(community.accountId) -> null
            else -> learn(session)?.find { it.chatId == group.id }
        } ?: return if (reply == "refused") GroupJoin.Refused else GroupJoin.Failed
        session.signals?.joined(group.id)
        session.write { joinedGroup(chat, session.clock.now()) }
        return null
    }

    /** Asks for all groups of one community, at most once an hour, or once a minute while that fails. */
    fun list(community: ThreadKey) {
        val account = community.accountId
        if (paused(account) || now() < (listAgain[community] ?: Long.MIN_VALUE)) return
        listAgain[community] = Long.MAX_VALUE
        scope.launch {
            // Until it is known which groups were joined, a joined one could be listed as not joined.
            answered.first { account in it }
            listAgain[community] = now() + GAP_MS
            val session = writer(account)?.takeUnless { paused(account) } ?: return@launch
            optionalWork("community groups") {
                val found = answer(session, ask("subgroups", "community" to community.chatId)) as? JSONArray ?: return@launch
                val groups = groupsIn(session, found)
                _listed.update { it + (community to groups) }
                // Nobody tells us when an admin says no, so after a while the person may ask again.
                endRequests(account, groups.mapTo(HashSet()) { it.id })
                listAgain[community] = now() + FRESH_MS
                withContext(Dispatchers.IO) { saved?.write(community, found) }
            }
        }
    }

    fun refresh(accounts: List<AccountState>) {
        for (state in accounts) {
            if (!state.account.live || !state.online) continue
            val id = state.account.id
            if (paused(id)) continue
            val groups = state.summaries.mapNotNullTo(HashSet()) { row -> row.chat.id.takeIf { row.chat.groupChat } }
            val last = asked[id]
            if (last != null) {
                val current = last.answered && last.groups.containsAll(groups)
                if (last.job?.isActive == true || now() - last.at < if (current) FRESH_MS else GAP_MS) continue
            }
            val session = writer(id) ?: continue
            val entry = Asked(now(), groups)
            asked[id] = entry
            // Only exits from before the question: the answer cannot know about a later one.
            val left = state.exits.filterValues { it.confirmed }.keys
            entry.job = scope.launch {
                optionalWork("community refresh") {
                    val found = learn(session)?.mapTo(HashSet()) { it.chatId } ?: return@launch
                    for (group in left) if (group in found) session.signals?.joined(group)
                    endRequests(id, found)
                    entry.answered = true
                    answered.update { it + id }
                }
            }
        }
    }
}
