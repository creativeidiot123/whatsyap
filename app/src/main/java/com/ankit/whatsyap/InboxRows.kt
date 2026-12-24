package com.ankit.whatsyap

enum class Filter { All, Groups, People, Unread, Archived, Locked }

data class AccountState(
    val account: Account,
    val online: Boolean,
    val summaries: List<ChatSummary>,
    val statuses: List<Status> = emptyList(),
    val loading: Boolean = false,
    val contacts: ContactBook = ContactBook.Empty,
    val exits: Map<String, GroupExit> = emptyMap(),
) {
    fun readOnly(jid: String) = exits[jid].readOnly
    val unread get() = summaries.sumOf { if (it.chat.isCommunityParent || it.chat.metadataOnly || it.chat.locked) 0 else it.chat.unread }
}

// One person's updates in one account. The same person in two accounts stays two threads.
data class StatusThread(
    val account: Account,
    val author: String,
    val items: List<Status>,
    val displayAuthor: String = author,
    val avatarKey: String = author,
) {
    val key get() = ThreadKey(account.id, author)
    val unseen get() = items.any { !it.seen }
    val latest get() = items.last().time
    // Open at the first unseen update, or replay from the start when all are seen.
    val startIndex get() = items.indexOfFirst { !it.seen }.coerceAtLeast(0)
}

fun statusThreads(states: List<AccountState>): List<StatusThread> =
    states.flatMap { state ->
        state.statuses.groupBy { state.contacts.canonicalKey(it.author) }.map { (canonical, items) ->
            StatusThread(
                account = state.account,
                author = canonical,
                items = items,
                displayAuthor = state.contacts.displaySender(canonical),
                avatarKey = canonical,
            )
        }
    }.sortedWith(compareByDescending<StatusThread> { it.unseen }.thenByDescending { it.latest }
        .thenBy { it.account.id }.thenBy { it.author })

// One community in one account, with its linked groups sorted pinned-first then newest-first.
data class CommunityThread(
    val account: Account,
    val id: String,
    val title: String,
    val description: String,
    val memberCount: Int,
    val pinned: Boolean,
    val latestActivity: Long,
    val online: Boolean,
    val groups: List<InboxRow>,
) {
    val key get() = ThreadKey(account.id, id)
    val unreadMessages get() = groups.sumOf { it.chat.unread }
    val unreadGroups get() = groups.count { it.chat.unread > 0 }
}

fun communities(states: List<AccountState>, selected: String?): List<CommunityThread> =
    states.asSequence()
        .filter { selected == null || it.account.id == selected }
        .flatMap { state ->
            val parents = state.summaries
                .filter { it.chat.isCommunityParent }
                .associateBy { it.chat.id }
            val childrenByParent = state.summaries
                .filter { !it.chat.isCommunityParent && !it.chat.archived && !it.chat.locked &&
                    it.chat.parentGroupId.isNotBlank() }
                .groupBy { it.chat.parentGroupId }
            val ids = (parents.keys + childrenByParent.keys).distinct()
            ids.asSequence().mapNotNull { parentId ->
                val parent = parents[parentId]?.chat
                val groups = childrenByParent[parentId].orEmpty()
                    .map { InboxRow(state.account, it, state.online, state.contacts) }
                    .sortedWith(
                        compareByDescending<InboxRow> { it.chat.pinned }
                            .thenByDescending { it.chat.updated }
                            .thenBy { it.account.id }
                            .thenBy { it.chat.id }
                    )
                if (parent?.archived == true && groups.isEmpty()) return@mapNotNull null
                val latest = maxOf(parent?.updated ?: 0L, groups.maxOfOrNull { it.chat.updated } ?: 0L)
                val title = parent?.title?.takeIf { it.isNotBlank() && it != parentId }
                    ?: groups.firstOrNull { it.chat.isDefaultSubgroup }?.chat?.title
                    ?: groups.firstOrNull()?.chat?.title
                    ?: parentId
                CommunityThread(
                    account = state.account,
                    id = parentId,
                    title = title,
                    description = parent?.description.orEmpty(),
                    memberCount = parent?.memberCount ?: 0,
                    pinned = parent?.pinned == true,
                    latestActivity = latest,
                    online = state.online,
                    groups = groups,
                )
            }
        }
        .sortedWith(
            compareByDescending<CommunityThread> { it.pinned }
                .thenByDescending { it.latestActivity }
                .thenBy { it.account.id }
                .thenBy { it.id }
        )
        .toList()

fun filterCommunityGroups(groups: List<InboxRow>, query: String): List<InboxRow> {
    val term = query.trim()
    if (term.isEmpty()) return groups
    return groups.filter { row ->
        row.chat.title.contains(term, ignoreCase = true) ||
            row.summary.lastText.orEmpty().contains(term, ignoreCase = true) ||
            row.chat.draft.contains(term, ignoreCase = true)
    }
}

// Locked chats never mix with the others. Only the locked list asks for them.
fun inbox(states: List<AccountState>, selected: String?, locked: Boolean = false): List<InboxRow> =
    states.asSequence().filter { selected == null || it.account.id == selected }
        .flatMap { state ->
            state.summaries.asSequence()
                .filter { !it.chat.isCommunityParent && !it.chat.metadataOnly && it.chat.locked == locked }
                .map { InboxRow(state.account, it, state.online, state.contacts) }
        }
        .sortedWith(compareByDescending<InboxRow> { it.chat.pinned }
            .thenByDescending { it.chat.updated }.thenBy { it.account.id }.thenBy { it.chat.id })
        .toList()

fun filterRows(rows: List<InboxRow>, filter: Filter, query: String): List<InboxRow> {
    val term = query.trim()
    if (filter == Filter.All && term.isEmpty()) return rows.filterNot { it.chat.archived }
    return rows.filter { row ->
        val chat = row.chat
        if (chat.archived && filter != Filter.Archived && filter != Filter.Locked && term.isEmpty()) return@filter false
        val matches = when (filter) {
            Filter.Archived -> chat.archived
            Filter.All, Filter.Locked -> true
            Filter.Unread -> chat.unread > 0
            Filter.Groups -> chat.groupChat
            Filter.People -> !chat.groupChat
        }
        matches && (term.isEmpty() || row.contacts.matchesQuery(chat, term) ||
            row.summary.lastText.orEmpty().contains(term, true) || chat.draft.contains(term, true))
    }
}

/** A message found by search, with the chat it is in. */
data class MessageHit(val row: InboxRow, val message: Message)
