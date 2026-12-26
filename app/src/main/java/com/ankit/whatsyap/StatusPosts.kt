package com.ankit.whatsyap

import android.app.Application
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

internal const val LIKE = "💚"
/** WhatsApp cuts longer videos, so they are not offered as an update. */
internal const val STATUS_VIDEO_SECONDS = 90

/** How many people an update goes to. The phone's own privacy choice decides. */
internal data class Audience(val count: Int, val mode: String)

/** What the user does with updates. Posting goes through the account's durable queue. */
internal class StatusPosts(
    private val app: Application,
    private val scope: CoroutineScope,
    private val writer: (String) -> AccountWriter?,
    private val report: (Account, Int) -> Unit,
) {
    private val working = MutableStateFlow(emptySet<String>())
    /** Updates with a request on its way, so a second tap does nothing. */
    val busy = working.asStateFlow()

    fun files(account: String) = MediaFiles(app, account)
    fun session(account: String) = writer(account)

    private fun run(account: Account, key: String, failure: Int, action: suspend AccountWriter.() -> Unit): Job? {
        val session = writer(account.id) ?: return null
        if (key in working.value) return null
        working.update { it + key }
        return scope.launch {
            try { session.action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { report(account, failure) }
            finally { working.update { it - key } }
        }
    }

    suspend fun audience(account: String): Audience? {
        val session = writer(account) ?: return null
        val answer = session.signals?.ask(ask("audience", "contacts" to session.store.statusAudience())) as? JSONObject ?: return null
        return Audience(answer.optInt("count"), answer.optString("mode"))
    }

    fun text(account: Account, text: String, background: Int, font: Int) = run(account, "post-" + account.id, R.string.error_status_post) {
        write { check(insertStatus(ownStatus(text.trim(), background, font)) != -1L) }
    }

    suspend fun media(account: Account, item: StagedAttachment, caption: String) {
        val session = requireNotNull(writer(account.id))
        if (item.spec.extra.gif) muteVideo(app, item.file)
        session.write { files(account.id).queueStatus(this, item.file, item.spec.copy(caption = caption.trim(), size = item.file.length())) }
    }

    fun retry(account: Account, status: Status) = run(account, status.id, R.string.error_status_post) {
        write { moveStatus(status.id, Delivery.Failed, Delivery.Pending) }
    }

    fun delete(account: Account, status: Status) = run(account, status.id, R.string.error_status_delete) {
        // One that never left is simply forgotten. After that the server has to be told.
        if (store.dropUnsentStatus(status.id) == 0) {
            check(signals?.ask(ask("delete_status", "id" to status.id, "contacts" to store.statusAudience())) == true)
            write { clearStatus(status.id) }
        }
        optionalWork("update cleanup") { files(account.id).prune(store) }
    }

    fun like(account: Account, status: Status, on: Boolean) = run(account, status.id, R.string.error_status_like) {
        val emoji = if (on) LIKE else ""
        check(signals?.ask(ask("like_status", "id" to status.id, "author" to status.author, "emoji" to emoji)) == true)
        write { likeStatus(status.id, clock.now(), emoji) }
    }

    /** An answer is an ordinary message in the author's chat that points at the update. */
    fun reply(account: Account, status: Status, text: String) = run(account, "reply-" + status.id, R.string.error_queue) {
        val body = text.trim()
        require(body.isNotEmpty() && body.encodeToByteArray().size <= 65536)
        val key = openContact(status.author)
        writeOutgoing(key.chatId) {
            append(Message(key.chatId, UUID.randomUUID().toString(), clock.now(), body, "You", Delivery.Pending,
                quote = status.author + " · " + status.asMessage().quotable, quoteId = STATUS_QUOTE + status.id), keepDraft = true)
        }
    }
}
