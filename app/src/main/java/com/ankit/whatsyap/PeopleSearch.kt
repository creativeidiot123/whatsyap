package com.ankit.whatsyap

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The vowel signs of Hindi and the accents of other scripts belong to the letter before them.
private fun Char.inWord() = isLetterOrDigit() || category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK

/** Whether [term] starts this name or a word in it. A space in [term] goes on into the next word. */
internal fun String.hasWord(term: String): Boolean {
    // A stand-in such as "+49\u2219\u2219\u221912" is no name, and the digits left in it say little.
    if (none(Char::isLetter) && term.any(Char::isDigit)) return false
    return indices.any { at -> (at == 0 || !this[at - 1].inWord()) && startsWith(term, at, ignoreCase = true) }
}

private val typedNumber = Regex("""\+?[0-9](?:[0-9\s\-()]*[0-9])?""")

/** Whether this address is what someone means by [term]: a word of any name the person has, or the start of their number. */
internal fun ContactBook.isCalled(jid: String, term: String): Boolean {
    val contact = find(jid)
    if (contact != null && listOf(contact.savedName, contact.verifiedName, contact.pushName).any { it.hasWord(term) }) return true
    if (!typedNumber.matches(term)) return false
    val digits = term.filter(Char::isDigit)
    return displayPhone(jid)?.drop(1)?.startsWith(digits) == true
}

/** Someone who can be tagged in a group, with the name and number to show. */
internal class Taggable(val member: GroupMember, val name: String, val phone: String?) {
    fun matches(term: String, contacts: ContactBook): Boolean = term.isEmpty() || name.hasWord(term) ||
        contacts.isCalled(member.jid, term) || member.phone?.let { contacts.isCalled(it, term) } == true
}

private const val MOST_AUTHORS = 500
private const val MOST_TAGGED = 2_000

/** Finds words in messages. "@name" or "@number" also finds what that person wrote and where they were tagged. */
internal suspend fun ChatStore.searchWithPeople(chat: String?, term: String, contacts: ContactBook, limit: Int): List<Message> = withContext(Dispatchers.Default) {
    val words = search(chat, term, limit)
    val who = term.trim().takeIf { it.startsWith('@') }?.drop(1)?.trim().orEmpty()
    if (who.isEmpty()) return@withContext words
    val authors = authors(chat).filter { isPersonJid(it) && contacts.isCalled(it, who) }.take(MOST_AUTHORS)
    val written = if (authors.isEmpty()) emptyList() else writtenBy(chat, authors, limit)
    // A tag is stored as the number behind it, so the name has to be looked up for each.
    val known = HashMap<String, Boolean>()
    val tagged = withTags(chat, MOST_TAGGED).filter { message ->
        MENTION.findAll(message.text).any { tag ->
            known.getOrPut(tag.groupValues[1]) {
                contacts.isCalled("${tag.groupValues[1]}@lid", who) || contacts.isCalled("${tag.groupValues[1]}@s.whatsapp.net", who)
            }
        }
    }
    (words + written + tagged).distinctBy { it.chatId to it.id }.sortedByDescending { it.time }.take(limit)
}
