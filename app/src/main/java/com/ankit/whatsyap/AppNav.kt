package com.ankit.whatsyap

import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.material3.adaptive.separatingVerticalHingeBounds
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

/** A page of the app. Sheets, the status viewer and channels are drawn over the pages and aren't part of this. */
internal sealed interface Screen {
    data object Home : Screen
    data class Chat(val key: ThreadKey) : Screen
    data object Settings : Screen
    data class AccountPage(val account: String) : Screen
}

/** Where the user is. The only owner of the back stack, which always starts with [Screen.Home]. */
@Stable
internal class AppNav(start: List<Screen> = listOf(Screen.Home), from: PinPlace = PinPlace.Chats) {
    var stack by mutableStateOf(start)
        private set
    val chat: ThreadKey? get() = stack.firstNotNullOfOrNull { (it as? Screen.Chat)?.key }

    /** The list the chat was opened from. Its own Pin button counts for that list, whatever tab shows by then. */
    var place by mutableStateOf(from)
        private set

    /** Counts the calls of [openChat], so a chat that is already open notices when it is opened again. */
    var visits by mutableIntStateOf(0)
        private set

    /** One chat is open at a time, and opening it leaves everything that was above it. */
    fun openChat(key: ThreadKey, from: PinPlace = PinPlace.Chats) {
        place = from
        stack = listOf(Screen.Home, Screen.Chat(key))
        visits++
    }

    fun open(screen: Screen) { if (screen !in stack) stack = stack + screen }

    /** Names the page being left, so a second tap while it slides away does nothing. */
    fun leave(screen: Screen) {
        val at = stack.indexOf(screen)
        if (at > 0) stack = stack.take(at)
    }

    fun closeChat() { stack = stack.filter { it !is Screen.Chat } }

    /** Drops pages of accounts that are gone, so they can't come back with the next one. */
    fun keep(accounts: Set<String>) {
        stack = stack.filter { screen ->
            when (screen) {
                is Screen.Chat -> screen.key.accountId in accounts
                is Screen.AccountPage -> screen.account in accounts
                Screen.Home, Screen.Settings -> true
            }
        }
    }

    companion object {
        val Saver = listSaver<AppNav, String>(
            save = { nav ->
                nav.stack.flatMap { screen ->
                    when (screen) {
                        Screen.Home -> listOf("home", "", "")
                        is Screen.Chat -> listOf(if (nav.place == PinPlace.Communities) "community chat" else "chat", screen.key.accountId, screen.key.chatId)
                        Screen.Settings -> listOf("settings", "", "")
                        is Screen.AccountPage -> listOf("account", screen.account, "")
                    }
                }
            },
            restore = { saved ->
                AppNav(from = if ("community chat" in saved) PinPlace.Communities else PinPlace.Chats, start = saved.chunked(3) { (kind, account, chat) ->
                    when (kind) {
                        "chat", "community chat" -> Screen.Chat(ThreadKey(account, chat))
                        "settings" -> Screen.Settings
                        "account" -> Screen.AccountPage(account)
                        else -> Screen.Home
                    }
                })
            },
        )
    }
}

/** The chat a page shows, or null while it hasn't loaded or once it is gone. */
internal fun List<AccountState>.chatAt(key: ThreadKey?): Chat? = find { it.account.id == key?.accountId }
    ?.summaries?.find { it.chat.id == key?.chatId && !it.chat.isCommunityParent }?.chat

/** The part of the stack that has something to show. A chat that is still being created waits behind the inbox. */
internal fun List<Screen>.ready(accounts: List<AccountState>) = filter { screen ->
    when (screen) {
        is Screen.Chat -> accounts.chatAt(screen.key) != null
        is Screen.AccountPage -> accounts.any { it.account.id == screen.account }
        Screen.Home, Screen.Settings -> true
    }
}

internal val TWO_PANE_WIDTH = 600.dp

