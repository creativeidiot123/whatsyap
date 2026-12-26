package com.ankit.whatsyap

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val SheetTopShape = RoundedCornerShape(topStart = WhatsYapRadius.Sheet, topEnd = WhatsYapRadius.Sheet)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AttachmentPickerSheet(
    photoQuality: PhotoQuality,
    onPhotoQualityChange: (PhotoQuality) -> Unit,
    onGallery: () -> Unit,
    onTakePhoto: () -> Unit,
    onRecordVideo: () -> Unit,
    onDocument: () -> Unit,
    onAudio: () -> Unit,
    tools: ((ChatTool) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LocalWaColors.current.elevatedBar,
        shape = SheetTopShape,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.attachments), style = MaterialTheme.typography.titleLargeEmphasized, color = scheme.onSurface)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FeaturedAttachmentTile(
                    icon = Icons.Rounded.PhotoLibrary,
                    title = stringResource(R.string.media_gallery),
                    subtitle = stringResource(R.string.media_gallery_subtitle),
                    containerColor = scheme.primaryContainer,
                    contentColor = scheme.onPrimaryContainer,
                    badgeColor = scheme.primary.copy(alpha = 0.16f),
                    modifier = Modifier.weight(1f),
                    onClick = { onDismiss(); onGallery() },
                )
                FeaturedAttachmentTile(
                    icon = Icons.Rounded.PhotoCamera,
                    title = stringResource(R.string.media_camera),
                    subtitle = stringResource(R.string.media_camera_subtitle),
                    containerColor = scheme.tertiaryContainer,
                    contentColor = scheme.onTertiaryContainer,
                    badgeColor = scheme.tertiary.copy(alpha = 0.16f),
                    modifier = Modifier.weight(1f),
                    onClick = { onDismiss(); onTakePhoto() },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CompactAttachmentTile(
                    icon = Icons.Rounded.Videocam,
                    label = stringResource(R.string.media_record_video),
                    containerColor = scheme.secondaryContainer,
                    contentColor = scheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                    onClick = { onDismiss(); onRecordVideo() },
                )
                CompactAttachmentTile(
                    icon = Icons.Rounded.Description,
                    label = stringResource(R.string.media_document),
                    containerColor = scheme.surfaceContainerHighest,
                    contentColor = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                    onClick = { onDismiss(); onDocument() },
                )
                CompactAttachmentTile(
                    icon = Icons.Rounded.AudioFile,
                    label = stringResource(R.string.media_audio),
                    containerColor = scheme.surfaceContainerHighest,
                    contentColor = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                    onClick = { onDismiss(); onAudio() },
                )
            }
            if (tools != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((tool, icon, label) in listOf(
                    Triple(ChatTool.Place, Icons.Rounded.Place, R.string.note_location),
                    Triple(ChatTool.Contacts, Icons.Rounded.Person, R.string.note_contact),
                    Triple(ChatTool.Poll, Icons.Rounded.Poll, R.string.note_poll),
                )) CompactAttachmentTile(icon, stringResource(label), scheme.secondaryContainer, scheme.onSecondaryContainer,
                    Modifier.weight(1f)) { onDismiss(); tools(tool) }
            }
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.55f))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.media_quality_title), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PhotoQuality.entries.forEach { option ->
                        val selected = photoQuality == option
                        FilterChip(
                            selected = selected,
                            onClick = { onPhotoQualityChange(option) },
                            label = { Text(option.label()) },
                            leadingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) }) else null,
                        )
                    }
                }
                if (photoQuality == PhotoQuality.Original) {
                    Text(stringResource(R.string.media_quality_original_hint), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExpressiveTileSurface(
    restRadius: Dp,
    containerColor: Color,
    modifier: Modifier,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val radius by animateDpAsState(
        if (pressed) WhatsYapRadius.Sheet else restRadius,
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "attach_tile_radius",
    )
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(containerColor)
            .clickable(interactionSource = interaction, indication = ripple(), role = Role.Button, onClick = onClick),
        content = content,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FeaturedAttachmentTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    containerColor: Color,
    contentColor: Color,
    badgeColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    ExpressiveTileSurface(WhatsYapRadius.XLarge, containerColor, modifier, onClick) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(WhatsYapRadius.Medium)).background(badgeColor),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = contentColor, modifier = Modifier.size(22.dp)) }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = contentColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = contentColor.copy(alpha = 0.80f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun CompactAttachmentTile(
    icon: ImageVector,
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    ExpressiveTileSurface(WhatsYapRadius.Large, containerColor, modifier, onClick) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, null, tint = contentColor, modifier = Modifier.size(24.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = contentColor, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AttachmentPreviewSheet(
    recipientTitle: String,
    accountLabel: String,
    items: List<StagedAttachment>,
    skippedCount: Int,
    quotedSender: String?,
    quotedText: String?,
    sending: Boolean,
    onRemove: (String) -> Unit,
    onEdit: (String, (StagedAttachment) -> StagedAttachment) -> Unit,
    onDismiss: () -> Unit,
    onSend: (Map<String, String>) -> Unit,
) {
    if (items.isEmpty()) return
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var selectedId by remember { mutableStateOf(items.first().id) }
    val captionStates = remember { mutableMapOf<String, TextFieldState>() }
    LaunchedEffect(items) {
        val live = items.mapTo(HashSet()) { it.id }
        captionStates.keys.retainAll(live)
    }
    val activeIndex = items.indexOfFirst { it.id == selectedId }.let { if (it >= 0) it else 0 }
    val activeItem = items[activeIndex]
    LaunchedEffect(activeItem.id) { selectedId = activeItem.id }
    var editing by remember { mutableStateOf<StagedAttachment?>(null) }
    editing?.let { item -> EditStaged(item, { editing = null }) { onEdit(item.id, it) } }

    ModalBottomSheet(
        onDismissRequest = { if (!sending) onDismiss() },
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
        sheetGesturesEnabled = !sending,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !sending),
        containerColor = LocalWaColors.current.elevatedBar,
        shape = SheetTopShape,
    ) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    recipientTitle,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (items.size > 1) {
                    Surface(color = scheme.secondaryContainer, shape = CircleShape) {
                        Text(
                            "${activeIndex + 1} / ${items.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                IconButton(onClick = onDismiss, shapes = IconButtonDefaults.shapes(), enabled = !sending) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.close))
                }
            }

            if (skippedCount > 0) {
                Surface(color = scheme.errorContainer, shape = RoundedCornerShape(WhatsYapRadius.Medium), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        pluralStringResource(R.plurals.media_skipped_count, skippedCount, skippedCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (quotedSender != null && quotedText != null) {
                Quote(quotedSender, quotedText, LocalWaColors.current, composer = true)
            }

            Surface(color = scheme.surfaceContainer, shape = RoundedCornerShape(WhatsYapRadius.XLarge), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    key(activeItem.id, activeItem.spec) { MediaPreview(activeItem.file, activeItem.spec) }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    activeItem.spec.title(context),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (activeItem.spec.kind == MediaKind.Photo) FilledTonalIconButton({ editing = activeItem }, shapes = IconButtonDefaults.shapes(), enabled = !sending) {
                    Icon(Icons.Rounded.Edit, stringResource(R.string.edit_photo))
                }
                if (activeItem.spec.kind == MediaKind.Video && activeItem.spec.seconds <= GIF_SECONDS) FilterChip(activeItem.spec.extra.gif, {
                    onEdit(activeItem.id) { it.copy(spec = it.spec.copy(extra = it.spec.extra.copy(gif = !it.spec.extra.gif))) }
                }, { Text(stringResource(R.string.note_gif)) }, enabled = !sending)
                activeItem.photoQuality?.let { quality ->
                    Surface(color = scheme.surfaceContainerHighest, shape = RoundedCornerShape(WhatsYapRadius.Small)) {
                        Text(quality.label(), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
                if (items.size > 1) {
                    IconButton(onClick = { onRemove(activeItem.id) }, shapes = IconButtonDefaults.shapes(), enabled = !sending) {
                        Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.media_remove_item), tint = scheme.error)
                    }
                }
            }

            if (activeItem.videoFallbackToDocument) {
                Surface(color = scheme.secondaryContainer, shape = RoundedCornerShape(WhatsYapRadius.Medium), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.media_video_document), style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSecondaryContainer, modifier = Modifier.padding(12.dp))
                }
            }

            if (items.size > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                        val selected = item.id == activeItem.id
                        Surface(
                            onClick = { selectedId = item.id },
                            enabled = !sending,
                            shape = RoundedCornerShape(WhatsYapRadius.Medium),
                            color = if (selected) scheme.primaryContainer else scheme.surfaceContainerHigh,
                            border = if (selected) BorderStroke(1.5.dp, scheme.primary) else null,
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(item.spec.kind.icon(), null, tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                Text("${index + 1}", style = MaterialTheme.typography.labelLarge, color = if (selected) scheme.onPrimaryContainer else scheme.onSurface)
                            }
                        }
                    }
                }
            }

            if (activeItem.spec.kind != MediaKind.Voice && activeItem.spec.kind != MediaKind.Audio) {
                key(activeItem.id) {
                    val captionState = captionStates.getOrPut(activeItem.id) { TextFieldState() }
                    OutlinedTextField(
                        state = captionState,
                        enabled = !sending,
                        inputTransformation = InputTransformation.maxLengthReject(1024),
                        label = { Text(stringResource(R.string.media_caption)) },
                        shape = RoundedCornerShape(WhatsYapRadius.Large),
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes(), enabled = !sending) { Text(stringResource(android.R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { onSend(items.associate { it.id to captionStates[it.id]?.text?.toString().orEmpty() }) },
                    enabled = !sending,
                    shapes = ButtonDefaults.shapes(RoundedCornerShape(WhatsYapRadius.Large)),
                ) {
                    if (sending) {
                        LoadingIndicator(Modifier.size(24.dp), scheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (items.size == 1) stringResource(R.string.send_as, accountLabel)
                        else pluralStringResource(R.plurals.media_send_count_as, items.size, items.size, accountLabel),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** The edited photo replaces the staged file. The original in the gallery is never touched. */
@Composable
internal fun EditStaged(item: StagedAttachment, close: () -> Unit, save: ((StagedAttachment) -> StagedAttachment) -> Unit) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val source by produceState<android.graphics.Bitmap?>(null, item.file) {
        try { value = withContext(Dispatchers.IO) { decodePhoto(item.file, PhotoQuality.Hd.maxSide) } }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    if (failed) AlertDialog(close, { TextButton(close, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.common_ok)) } }, text = { Text(stringResource(R.string.media_prepare_error)) })
    else source?.let { photo ->
        PhotoEditor(photo, square = false, close) { edited ->
            scope.launch {
                try {
                    val spec = item.file.replacePhoto(edited, item)
                    save { it.copy(spec = spec.copy(extra = it.spec.extra)) }
                    close()
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { failed = true }
            }
        }
    }
}

private suspend fun java.io.File.replacePhoto(photo: android.graphics.Bitmap, item: StagedAttachment): MediaSpec = withContext(Dispatchers.IO) {
    val next = java.io.File("$path.new")
    try {
        next.outputStream().use { check(photo.compress(android.graphics.Bitmap.CompressFormat.JPEG, (item.photoQuality ?: PhotoQuality.Hd).jpegQuality, it)) }
        check(next.renameTo(this@replacePhoto))
        item.spec.copy(size = length(), width = photo.width, height = photo.height, preview = photo.thumbnail())
    } finally { next.delete() }
}

@Composable
internal fun PhotoQuality.label() = stringResource(
    when (this) {
        PhotoQuality.Standard -> R.string.media_quality_standard
        PhotoQuality.Hd -> R.string.media_quality_hd
        PhotoQuality.Original -> R.string.media_quality_original
    },
)

private fun MediaKind.icon(): ImageVector = when (this) {
    MediaKind.Photo -> Icons.Rounded.Photo
    MediaKind.Video -> Icons.Rounded.Videocam
    MediaKind.Document -> Icons.Rounded.Description
    MediaKind.Voice -> Icons.Rounded.Mic
    MediaKind.Audio -> Icons.Rounded.AudioFile
    MediaKind.Sticker -> Icons.Rounded.EmojiEmotions
}
