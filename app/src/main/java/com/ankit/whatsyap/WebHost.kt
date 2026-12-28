package com.ankit.whatsyap

import android.app.*
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock.elapsedRealtime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

// Only for best-effort platform and cache operations, never delivery or database writes.
internal inline fun optionalWork(operation: String, action: () -> Unit) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        android.util.Log.w("WhatsYap", "Could not complete $operation")
    } catch (_: java.io.IOException) {
        android.util.Log.w("WhatsYap", "I/O failure during $operation")
    }
}

// A single process owner survives the last Activity.
class WebApp : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val sessions by lazy { LinkedAccounts(this, scope, host) }
    internal val host by lazy { WebHost(this, scope) }
    internal val filters by lazy { ChatFilterStore(this) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) MediaPictures.clear()
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(host)
        scope.launch(Dispatchers.IO) { optionalWork("cache maintenance") { MediaCache.maintain(this@WebApp) } }
        val launched = SystemClock.now()
        scope.launch(Dispatchers.IO) {
            optionalWork("profile photo cleanup") { SavedFaces.tidy(cacheDir, launched) }
            // Staged imports and recordings can survive a process kill before confirmation.
            optionalWork("staged file cleanup") {
                java.io.File(cacheDir, "open-documents").listFiles().orEmpty()
                    .filter { it.name.startsWith("view-") && it.lastModified() < launched }
                    .forEach { it.delete() }
                cacheDir.listFiles().orEmpty().filter {
                    STAGED.any(it.name::startsWith) &&
                        (it.name.endsWith(".part") || it.name.endsWith(".part.mp4")) && it.lastModified() < launched
                }.forEach { it.delete() }
            }
        }
    }
}

private val STAGED = listOf("voice-", "pick-", "fwd-", "share-")

internal fun linkedAccounts(app: Application) = (app as WebApp).sessions

