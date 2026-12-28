package com.ankit.whatsyap

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(indices = [Index("alias"), Index("saved", "savedName")])
data class Contact(
    @PrimaryKey val id: String,
    val alias: String = "",
    val savedName: String = "",
    val pushName: String = "",
    val verifiedName: String = "",
    val saved: Boolean = false,
    val savedAt: Long = 0,
    val pushAt: Long = 0,
)

internal val phonePlaceholder = Regex("""\+[0-9\s\-()]+""")

internal fun isPersonJid(value: String): Boolean =
    value.endsWith("@s.whatsapp.net") || value.endsWith("@lid")

internal fun isHumanTitle(title: String, chatId: String): Boolean =
    title.isNotBlank() && title != chatId && !isPersonJid(title) && !phonePlaceholder.matches(title)

internal fun formatPhoneFromJid(jid: String): String? =
    if (jid.endsWith("@s.whatsapp.net")) "+" + jid.substringBefore("@") else null

@Immutable
class ContactBook(val all: List<Contact> = emptyList()) {
    private val byJid: Map<String, Contact> = buildMap(all.size * 2) {
        for (contact in all) {
            put(contact.id, contact)
            if (contact.alias.isNotEmpty()) putIfAbsent(contact.alias, contact)
        }
    }

    fun find(jid: String): Contact? = byJid[jid]

    fun canonicalKey(jid: String): String = byJid[jid]?.id ?: jid

    fun displayPhone(jid: String): String? {
        formatPhoneFromJid(jid)?.let { return it }
        val contact = find(jid) ?: return null
        return formatPhoneFromJid(contact.id) ?: formatPhoneFromJid(contact.alias)
    }

    fun displayChatTitle(chat: Chat): String {
        if (chat.groupChat) return chat.title.ifBlank { chat.id }
        val contact = find(chat.id)
        if (contact != null) {
            if (contact.savedName.isNotBlank()) return contact.savedName
            if (contact.verifiedName.isNotBlank()) return contact.verifiedName
        }
        val allowChatTitle = !isPersonJid(chat.id) || (contact == null || contact.savedAt == 0L)
        if (allowChatTitle && isHumanTitle(chat.title, chat.id)) return chat.title
        return nickname(chat.id, contact) ?: formatPersonFallback(chat.id, contact)
    }

    fun displaySender(author: String): String {
        if (!isPersonJid(author)) return author
        val contact = find(author)
        if (contact != null) {
            if (contact.savedName.isNotBlank()) return contact.savedName
            if (contact.verifiedName.isNotBlank()) return contact.verifiedName
        }
        return nickname(author, contact) ?: formatPersonFallback(author, contact)
    }

    /** The number to show next to the name of someone who isn't saved. Null when it isn't known or already is the name. */
    fun unsavedPhone(author: String): String? = displayPhone(author)
        ?.takeIf { find(author)?.savedName.isNullOrBlank() && displaySender(author).filter(Char::isDigit) != it.drop(1) }

    // WhatsApp's stand-in for a number, "+49∙∙∙12", is only for someone whose number is unknown.
    private fun nickname(jid: String, contact: Contact?): String? = contact?.pushName
        ?.takeIf { it.isNotBlank() && ('\u2219' !in it || displayPhone(jid) == null) }?.let { "~$it" }

    fun matchesQuery(chat: Chat, term: String): Boolean {
        if (displayChatTitle(chat).contains(term, ignoreCase = true)) return true
        if ((chat.groupChat || !isPersonJid(chat.title)) && chat.title.contains(term, ignoreCase = true)) return true
        if (!chat.groupChat) {
            val contact = find(chat.id)
            if (contact != null) {
                if (contact.savedName.contains(term, ignoreCase = true)) return true
                if (contact.verifiedName.contains(term, ignoreCase = true)) return true
                if (contact.pushName.contains(term, ignoreCase = true)) return true
            }
            if (displayPhone(chat.id)?.contains(term, ignoreCase = true) == true) return true
        }
        return false
    }

    private fun formatPersonFallback(jid: String, contact: Contact?): String =
        formatPhoneFromJid(jid)
            ?: contact?.let { formatPhoneFromJid(it.id) ?: formatPhoneFromJid(it.alias) }
            // The digits of a hidden address look like a phone number but aren't one.
            ?: "~…" + jid.substringBefore("@").takeLast(4)

    override fun equals(other: Any?): Boolean = this === other || (other is ContactBook && all == other.all)
    override fun hashCode(): Int = all.hashCode()

    companion object {
        val Empty = ContactBook()
    }
}

