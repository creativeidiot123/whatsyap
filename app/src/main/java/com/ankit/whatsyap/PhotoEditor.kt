@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.ankit.whatsyap

import android.graphics.Bitmap

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class EditTool(val title: Int, val icon: ImageVector) {
    Crop(R.string.edit_crop, Icons.Rounded.Crop), Draw(R.string.edit_draw, Icons.Rounded.Draw),
    Text(R.string.edit_text, Icons.Rounded.TextFields), Filter(R.string.edit_filter, Icons.Rounded.AutoFixHigh)
}

private val INKS = listOf(R.string.ink_white to 0xFFFFFFFF, R.string.ink_black to 0xFF000000, R.string.ink_red to 0xFFE53935,
    R.string.ink_orange to 0xFFFB8C00, R.string.ink_yellow to 0xFFFDD835, R.string.ink_green to 0xFF43A047,
    R.string.ink_blue to 0xFF1E88E5, R.string.ink_purple to 0xFF8E24AA).map { it.first to it.second.toInt() }

private const val MAX_STEPS = 60

/** Where the shown part of the picture sits on the screen. */
private class Frame(val shown: Crop, val scale: Float, val origin: Offset, val width: Float, val height: Float) {
    fun spot(at: Offset) = Spot((at.x - origin.x) / scale / width + shown.left, (at.y - origin.y) / scale / height + shown.top)
    fun place(spot: Spot) = Offset(origin.x + (spot.x - shown.left) * width * scale, origin.y + (spot.y - shown.top) * height * scale)
    val rect get() = Rect(origin, Size(shown.width * width * scale, shown.height * height * scale))
}

private fun frame(edit: PhotoEdit, source: Bitmap, box: IntSize, whole: Boolean, inset: Float): Frame {
    val shown = if (whole) Crop() else edit.crop
    val w = edit.width(source).toFloat()
    val h = edit.height(source).toFloat()
    val scale = minOf((box.width - 2 * inset) / (shown.width * w), (box.height - 2 * inset) / (shown.height * h)).coerceAtLeast(.001f)
    return Frame(shown, scale, Offset((box.width - shown.width * w * scale) / 2, (box.height - shown.height * h * scale) / 2), w, h)
}

