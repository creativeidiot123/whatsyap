package com.ankit.whatsyap

import androidx.room.*

// [first] is set on the first linked account, which has no color until someone picks one.
data class Account(val id: String, val label: String, val color: Int? = null, val first: Boolean = false)

// Each database belongs to one account. A null color uses its default, zero hides the accent.
@Entity
data class AccountAppearance(@PrimaryKey val id: Int = 1, val label: String, val color: Int?)
data class ThreadKey(val accountId: String, val chatId: String)

@Entity
data class Chat(
    @PrimaryKey val id: String,
    val title: String,
    val groupChat: Boolean = false,
    val pinned: Boolean = false,
    val unread: Int = 0,
    val updated: Long = 0,
    val draft: String = "",
    val replyTo: String? = null,
    @ColumnInfo(defaultValue = "0") val mutedUntil: Long = 0,
    @ColumnInfo(defaultValue = "0") val archived: Boolean = false,
    @ColumnInfo(defaultValue = "0") val readThrough: Long = 0,
    @ColumnInfo(defaultValue = "0") val metadataOnly: Boolean = false,
    @ColumnInfo(defaultValue = "0") val clearedThrough: Long = 0,
    // Not used any more. It ordered the pins that came from WhatsApp.
    @ColumnInfo(defaultValue = "0") val pinAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val muteAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val archiveAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val isCommunityParent: Boolean = false,
    @ColumnInfo(defaultValue = "") val parentGroupId: String = "",
    @ColumnInfo(defaultValue = "0") val isDefaultSubgroup: Boolean = false,
    @ColumnInfo(defaultValue = "") val description: String = "",
    @ColumnInfo(defaultValue = "0") val memberCount: Int = 0,
    // Seconds until new messages disappear, 0 when the timer is off.
    @ColumnInfo(defaultValue = "0") val timer: Int = 0,
    @ColumnInfo(defaultValue = "0") val timerAt: Long = 0,
    @ColumnInfo(defaultValue = "0") val locked: Boolean = false,
    @ColumnInfo(defaultValue = "0") val lockAt: Long = 0,
    // A group pinned inside its community. [pinned] is its pin in Chats.
    @ColumnInfo(defaultValue = "0") val communityPinned: Boolean = false,
) {
    fun pinnedIn(place: PinPlace) = if (place == PinPlace.Communities) communityPinned else pinned
}

/** The lists a chat can be pinned in. Each has its own pins, which stay in this app. */
enum class PinPlace { Chats, Communities }

// The inbox preview is read from the newest visible message, never stored a second time.
data class ChatSummary(
    @Embedded val chat: Chat,
    val lastAuthor: String?,
    val lastText: String?,
    val latestDelivery: Delivery?,
    val lastNote: String? = null,
)

data class InboxRow(
    val account: Account,
    val summary: ChatSummary,
    val online: Boolean,
    val contacts: ContactBook = ContactBook.Empty,
) {
    val chat get() = summary.chat
    val key get() = ThreadKey(account.id, chat.id)
    val displayTitle get() = contacts.displayChatTitle(chat)
    val displayLastAuthor get() = summary.lastAuthor?.let(contacts::displaySender)
}

enum class Delivery(@param:androidx.annotation.StringRes internal val label: Int) {
    Incoming(R.string.message_status_incoming), Pending(R.string.message_status_pending),
    Unconfirmed(R.string.message_status_unconfirmed), Sent(R.string.message_status_sent),
    Failed(R.string.message_status_failed), Delivered(R.string.message_status_delivered),
    Read(R.string.message_status_read)
}

@Entity(
    primaryKeys = ["chatId", "id"],
    indices = [Index("chatId", "time"), Index("delivery", "time"), Index("expiresAt"),
        Index("chatId", "quoteId"), Index("readState")],
    foreignKeys = [ForeignKey(entity = Chat::class, parentColumns = ["id"], childColumns = ["chatId"])]
)
data class Message(
    val chatId: String,
    val id: String,
    val time: Long,
    val text: String,
    val author: String,
    val delivery: Delivery,
    val quote: String? = null,
    val quoteId: String? = null,
    // Absolute time from the sender. The row is removed once the clock passes it.
    val expiresAt: Long? = null,
    // 0 = history, outgoing or read. 1 = unread live message. 2 = locally read, receipt pending.
    @ColumnInfo(defaultValue = "0") val readState: Int = 0,
    // Deleted for everyone. The row stays with no content so a replay can't restore it.
    @ColumnInfo(defaultValue = "0") val revoked: Boolean = false,
    val media: MediaSpec? = null,
    @ColumnInfo(defaultValue = "0") val starred: Boolean = false,
    @ColumnInfo(defaultValue = "0") val pinnedUntil: Long = 0,
    @ColumnInfo(defaultValue = "") val reactions: String = "",
    // What this row is when it isn't plain text: "code\nvalue...", worded by MessageNotes.
    @ColumnInfo(defaultValue = "") val note: String = "",
    // When the shown text was last edited, 0 for the original.
    @ColumnInfo(defaultValue = "0") val editedAt: Long = 0,
    // How often it was forwarded before it got here.
    @ColumnInfo(defaultValue = "0") val forwarded: Int = 0,
    // Removed for this account only. Kept empty, like a revoke, so a replay can't restore it.
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
    // Who chose what in a poll, and the preview of a link. MessageExtras reads both.
    @ColumnInfo(defaultValue = "") val votes: String = "",
    @ColumnInfo(defaultValue = "") val link: String = "",
    // The number WhatsApp refused it with, or HELD_BACK. 0 when it wasn't refused, or gave no number.
    @ColumnInfo(defaultValue = "0") val refusal: Int = 0,
) {
    val noteCode get() = note.substringBefore('\n')
    /** A line about the group itself, not something a person wrote. */
    val system get() = note.startsWith("group_")
    val mine get() = delivery != Delivery.Incoming
    fun isPinnedNow(now: Long = SystemClock.now()): Boolean = !revoked && pinnedUntil > now
    fun copyableText(): String = when {
        revoked || system -> ""
        media != null -> media.caption.trim()
        note.isNotEmpty() -> noteBody(note).trim()
        else -> text.trim()
    }
    fun canQuoteLive(now: Long = SystemClock.now()) = !revoked && !system && noteCode != NOTE_WAITING &&
        (expiresAt ?: Long.MAX_VALUE) > now &&
        delivery !in listOf(Delivery.Pending, Delivery.Failed, Delivery.Unconfirmed) &&
        (mine || author.endsWith("@lid") || author.endsWith("@s.whatsapp.net"))
}