internal fun mergeContactSync(existing: List<Contact>, event: ChatEvent.ContactSync): Contact {
    val eventPhone = when {
        event.jid.endsWith("@s.whatsapp.net") -> event.jid
        event.alias?.endsWith("@s.whatsapp.net") == true -> event.alias
        else -> null
    }
    val eventLid = when {
        event.jid.endsWith("@lid") -> event.jid
        event.alias?.endsWith("@lid") == true -> event.alias
        else -> null
    }
    val knownPhone = eventPhone
        ?: existing.firstOrNull { it.id.endsWith("@s.whatsapp.net") }?.id
        ?: existing.firstOrNull { it.alias.endsWith("@s.whatsapp.net") }?.alias
    val knownLid = eventLid
        ?: existing.firstOrNull { it.alias.endsWith("@lid") }?.alias
        ?: existing.firstOrNull { it.id.endsWith("@lid") }?.id

    val canonicalId = knownPhone ?: knownLid ?: event.jid
    val canonicalAlias = if (knownPhone != null && knownLid != null) knownLid else ""

    var savedName = ""
    var saved = false
    var savedAt = 0L
    var pushName = ""
    var pushAt = 0L
    var verifiedName = ""

    for (row in existing) {
        val betterSaved = when {
            row.savedAt > savedAt -> true
            row.savedAt < savedAt -> false
            row.saved != saved -> row.saved
            else -> savedName.isBlank() && row.savedName.isNotBlank()
        }
        if (betterSaved) {
            savedName = row.savedName
            saved = row.saved
            savedAt = row.savedAt
        }
        if (row.pushName.isNotBlank() && (pushName.isBlank() || row.pushAt > pushAt)) {
            pushName = row.pushName
            pushAt = row.pushAt
        }
        if (verifiedName.isBlank() && row.verifiedName.isNotBlank()) {
            verifiedName = row.verifiedName
        }
    }

    if (event.hasSaved) {
        val applySaved = when {
            event.at > 0L -> event.at >= savedAt
            savedAt == 0L -> true
            else -> false
        }
        if (applySaved) {
            val nextSaved = event.isSaved && event.savedName.isNotBlank()
            val nextSavedName = if (nextSaved) event.savedName else ""
            if (nextSaved != saved || nextSavedName != savedName || (savedAt == 0L && event.at > 0L)) {
                saved = nextSaved
                savedName = nextSavedName
                if (event.at > 0L) savedAt = event.at
            }
        }
    }

    if (event.hasPush && event.pushName.isNotBlank() && event.pushName != "-") {
        // A stand-in from a group's roster is kept at -1, so it loses to any name the person chose.
        // Another group may know only a number with its middle hidden, which must not replace a name.
        val lesser = event.at < 0 && '\u2219' in event.pushName && '\u2219' !in pushName
        val applyPush = pushName.isBlank() || (event.at >= pushAt && !lesser)
        if (applyPush && (event.pushName != pushName || (pushAt <= 0L && event.at > pushAt))) {
            pushName = event.pushName
            pushAt = event.at
        }
    }

    if (event.hasVerified && event.verifiedName.isNotBlank()) {
        verifiedName = event.verifiedName
    }

    return Contact(
        id = canonicalId,
        alias = canonicalAlias,
        savedName = savedName,
        pushName = pushName,
        verifiedName = verifiedName,
        saved = saved,
        savedAt = savedAt,
        pushAt = pushAt,
    )
}

data class ContactPickerItem(
    val account: Account,
    val jid: String,
    val alias: String?,
    val existingChatId: String?,
    val displayName: String,
    val phone: String?,
    val saved: Boolean,
)

fun contactPickerItems(
    states: List<AccountState>,
    selectedAccount: String?,
    query: String,
): List<ContactPickerItem> {
    val term = query.trim()
    val items = mutableListOf<ContactPickerItem>()
    for (state in states) {
        if (selectedAccount != null && state.account.id != selectedAccount) continue
        val contacts = state.contacts
        val byCanonical = LinkedHashMap<String, ContactPickerItem>()

        for (summary in state.summaries) {
            val chat = summary.chat
            if (chat.groupChat || chat.isCommunityParent || chat.metadataOnly) continue
            val canonical = contacts.canonicalKey(chat.id)
            val contact = contacts.find(chat.id)
            byCanonical[canonical] = ContactPickerItem(
                account = state.account,
                jid = contact?.id ?: chat.id,
                alias = contact?.alias?.ifEmpty { null },
                existingChatId = chat.id,
                displayName = contacts.displayChatTitle(chat),
                phone = contacts.displayPhone(chat.id),
                saved = contact?.saved == true,
            )
        }

        for (contact in contacts.all) {
            if (!contact.saved) continue
            if (byCanonical.containsKey(contact.id)) continue
            byCanonical[contact.id] = ContactPickerItem(
                account = state.account,
                jid = contact.id,
                alias = contact.alias.ifEmpty { null },
                existingChatId = null,
                displayName = contacts.displaySender(contact.id),
                phone = contacts.displayPhone(contact.id),
                saved = true,
            )
        }

        for (item in byCanonical.values) {
            if (term.isEmpty() ||
                item.displayName.contains(term, ignoreCase = true) ||
                item.phone?.contains(term, ignoreCase = true) == true ||
                item.account.label.contains(term, ignoreCase = true)
            ) {
                items.add(item)
            }
        }
    }
    return items.sortedWith(
        compareBy<ContactPickerItem> { it.displayName.trimStart('~').lowercase() }
            .thenByDescending { it.saved }
            .thenBy { it.account.label.lowercase() }
            .thenBy { it.jid }
    )
}
