@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*

/** Backgrounds other WhatsApp apps show as they are, because the colour travels with the text. */
private val BACKGROUNDS = listOf(R.string.ink_blue to STATUS_COLOR, R.string.ink_green to 0xFF1B6B4A.toInt(), R.string.ink_purple to 0xFF6A3FA0.toInt(),
    R.string.ink_red to 0xFFB3364A.toInt(), R.string.ink_orange to 0xFFC45A1B.toInt(), R.string.ink_yellow to 0xFFF2C94C.toInt(), R.string.ink_black to 0xFF20242A.toInt())
private const val FONTS = 4
private const val STATUS_TEXT = 700

/** Who will see it, in words. Null while the phone's choice is being read. */
@Composable
private fun rememberAudience(posts: StatusPosts, account: Account): State<Pair<Boolean, String>?> {
    val failed = stringResource(R.string.audience_offline)
    val nobody = stringResource(R.string.audience_nobody)
    val unsupported = stringResource(R.string.audience_unsupported)
    val answer by produceState<Audience?>(null, account.id) { value = posts.audience(account.id) ?: Audience(-1, "") }
    val now = answer
    val words = when {
        now == null -> null
        now.count < 0 -> true to failed // It waits in the queue, like a message.
        now.mode == "nobody" -> false to nobody
        now.mode == "unsupported" -> false to unsupported
        else -> true to pluralStringResource(when (now.mode) {
            "only" -> R.plurals.audience_only
            "except" -> R.plurals.audience_except
            "unknown" -> R.plurals.audience_unknown
            else -> R.plurals.audience_contacts
        }, now.count, now.count)
    }
    return rememberUpdatedState(words)
}

@Composable
internal fun TextStatusComposer(account: Account, posts: StatusPosts, close: () -> Unit) {
    val field = rememberTextFieldState()
    var color by rememberSaveable { mutableIntStateOf(STATUS_COLOR) }
    var font by rememberSaveable { mutableIntStateOf(0) }
    val audience by rememberAudience(posts, account)
    val focus = remember { FocusRequester() }
    val background by animateColorAsState(Color(color), MaterialTheme.motionScheme.defaultEffectsSpec(), label = "status_background")
    val ink = Color(color).contrastingContentColor()
    LaunchedEffect(Unit) { focus.requestFocus() }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        Column(Modifier.fillMaxSize().background(background).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(close, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(R.string.close), tint = ink) }
                Spacer(Modifier.weight(1f))
                IconButton({ font = (font + 1) % FONTS }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.TextFields, stringResource(R.string.status_font), tint = ink) }
            }
            Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 32.dp), Alignment.Center) {
                val style = MaterialTheme.typography.headlineMedium.statusFont(font).copy(color = ink, textAlign = TextAlign.Center)
                if (field.text.isEmpty()) Text(stringResource(R.string.status_write), style = style, color = ink.copy(alpha = .6f))
                val label = stringResource(R.string.status_write)
                BasicTextField(field, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label }, textStyle = style,
                    cursorBrush = SolidColor(ink), inputTransformation = InputTransformation.maxLengthReject(STATUS_TEXT),
                    lineLimits = TextFieldLineLimits.MultiLine())
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.Center) {
                BACKGROUNDS.forEach { (name, value) ->
                    val label = stringResource(name)
                    Box(Modifier.size(48.dp).clip(CircleShape).selectable(value == color, role = Role.RadioButton) { color = value }
                        .semantics { contentDescription = label }, Alignment.Center) {
                        Box(Modifier.size(if (value == color) 34.dp else 26.dp).background(Color(value), CircleShape).border(2.dp, ink, CircleShape))
                    }
                }
            }
            PostBar(audience, account, field.text.isNotBlank(), ink) {
                posts.text(account, field.text.toString(), color, font)
                close()
            }
        }
    }
}

@Composable
private fun PostBar(audience: Pair<Boolean, String>?, account: Account, ready: Boolean, ink: Color, post: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(account.label, color = ink, style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(audience?.second ?: "…", color = ink.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall)
        }
        Button(post, enabled = ready && audience?.first == true, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.status_post)) }
    }
}

@Composable
internal fun MediaStatusComposer(account: Account, uri: Uri, posts: StatusPosts, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val audience by rememberAudience(posts, account)
    var item by remember { mutableStateOf<StagedAttachment?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    KeepOrientation()
    val caption = rememberTextFieldState()
    val latest by rememberUpdatedState(item)
    DisposableEffect(Unit) { onDispose { latest?.file?.delete() } }
    LaunchedEffect(uri) {
        try {
            val staged = posts.files(account.id).stageAttachment(uri, null)
            item = staged
            if (!staged.spec.kind.visual) problem = R.string.status_wrong_file
            else if (staged.spec.seconds > STATUS_VIDEO_SECONDS) problem = R.string.status_too_long
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { problem = R.string.media_prepare_error }
    }
    Dialog({ if (!sending) close() }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close, shapes = IconButtonDefaults.shapes(), enabled = !sending) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                    Spacer(Modifier.weight(1f))
                    if (item?.spec?.kind == MediaKind.Photo) FilledTonalIconButton({ editing = true }, shapes = IconButtonDefaults.shapes(), enabled = !sending) {
                        Icon(Icons.Rounded.Edit, stringResource(R.string.edit_photo))
                    }
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    val shown = item
                    if (problem != null) Text(stringResource(requireNotNull(problem)), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    else if (shown == null) ContainedLoadingIndicator()
                    else {
                        key(shown.spec) { MediaPreview(shown.file, shown.spec) }
                        OutlinedTextField(caption, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.media_caption)) },
                            inputTransformation = InputTransformation.maxLengthReject(1024), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                            shape = RoundedCornerShape(WhatsYapRadius.Large), enabled = !sending)
                    }
                }
                PostBar(audience, account, item != null && problem == null && !sending, MaterialTheme.colorScheme.onSurface) {
                    val ready = item ?: return@PostBar
                    sending = true
                    scope.launch {
                        try {
                            posts.media(account, ready, caption.text.toString())
                            item = null
                            close()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { problem = R.string.error_status_post }
                        finally { sending = false }
                    }
                }
            }
        }
        val photo = item
        if (editing && photo != null) EditStaged(photo, { editing = false }) { item = it(photo) }
    }
}