internal class WebHost(private val app: Application, private val scope: CoroutineScope) :
    Application.ActivityLifecycleCallbacks {
    private var started = 0
    private val visible = MutableStateFlow(false)
    private val wifi = MutableStateFlow(false)
    private val switches = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val service = Intent(app, WebService::class.java)
    private var requested = false
    private var running = false
    private var stopWhenStarted = false
    private var title = R.string.link_service
    private val unavailable = MutableStateFlow(false)
    val limited = unavailable.asStateFlow()

    override fun onActivityStarted(activity: Activity) {
        if (activity is MainActivity && ++started == 1) visible.value = true
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity is MainActivity && --started == 0 && !activity.isChangingConfigurations) visible.value = false
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    // Android cuts a background app's network. A pairing code dies with its socket, so phone
    // linking needs the service before any account exists.
    fun watch(accounts: Flow<List<AccountState>>, phoneLinking: Flow<Boolean>) {
        val active = accounts.map { it.isNotEmpty() }.distinctUntilChanged()
        scope.launch {
            active.collectLatest { linked ->
                if (!linked) return@collectLatest
                val manager = app.getSystemService(ConnectivityManager::class.java) ?: return@collectLatest
                val callback = object : ConnectivityManager.NetworkCallback() {
                    // Null after starting without a network, so the first one counts as a change.
                    private var previous: Network? = manager.activeNetwork
                    override fun onAvailable(network: Network) {
                        if (previous != network) switches.tryEmit(Unit)
                        previous = network
                        wifi.value = false
                    }
                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        if (previous == network) wifi.value = allowsAutoDownload(caps)
                    }
                    override fun onLost(network: Network) {
                        if (previous == network) wifi.value = false
                    }
                }
                try {
                    manager.registerDefaultNetworkCallback(callback)
                } catch (_: SecurityException) {
                    return@collectLatest
                } catch (_: RuntimeException) {
                    // Android may reject a registration at its per-UID callback limit.
                    return@collectLatest
                }
                try { awaitCancellation() } finally {
                    wifi.value = false
                    optionalWork("network cleanup") { manager.unregisterNetworkCallback(callback) }
                }
            }
        }
        scope.launch {
            combine(active, phoneLinking, visible, ::Triple).collect { (linked, linking, foreground) ->
                if (!linked && !linking) {
                    stopService()
                    unavailable.value = false
                    return@collect
                }
                stopWhenStarted = false
                val label = if (linked) R.string.link_service else R.string.link_service_pairing
                if (label != title) {
                    title = label
                    if (running) optionalWork("service notification") {
                        app.getSystemService(NotificationManager::class.java)?.notify(SERVICE_NOTIFICATION, notification())
                    }
                }
                if (foreground && !requested) {
                    requested = try {
                        app.startForegroundService(service) != null
                    } catch (_: IllegalStateException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                    unavailable.value = !requested
                }
            }
        }
    }

    // Stopping a service before it calls startForeground crashes the app, so wait for it.
    private fun stopService() {
        if (!requested) return
        if (!running) {
            stopWhenStarted = true
            return
        }
        optionalWork("service shutdown") { app.stopService(service) }
        requested = false
        running = false
        stopWhenStarted = false
    }

    fun startedService() {
        requested = true
        running = true
        unavailable.value = false
        if (stopWhenStarted) stopService()
    }

    fun serviceDenied() {
        requested = false
        running = false
        stopWhenStarted = false
        unavailable.value = true
    }

    // The account no longer receives anything, and nobody would notice until they open the app.
    fun accountStopped(slot: Int, label: String) {
        if (visible.value) return
        optionalWork("account alert") {
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(NotificationChannel(ACCOUNT_CHANNEL,
                app.getString(R.string.account_channel), NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(accountTag(slot), ACCOUNT_NOTIFICATION, Notification.Builder(app, ACCOUNT_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(app.getString(R.string.account_stopped, label))
                .setContentText(app.getString(R.string.account_stopped_body))
                .setAutoCancel(true).setContentIntent(openApp()).build())
        }
    }

    fun accountRecovered(slot: Int) = optionalWork("account alert") {
        app.getSystemService(NotificationManager::class.java)?.cancel(accountTag(slot), ACCOUNT_NOTIFICATION)
    }

    fun accountUnlinked(slot: Int) = optionalWork("filter cleanup") { (app as WebApp).filters.forget("web-$slot-") }

    private fun accountTag(slot: Int) = "whatsyap.account.$slot"

    private fun openApp() = PendingIntent.getActivity(app, 0,
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    fun notification(): Notification {
        val text = app.getString(title)
        app.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(SERVICE_CHANNEL, app.getString(R.string.link_service), NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(app, SERVICE_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text).setOngoing(true).setContentIntent(openApp()).build()
    }

    suspend fun observe(web: WebConnection, writer: AccountWriter): Unit = coroutineScope {
        launch(Dispatchers.IO) {
            combine(wifi, web.state, MediaCache.automaticLimit(app)) { network, state, limit ->
                if (network && state == WebState.Online) limit else 0
            }
                .distinctUntilChanged().collectLatest { limit ->
                    if (limit > 0) optionalWork("automatic downloads") { web.cacheIncoming(writer) }
                }
        }
        launch {
            web.state.map { it == WebState.Online }.distinctUntilChanged().collectLatest { online ->
                if (online) web.followVisibility(visible)
            }
        }
        launch {
            // Also in the background, where we are never announced. The announcement is a second chance.
            combine(web.state.map { it == WebState.Online }, web.announced) { online, here -> online to here }
                .distinctUntilChanged().collect { (online) ->
                    if (online) optionalWork("closed chats") {
                        web.followed?.finishLeaving { AppPreferencesStore.quietClosedChats(app) }
                    }
                }
        }
        val gate = SwitchGate(elapsedRealtime())
        switches.collect {
            if (gate.accept(elapsedRealtime(), web.state.value.canReconnect)) {
                optionalWork("network switch") { web.network(2) }
            }
        }
    }
}

internal fun allowsAutoDownload(caps: NetworkCapabilities) =
    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

// Going away waits, so quick app switches don't send a burst of presence updates.
// A return within the wait cancels it without sending anything.
internal suspend fun WebConnection.followVisibility(visible: Flow<Boolean>, awayAfterMs: Long = 5_000) {
    var sent: Boolean? = null
    visible.collectLatest { shown ->
        if (shown == sent) return@collectLatest
        if (!shown) delay(awayAfterMs)
        // Right after linking, WhatsApp hasn't sent our own name yet and the engine can't announce us. Nobody's
        // typing arrives until it has, so try again a few times.
        for (wait in longArrayOf(2_000, 5_000, 15_000, 60_000, 0)) {
            optionalWork("presence") { if (network(if (shown) 1 else 0)) sent = shown }
            if (sent == shown || !shown || wait == 0L) break
            delay(wait)
        }
    }
}

// The engine waits up to 15 minutes between its own attempts, so a new network has to wake it.
internal class SwitchGate(private val opened: Long) {
    private var last: Long? = null
    fun accept(now: Long, ready: Boolean): Boolean {
        if (!ready || now - opened < 4000 || last?.let { now - it < 20000 } == true) return false
        last = now
        return true
    }
}

private const val SERVICE_CHANNEL = "linked_accounts"
private const val SERVICE_NOTIFICATION = 1
private const val ACCOUNT_CHANNEL = "account_problems"
private const val ACCOUNT_NOTIFICATION = 3

// The system grant keeps the process eligible for messaging. It never opens a second socket.
class WebService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as WebApp
        try {
            startForeground(SERVICE_NOTIFICATION, app.host.notification())
        } catch (_: SecurityException) {
            denied(startId)
        } catch (_: IllegalStateException) {
            denied(startId)
        }
        if (!stopped) {
            val sessions = app.sessions
            if (intent == null || intent.action == Intent.ACTION_BOOT_COMPLETED) {
                recovery?.cancel()
                recovery = CoroutineScope(Dispatchers.Main.immediate).launch {
                    if (sessions.restored()) app.host.startedService() else stopSelf(startId)
                }
            } else app.host.startedService()
        }
        return if (stopped) START_NOT_STICKY else START_STICKY
    }

    private var stopped = false
    private var recovery: Job? = null
    override fun onDestroy() {
        recovery?.cancel()
        super.onDestroy()
    }

    private fun denied(id: Int) {
        stopped = true
        (application as WebApp).host.serviceDenied()
        stopSelf(id)
    }
}