/** Crop, draw, write and filter. With [square] the result always has four equal sides. */
@Composable
internal fun PhotoEditor(source: Bitmap, square: Boolean, dismiss: () -> Unit, done: (Bitmap) -> Unit) {
    val first = remember(source) {
        PhotoEdit(crop = if (square) Crop.centred(source.height.toFloat() / source.width) else Crop())
    }
    var edit by remember(source) { mutableStateOf(first) }
    val before = remember(source) { mutableStateListOf<PhotoEdit>() }
    var tool by remember { mutableStateOf(EditTool.Crop) }
    var fixed by remember { mutableStateOf(square) }
    var ink by remember { mutableIntStateOf(INKS[2].second) }
    var width by remember { mutableFloatStateOf(.012f) }
    var writing by remember { mutableStateOf<Int?>(null) } // -1 writes a new label.
    var leaving by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    KeepOrientation()
    fun keep() {
        if (before.lastOrNull() == edit) return
        before += edit
        if (before.size > MAX_STEPS) before.removeAt(0)
    }
    fun change(next: PhotoEdit) { if (next != edit) { keep(); edit = next } }
    fun leave() { if (edit == first) dismiss() else leaving = true }
    fun ratio() = if (fixed) edit.height(source).toFloat() / edit.width(source) else null

    Dialog(::leave, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(::leave, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                    IconButton({ before.removeLastOrNull()?.let { edit = it } }, shapes = IconButtonDefaults.shapes(), enabled = before.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, stringResource(R.string.common_undo))
                    }
                    Spacer(Modifier.weight(1f))
                    Button({
                        saving = true
                        scope.launch { done(withContext(Dispatchers.Default) { edit.render(source) }) }
                    }, enabled = !saving, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.edit_done)) }
                }
                Canvas(Modifier.fillMaxWidth().weight(1f).pointerInput(source, tool) {
                    val inset = CROP_INSET.toPx()
                    fun now() = frame(edit, source, size, tool == EditTool.Crop, inset)
                    var drawn = 0
                    when (tool) {
                        EditTool.Crop -> cropGestures(::now, { edit.crop }, ::keep) { x, y, dx, dy ->
                            edit = edit.copy(crop = edit.crop.drag(x, y, dx, dy, ratio()))
                        }
                        EditTool.Draw -> drawGestures(::now, start = { spot ->
                            keep()
                            edit = edit.copy(strokes = edit.strokes + Stroke(ink, width, listOf(spot)))
                            drawn = edit.strokes.size
                        }) { spot ->
                            // Another finger can undo the line while it is being drawn.
                            val stroke = edit.strokes.lastOrNull()?.takeIf { edit.strokes.size == drawn } ?: return@drawGestures
                            edit = edit.copy(strokes = edit.strokes.dropLast(1) + stroke.copy(points = stroke.points + spot))
                        }
                        EditTool.Text -> labelGestures(::now, { edit.labelAt(it, source) }, { writing = it }, ::keep) { index, pan, zoom, turn ->
                            val label = edit.labels.getOrNull(index) ?: return@labelGestures
                            edit = edit.copy(labels = edit.labels.toMutableList().also {
                                it[index] = label.copy(at = Spot((label.at.x + pan.x).coerceIn(0f, 1f), (label.at.y + pan.y).coerceIn(0f, 1f)),
                                    size = (label.size * zoom).coerceIn(.02f, .4f), angle = label.angle + turn)
                            })
                        }
                        EditTool.Filter -> Unit
                    }
                }) {
                    val cropping = tool == EditTool.Crop
                    val at = frame(edit, source, IntSize(size.width.toInt(), size.height.toInt()), cropping, CROP_INSET.toPx())
                    val rect = at.rect
                    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                        drawIntoCanvas {
                            val canvas = it.nativeCanvas
                            canvas.save()
                            canvas.translate(at.origin.x, at.origin.y)
                            canvas.scale(at.scale, at.scale)
                            canvas.translate(-at.shown.left * at.width, -at.shown.top * at.height)
                            edit.draw(canvas, source)
                            canvas.restore()
                        }
                    }
                    if (cropping) cropFrame(Rect(at.place(Spot(edit.crop.left, edit.crop.top)), at.place(Spot(edit.crop.right, edit.crop.bottom))), rect)
                }
                Box(Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(vertical = 8.dp), Alignment.Center) {
                    when (tool) {
                        EditTool.Crop -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ change(edit.turned()) }, shapes = ButtonDefaults.shapes()) {
                                Icon(Icons.AutoMirrored.Rounded.RotateRight, null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.edit_rotate))
                            }
                            if (!square) FilterChip(fixed, {
                                fixed = !fixed
                                if (fixed) change(edit.copy(crop = Crop.centred(edit.height(source).toFloat() / edit.width(source))))
                            }, { Text(stringResource(R.string.shape_square)) }, Modifier.height(40.dp))
                        }
                        EditTool.Draw -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Inks(ink) { ink = it }
                            val label = stringResource(R.string.edit_width)
                            Slider(width, { width = it }, Modifier.widthIn(max = 320.dp).padding(horizontal = 24.dp).semantics { contentDescription = label },
                                valueRange = .004f..(.05f))
                        }
                        EditTool.Text -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Inks(ink) { color ->
                                ink = color
                                if (edit.labels.isNotEmpty()) change(edit.copy(labels = edit.labels.dropLast(1) + edit.labels.last().copy(color = color)))
                            }
                            FilledTonalButton({ writing = -1 }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.edit_text_add)) }
                        }
                        EditTool.Filter -> Filters(source, edit.filter) { change(edit.copy(filter = it)) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 12.dp), Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                    EditTool.entries.forEachIndexed { index, item ->
                        val label = stringResource(item.title)
                        ToggleButton(tool == item, { tool = item }, Modifier.weight(1f).semantics { role = Role.RadioButton }, contentPadding = PaddingValues(4.dp), shapes = when (index) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            EditTool.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        }) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(item.icon, null, Modifier.size(20.dp))
                                Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
        writing?.let { index ->
            val old = edit.labels.getOrNull(index)
            LabelDialog(old?.text.orEmpty(), { writing = null }) { words ->
                writing = null
                val rest = edit.labels.toMutableList()
                val middle = Spot((edit.crop.left + edit.crop.right) / 2, (edit.crop.top + edit.crop.bottom) / 2)
                when {
                    old == null -> if (words.isNotBlank()) rest += Label(words, ink, middle)
                    words.isBlank() -> rest.removeAt(index)
                    else -> rest[index] = old.copy(text = words)
                }
                change(edit.copy(labels = rest))
            }
        }
        if (leaving) AlertDialog({ leaving = false }, { TextButton(dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.edit_discard)) } },
            dismissButton = { TextButton({ leaving = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } },
            title = { Text(stringResource(R.string.edit_discard_title)) })
    }
}

private val CROP_INSET = 24.dp