/**
 * Shows the top of [wanted], or the inbox beside a chat when [width] has space for both. A chat opens once [load] is done.
 * [page] gets true when it shares the window with another page. Pages fill the window, so a moving one has no gap at
 * the system bars, and their content keeps clear of the bars and the keyboard. [Screen.Home] does that for each tab.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
internal fun AppPages(wanted: List<Screen>, width: Dp, leave: (Screen) -> Unit, choose: @Composable () -> Unit,
    load: suspend (ThreadKey) -> Unit, page: @Composable (Screen, Boolean) -> Unit) {
    val stack = rememberLoaded(wanted, load)
    val wide = width >= TWO_PANE_WIDTH
    // NavDisplay keeps an entry for as long as the stack stays the same, so entries must read the latest page.
    val content by rememberUpdatedState(page)
    val empty by rememberUpdatedState(choose)
    val shared by rememberUpdatedState(wide)
    val open by rememberUpdatedState(stack)
    val hinges = currentWindowAdaptiveInfoV2().windowPosture.separatingVerticalHingeBounds
    val panes = PaneScaffoldDirective(
        maxHorizontalPartitions = if (wide) 2 else 1, horizontalPartitionSpacerSize = 0.dp,
        maxVerticalPartitions = 1, verticalPartitionSpacerSize = 0.dp,
        defaultPanePreferredWidth = (width * .42f).coerceIn(300.dp, 400.dp), defaultPanePreferredHeight = 420.dp,
        excludedBounds = hinges,
        shouldAutoFocusCurrentDestination = false, // It would open the keyboard along with the chat.
    )
    // By default Back would leave the app here, because closing a chat changes neither pane.
    val sideBySide = rememberListDetailSceneStrategy<Screen>(
        backNavigationBehavior = BackNavigationBehavior.PopLatest, directive = panes)
    val motion = rememberPageMotion()
    // Navigation compares these to tell whether a page is still the same. With new ones after every change of the stack,
    // a page that is let go after a swipe would vanish instead of finishing its way.
    val list = remember { ListDetailSceneStrategy.listPane(detailPlaceholder = { empty() }) }
    val detail = remember { ListDetailSceneStrategy.detailPane() }
    NavDisplay(
        backStack = stack, modifier = Modifier.fillMaxSize(), onBack = { leave(stack.last()) },
        sceneStrategies = listOf(sideBySide),
        transitionSpec = { motion.push }, popTransitionSpec = { motion.pop }, predictivePopTransitionSpec = { motion.swipe },
        entryProvider = { screen ->
            NavEntry(screen, metadata = when (screen) {
                Screen.Home -> list
                is Screen.Chat -> detail
                Screen.Settings, is Screen.AccountPage -> emptyMap()
            }) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer)
                    .untouchable(screen !in open).then(if (screen == Screen.Home) Modifier else Modifier.safeDrawingPadding())) {
                    content(screen, shared)
                }
            }
        },
    )
    // Navigation doesn't know the waiting chat yet, so Back would leave the app or the wrong chat. The last handler wins.
    BackHandler(stack != wanted) { leave(wanted.last()) }
}

/** A page that is leaving still lies on top until it is gone, and must not take taps by then. */
private fun Modifier.untouchable(leaving: Boolean) = if (!leaving) this else pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

/**
 * A full-screen page over the whole app, such as a channel. It moves like the pages of [AppPages], and Back calls [close].
 * The last [value] stays visible while it leaves.
 */
@Composable
internal fun <T : Any> PageOver(value: T?, key: (T) -> Any, close: () -> Unit, page: @Composable (T) -> Unit) {
    val motion = rememberPageMotion()
    val scope = rememberCoroutineScope()
    val target = value?.let(key)
    val wanted by rememberUpdatedState(target)
    val way = remember { SeekableTransitionState(target) }
    var swiped by remember { mutableStateOf(false) }
    LaunchedEffect(target) {
        if (target != null) swiped = false
        way.animateTo(target)
        swiped = false
    }
    // Added along with the page, so it comes before the handlers below the page and after those of the page itself.
    if (target != null) PredictiveBackHandler { swipe ->
        try {
            swipe.collect { event ->
                if (wanted != target) return@collect
                swiped = true
                way.seekTo(event.progress, null)
            }
            if (wanted == target) close()
        } catch (cancelled: CancellationException) {
            if (swiped && wanted == target) scope.launch {
                animate(way.fraction, 0f, animationSpec = tween((SWAP_MS * way.fraction).toInt())) { at, _ -> launch { if (at > 0) way.seekTo(at) else way.snapTo(target) } }
                swiped = false
            }
            throw cancelled
        }
    }
    rememberTransition(way, "page_over").AnimatedContent(Modifier.fillMaxSize(), transitionSpec = {
        (if (swiped) motion.swipe else if (targetState == null) motion.pop else motion.push) using null
    }) { shown ->
        val last = remember { arrayOfNulls<Any>(1) }
        value?.takeIf { key(it) == shown }?.let { last[0] = it }
        @Suppress("UNCHECKED_CAST")
        (last[0] as T?)?.let { Box(Modifier.fillMaxSize().untouchable(shown != target)) { page(it) } }
    }
}
