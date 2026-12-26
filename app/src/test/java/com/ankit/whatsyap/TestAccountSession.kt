package com.ankit.whatsyap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*

fun interface Transport {
    suspend fun send(account: Account, message: Message)
}

object PreviewTransport : Transport {
    override suspend fun send(account: Account, message: Message) { delay(650) }
}

class AccountSession(
    account: Account,
    store: ChatStore,
    private val transport: Transport,
    clock: Clock = SystemClock,
) : AccountWriter(account, store, clock) {
    init { require(!account.live) }

    val state = combine(
        store.connection().filterNotNull(),
        store.summaries(),
        store.statuses(),
        store.appearance(),
        store.contacts().distinctUntilChanged().map(::ContactBook),
    ) { connection, summaries, statuses, appearance, contacts ->
        val display = appearance?.let { account.copy(label = it.label, color = it.color) } ?: account
        AccountState(display, connection.online, summaries, statuses, contacts = contacts)
    }

    suspend fun deliverPending() {
        store.connection().distinctUntilChanged().collectLatest { connection ->
            if (connection?.online != true) return@collectLatest
            while (true) {
                val item = store.nextPending().filterNotNull().first()
                val result = try {
                    transport.send(account, item)
                    Delivery.Sent
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    Delivery.Failed
                }
                store.finish(item.chatId, item.id, result)
            }
        }
    }

    suspend fun receive(events: List<ChatEvent>) = write { receive(events, clock.now()) }

    suspend fun expireDue() = write { expire(clock.now()) }

    suspend fun expireOnTime() = store.watchExpiry(clock, ::expireDue)
}

/** What either lane would send next. */
internal fun ChatStore.nextPending() = combine(nextPending(false), nextPending(true)) { text, upload -> text ?: upload }
