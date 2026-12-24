package com.ankit.whatsyap

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatActionsAndPrefsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val account = previewAccounts[0]
    private var database: AccountDatabase? = null
    private val chatId = "compose"
    private val start = 10_000_000L

    private suspend fun store(): ChatStore {
        val db = database ?: AccountDatabase.open(context, account).also { database = it }
        return db.store().apply { initialize(sampleChats(account, start)) }
    }

    @Test fun sharedMediaIsBoundedAndFollowsRevocationsAndExpiry() = runBlocking {
        val store = store()
        val photo = MediaSpec(MediaKind.Photo, "image/jpeg", "", 1200)
        val base = Message(chatId, "0", start, "", "Ana", Delivery.Incoming, media = photo)
        repeat(91) { store.append(base.copy(id = it.toString(), time = start + it)) }
        store.append(base.copy(id = "revoked", time = start + 92, revoked = true))
        store.append(base.copy(id = "expired", time = start + 93, expiresAt = start + 95))
        store.append(base.copy(id = "text", time = start + 94, media = null))
        val rows = store.sharedMedia(chatId).first()
        assertEquals(90, rows.size)
        assertEquals("expired", rows.first().id)
        assertEquals((2..90).map { it.toString() }, galleryItems(rows, start + 95).map { it.id })
        store.expire(start + 95)
        assertEquals((90 downTo 1).map { it.toString() }, store.sharedMedia(chatId).first().map { it.id })
    }

    @After
    fun cleanup() {
        database?.close()
        database = null
        context.deleteDatabase("preview-${account.id}.db")
        context.getSharedPreferences("whatsyap_prefs", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun archiveMuteAndReadStateUpdateLocally() = runBlocking {
        val store = store()
        store.setArchivedLocal(chatId, true, start + 1_000)
        assertTrue(store.find(chatId)!!.archived)

        store.setArchivedLocal(chatId, false, start + 2_000)
        assertFalse(store.find(chatId)!!.archived)

        store.setMutedLocal(chatId, Long.MAX_VALUE, start + 3_000)
        assertTrue(store.find(chatId)!!.isMutedNow(start + 4_000))

        store.setMutedLocal(chatId, 0L, start + 5_000)
        assertFalse(store.find(chatId)!!.isMutedNow(start + 5_000))

        store.setChatReadLocal(chatId, read = false, at = start + 6_000)
        assertTrue(store.find(chatId)!!.unread >= 1)

        store.setChatReadLocal(chatId, read = true, at = start + 7_000)
        assertEquals(0, store.find(chatId)!!.unread)
    }

    @Test
    fun clearAndDeleteChatRemoveMessagesAndHideDeletedThread() = runBlocking {
        val store = store()
        store.saveDraft(chatId, "unsent draft", null)
        store.clearChatLocal(chatId, start + 100_000, deleteChat = false)
        assertTrue(store.history(chatId, 50).first().isEmpty())
        assertFalse(store.find(chatId)!!.metadataOnly)
        assertEquals("unsent draft", store.find(chatId)!!.draft)

        store.clearChatLocal(chatId, start + 200_000, deleteChat = true)
        val deleted = store.find(chatId)!!
        assertTrue(deleted.metadataOnly)
        assertEquals("", deleted.draft)
    }

    @Test
    fun editOwnAndRevokeLocalPreserveInvariants() = runBlocking {
        val store = store()
        store.append(Message(chatId, "mine-1", start + 10_000, "original", "You", Delivery.Sent))
        store.append(Message(chatId, "in-1", start + 11_000, "theirs", "Sam", Delivery.Incoming), unread = true)
        store.append(Message(chatId, "reply-1", start + 12_000, "rep", "You", Delivery.Sent, quote = "You · original", quoteId = "mine-1"))
        store.saveDraft(chatId, "draft", "mine-1")

        store.editOwnMessageLocal(chatId, "mine-1", "edited text")
        store.editOwnMessageLocal(chatId, "in-1", "should not edit incoming")
        assertEquals("edited text", store.message(chatId, "mine-1")!!.text)
        assertEquals("theirs", store.message(chatId, "in-1")!!.text)

        store.revokeMessageLocal(chatId, "mine-1")
        val gone = store.message(chatId, "mine-1")!!
        assertTrue(gone.revoked)
        assertEquals("", gone.text)
        assertNull(store.message(chatId, "reply-1")!!.quote)
        assertNull(store.find(chatId)!!.replyTo)

        store.editOwnMessageLocal(chatId, "mine-1", "cannot revive revoked")
        assertEquals("", store.message(chatId, "mine-1")!!.text)
    }

    @Test
    fun appPreferencesPersistAcrossStoreInstances() {
        val first = AppPreferencesStore(context)
        assertEquals(AppThemePreference.SYSTEM, first.state.value.theme)
        assertTrue(first.state.value.haptics)
        assertFalse(first.state.value.showUnreadFilter)

        first.setTheme(AppThemePreference.AMOLED)
        first.setHaptics(false)
        first.setShowUnreadFilter(true)

        val reloaded = AppPreferencesStore(context)
        assertEquals(AppThemePreference.AMOLED, reloaded.state.value.theme)
        assertFalse(reloaded.state.value.haptics)
        assertTrue(reloaded.state.value.showUnreadFilter)
    }

    @Test
    fun copyableTextSkipsCaptionlessMediaPlaceholdersAndRevokedMessages() {
        val plain = Message(chatId, "m1", start, "  hello  ", "You", Delivery.Sent)
        assertEquals("hello", plain.copyableText())

        val revoked = plain.copy(revoked = true)
        assertEquals("", revoked.copyableText())

        val photoNoCaption = Message(
            chatId, "m2", start, "Photo", "You", Delivery.Sent,
            media = MediaSpec(MediaKind.Photo, "image/jpeg", "", 100L, caption = ""),
        )
        assertEquals("", photoNoCaption.copyableText())

        val photoWithCaption = photoNoCaption.copy(
            media = photoNoCaption.media!!.copy(caption = "  Sunset  "),
        )
        assertEquals("Sunset", photoWithCaption.copyableText())
    }

    @Test
    fun starPinAndReactionsPersistAndClearOnRevoke() = runBlocking {
        val store = store()
        store.append(Message(chatId, "act-1", start + 10_000, "hello", "You", Delivery.Sent))
        store.setStarredLocal(chatId, "act-1", true)
        store.setPinnedLocal(chatId, "act-1", start + 90_000)
        store.setReactionLocal(chatId, "act-1", "You", "❤️")
        store.setReactionLocal(chatId, "act-1", "111@s.whatsapp.net", "❤️")
        store.setReactionLocal(chatId, "act-1", "222@s.whatsapp.net", "👍")

        val updated = store.message(chatId, "act-1")!!
        assertTrue(updated.starred)
        assertTrue(updated.isPinnedNow(start + 20_000))
        assertFalse(updated.isPinnedNow(start + 100_000))
        val badges = summarizeMessageReactions(updated.reactions)
        assertEquals(2, badges.size)
        assertEquals(ReactionBadge("❤️", 2, true), badges[0])
        assertEquals(ReactionBadge("👍", 1, false), badges[1])

        // Removing own reaction keeps other reactors intact.
        store.setReactionLocal(chatId, "act-1", "You", "")
        val afterRemove = store.message(chatId, "act-1")!!
        assertNull(parseMessageReactions(afterRemove.reactions)["You"])
        assertEquals(2, summarizeMessageReactions(afterRemove.reactions).size)

        // Revoking clears star, pin, and reactions.
        store.revokeMessageLocal(chatId, "act-1")
        val revoked = store.message(chatId, "act-1")!!
        assertFalse(revoked.starred)
        assertEquals(0L, revoked.pinnedUntil)
        assertEquals("", revoked.reactions)
    }

    @Test
    fun batchEventsDecodeAndApplyStarReactionAndPinInChat() = runBlocking {
        val store = store()
        val peer = "15551234567@s.whatsapp.net"
        store.receive(
            listOf(
                ChatEvent.Received(Message(peer, "m-1", start + 1_000, "hi", peer, Delivery.Incoming), peer, false),
                ChatEvent.Starred(peer, null, "m-1", starred = true, at = start + 2_000),
                ChatEvent.Reaction(peer, null, "m-1", reactor = peer, emoji = "😂", at = start + 3_000),
                ChatEvent.PinInChat(peer, null, "m-1", pinned = true, at = start + 4_000, until = start + 90_000),
            ),
            now = start + 5_000,
        )
        val msg = store.message(peer, "m-1")!!
        assertTrue(msg.starred)
        assertEquals("😂", parseMessageReactions(msg.reactions)[peer])
        assertEquals(start + 90_000, msg.pinnedUntil)
        assertEquals(listOf("m-1"), store.pinnedMessages(peer).first().map { it.id })

        store.receive(
            listOf(
                ChatEvent.Starred(peer, null, "m-1", starred = false, at = start + 6_000),
                ChatEvent.Reaction(peer, null, "m-1", reactor = peer, emoji = "", at = start + 7_000),
                ChatEvent.PinInChat(peer, null, "m-1", pinned = false, at = start + 8_000, until = 0L),
            ),
            now = start + 9_000,
        )
        val cleared = store.message(peer, "m-1")!!
        assertFalse(cleared.starred)
        assertEquals("", cleared.reactions)
        assertEquals(0L, cleared.pinnedUntil)
    }

    @Test
    fun multiSelectEligibilityFollowsWhatsAppRules() {
        val now = start + 30 * 60_000L
        val ownRecent = Message(chatId, "o1", now - 5 * 60_000L, "mine", "You", Delivery.Sent)
        val ownOlder = Message(chatId, "o2", now - 20 * 60_000L, "mine2", "You", Delivery.Delivered)
        val ownTooOldToRevoke = Message(chatId, "o3", now - 61L * 60 * 60_000L, "old", "You", Delivery.Read)
        val incoming = Message(chatId, "i1", now - 2 * 60_000L, "theirs", "Sam", Delivery.Incoming)

        assertTrue(canEditSelectedMessage(ownRecent, live = true, now = now))
        assertFalse(canEditSelectedMessage(ownOlder, live = true, now = now))
        assertFalse(canEditSelectedMessage(incoming, live = true, now = now))

        assertTrue(canRevokeSelectedMessages(listOf(ownRecent, ownOlder), live = true, now = now))
        assertFalse(canRevokeSelectedMessages(listOf(ownRecent, incoming), live = true, now = now))
        assertFalse(canRevokeSelectedMessages(listOf(ownRecent, ownTooOldToRevoke), live = true, now = now))
    }

    @Test
    fun decodeBatchHandlesStarReactionAndPinInChatFrames() {
        val out = java.io.ByteArrayOutputStream()
        val data = java.io.DataOutputStream(out)
        fun writeField(s: String) {
            val bytes = s.encodeToByteArray()
            data.writeInt(bytes.size)
            data.write(bytes)
        }
        data.writeInt(2) // version 2
        data.writeInt(3) // 3 records

        // Kind 26: Starred
        data.writeByte(26); data.writeByte(1); data.writeLong(1000L); data.writeLong(0L)
        writeField("15551234567@s.whatsapp.net"); writeField(""); writeField("msg-1"); writeField(""); writeField("")

        // Kind 27: Reaction (group = 1, fromMe = 0 -> flags = 1)
        data.writeByte(27); data.writeByte(1); data.writeLong(2000L); data.writeLong(0L)
        writeField("123@g.us"); writeField(""); writeField("msg-1"); writeField("15559999999@s.whatsapp.net"); writeField("🔥")

        // Kind 28: PinInChat (pinned = 1)
        data.writeByte(28); data.writeByte(1); data.writeLong(3000L); data.writeLong(89_400_000L)
        writeField("15551234567@s.whatsapp.net"); writeField(""); writeField("msg-1"); writeField(""); writeField("")

        val decoded = decodeBatch(out.toByteArray())
        assertNotNull(decoded)
        assertEquals(3, decoded!!.size)
        assertEquals(ChatEvent.Starred("15551234567@s.whatsapp.net", null, "msg-1", true, 1000L), decoded[0])
        assertEquals(ChatEvent.Reaction("123@g.us", null, "msg-1", "15559999999@s.whatsapp.net", "🔥", 2000L), decoded[1])
        assertEquals(ChatEvent.PinInChat("15551234567@s.whatsapp.net", null, "msg-1", true, 3000L, 89_400_000L), decoded[2])
    }
}