// Who got or read an own group message. Ticks turn only once every member is here.
@Entity(primaryKeys = ["chatId", "id", "member"],
    foreignKeys = [ForeignKey(entity = Message::class, parentColumns = ["chatId", "id"],
        childColumns = ["chatId", "id"], onDelete = ForeignKey.CASCADE, onUpdate = ForeignKey.CASCADE)])
data class GroupReceipt(
    val chatId: String,
    val id: String,
    val member: String,
    val deliveredAt: Long,
    val readAt: Long = 0,
)

const val STATUS_LIFETIME = 24 * 60 * 60_000L

// An update by a contact, or our own. Ids are unique within one account. Rows go away at expiresAt.
@Entity(indices = [Index("expiresAt"), Index("author", "time")])
data class Status(
    @PrimaryKey val id: String,
    val author: String,
    val text: String,
    val background: Int,
    val time: Long,
    val expiresAt: Long,
    val seen: Boolean = false,
    // Deleted by its author. Kept empty until it expires so a replay can't restore it.
    val revoked: Boolean = false,
    val media: MediaSpec? = null,
    @ColumnInfo(defaultValue = "0") val font: Int = 0,
    // Incoming for a contact's update. Our own go through the same steps as a message.
    @ColumnInfo(defaultValue = "Incoming") val delivery: Delivery = Delivery.Incoming,
    // Who saw our own update, see MessageExtras.
    @ColumnInfo(defaultValue = "") val viewers: String = "",
) {
    val mine get() = delivery != Delivery.Incoming
}

// What a transport hands over, in batches. A batch commits in one transaction.
sealed interface ChatEvent {
    data class Received(val message: Message, val title: String, val groupChat: Boolean, val alias: String? = null,
        val historical: Boolean = false) : ChatEvent
    data class Update(val chat: String, val alias: String?, val kind: Int, val at: Long, val value: String) : ChatEvent
    data class Edit(val chat: String, val alias: String?, val id: String, val body: String, val sender: String,
        val at: Long = 0, val mine: Boolean = false) : ChatEvent
    data class Starred(val chat: String, val alias: String?, val id: String, val starred: Boolean, val at: Long) : ChatEvent
    data class Reaction(val chat: String, val alias: String?, val id: String, val reactor: String, val emoji: String, val at: Long) : ChatEvent
    data class PinInChat(val chat: String, val alias: String?, val id: String, val pinned: Boolean, val at: Long, val until: Long) : ChatEvent
    // A null sender is this account's own decision (here, or in its phone's history). Anyone else must be allowed to delete the target.
    data class Revoked(val chatId: String, val id: String, val time: Long, val groupChat: Boolean = false,
        val alias: String? = null, val sender: String? = null, val mine: Boolean = false,
        val admin: Boolean = false) : ChatEvent
    // Removed or read on another device of this account.
    data class HiddenHere(val chat: String, val alias: String?, val id: String, val time: Long) : ChatEvent
    data class ReadHere(val chat: String, val alias: String?, val id: String) : ChatEvent
    data class MemberReceipt(val chat: String, val id: String, val member: String, val read: Boolean,
        val at: Long, val others: Int) : ChatEvent
    data class Progress(val chatId: String, val alias: String?, val id: String, val level: Delivery,
        val refusal: Int = 0) : ChatEvent
    data class StatusPosted(val status: Status) : ChatEvent
    /** A null emoji is a view. An empty one takes a like back. */
    data class StatusSeen(val id: String, val by: String, val emoji: String?, val at: Long) : ChatEvent
    /** Option hashes, because the poll itself may be stored under another address. */
    data class Vote(val chat: String, val alias: String?, val id: String, val voter: String,
        val options: List<String>, val at: Long) : ChatEvent
    data class Link(val chat: String, val alias: String?, val id: String, val card: String) : ChatEvent
    data class StatusRevoked(val id: String, val time: Long) : ChatEvent
    data class CommunityMeta(
        val chatId: String,
        val title: String,
        val isParent: Boolean,
        val parentGroupId: String,
        val isDefaultSubgroup: Boolean,
        val description: String,
        val memberCount: Int,
        val updated: Long = 0,
    ) : ChatEvent
    data class ContactSync(
        val jid: String,
        val alias: String?,
        val hasSaved: Boolean,
        val isSaved: Boolean,
        val hasPush: Boolean,
        val hasVerified: Boolean,
        val at: Long,
        val savedName: String,
        val pushName: String,
        val verifiedName: String,
    ) : ChatEvent
}

// The receipt worker never needs message bodies or quoted content.
data class PendingRead(val cursor: Long, val chatId: String, val id: String, val author: String, val expiresAt: Long?)
data class MessageRef(val chatId: String, val id: String)

@Entity
data class Connection(@PrimaryKey val id: Int = 1, val online: Boolean = true)