private fun androidx.compose.ui.graphics.drawscope.DrawScope.cropFrame(crop: Rect, all: Rect) {
    val shade = Color.Black.copy(alpha = .5f)
    drawRect(shade, all.topLeft, Size(all.width, crop.top - all.top))
    drawRect(shade, Offset(all.left, crop.bottom), Size(all.width, all.bottom - crop.bottom))
    drawRect(shade, Offset(all.left, crop.top), Size(crop.left - all.left, crop.height))
    drawRect(shade, Offset(crop.right, crop.top), Size(all.right - crop.right, crop.height))
    drawRect(Color.White, crop.topLeft, crop.size, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
    for (third in 1..2) {
        val x = crop.left + crop.width * third / 3
        val y = crop.top + crop.height * third / 3
        drawLine(Color.White.copy(alpha = .5f), Offset(x, crop.top), Offset(x, crop.bottom), 1.dp.toPx())
        drawLine(Color.White.copy(alpha = .5f), Offset(crop.left, y), Offset(crop.right, y), 1.dp.toPx())
    }
    for (corner in listOf(crop.topLeft, crop.topRight, crop.bottomLeft, crop.bottomRight)) {
        drawCircle(Color.Black.copy(alpha = .4f), 9.dp.toPx(), corner)
        drawCircle(Color.White, 7.dp.toPx(), corner)
    }
}

/** A finger near a side moves that side. Anywhere else inside moves the frame. */
private suspend fun PointerInputScope.cropGestures(frame: () -> Frame, crop: () -> Crop, start: () -> Unit, move: (Int, Int, Float, Float) -> Unit) {
    var x = 0
    var y = 0
    detectDragGestures(onDragStart = { at ->
        val now = frame()
        val a = now.place(Spot(crop().left, crop().top))
        val b = now.place(Spot(crop().right, crop().bottom))
        val near = 32.dp.toPx()
        fun side(at: Float, low: Float, high: Float) = when {
            kotlin.math.abs(at - low) < near && at - low < high - at -> -1
            kotlin.math.abs(at - high) < near -> 1
            else -> 0
        }
        x = side(at.x, a.x, b.x)
        y = side(at.y, a.y, b.y)
        start()
    }) { change, by ->
        change.consume()
        val now = frame()
        move(x, y, by.x / now.scale / now.width, by.y / now.scale / now.height)
    }
}

private suspend fun PointerInputScope.drawGestures(frame: () -> Frame, start: (Spot) -> Unit, move: (Spot) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    if (!frame().rect.contains(down.position)) return@awaitEachGesture
    down.consume()
    start(frame().spot(down.position))
    drag(down.id) {
        if (it.positionChanged()) move(frame().spot(it.position))
        it.consume()
    }
}

/** One finger moves a label, two size and turn it, and a tap opens it. */
private suspend fun PointerInputScope.labelGestures(
    frame: () -> Frame, find: (Spot) -> Int, open: (Int) -> Unit, start: () -> Unit, move: (Int, Offset, Float, Float) -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown()
    val index = find(frame().spot(down.position))
    if (index < 0) return@awaitEachGesture
    down.consume()
    var travel = Offset.Zero
    var moved = false
    while (true) {
        val event = awaitPointerEvent()
        val pan = event.calculatePan()
        travel += pan
        if (!moved && (travel.getDistance() > viewConfiguration.touchSlop || event.changes.count { it.pressed } > 1)) {
            moved = true
            start()
        }
        if (moved) {
            val now = frame()
            move(index, Offset(pan.x / now.scale / now.width, pan.y / now.scale / now.height), event.calculateZoom(), event.calculateRotation())
        }
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) break
    }
    if (!moved) open(index)
}

@Composable
private fun Inks(chosen: Int, pick: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        INKS.forEach { (name, color) ->
            val label = stringResource(name)
            val size by androidx.compose.animation.core.animateDpAsState(if (color == chosen) 34.dp else 26.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "ink")
            Box(Modifier.size(48.dp).clip(CircleShape).selectable(color == chosen, role = Role.RadioButton) { pick(color) }.semantics { contentDescription = label }, Alignment.Center) {
                Box(Modifier.size(size).background(Color(color), CircleShape).border(2.dp, if (color == chosen) colors.primary else colors.outline, CircleShape))
            }
        }
    }
}

@Composable
private fun Filters(source: Bitmap, chosen: PhotoFilter, pick: (PhotoFilter) -> Unit) {
    val small = remember(source) {
        val factor = 160f / maxOf(source.width, source.height)
        source.scale((source.width * factor).toInt().coerceAtLeast(1), (source.height * factor).toInt().coerceAtLeast(1)).asImageBitmap()
    }
    val colors = MaterialTheme.colorScheme
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(PhotoFilter.entries) { filter ->
            val on = filter == chosen
            Column(Modifier.clip(RoundedCornerShape(WhatsYapRadius.Large)).background(if (on) colors.secondaryContainer else Color.Transparent)
                .selectable(on, role = Role.RadioButton) { pick(filter) }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(small, null, Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop,
                    colorFilter = remember(filter) { filter.effect?.asComposeColorFilter() })
                Text(stringResource(filter.title), style = MaterialTheme.typography.labelMedium, color = if (on) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LabelDialog(text: String, dismiss: () -> Unit, save: (String) -> Unit) {
    val field = rememberTextFieldState(text)
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(dismiss, { TextButton({ save(field.text.toString().trim()) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.edit_done)) } },
        dismissButton = { TextButton(dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(android.R.string.cancel)) } },
        text = {
            OutlinedTextField(field, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(stringResource(R.string.edit_text)) },
                inputTransformation = InputTransformation.maxLengthReject(200), lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4))
        })
}
