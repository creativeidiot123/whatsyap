package com.ankit.whatsyap

import android.graphics.BitmapFactory
import android.text.Html
import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URL
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val PAGE_LIMIT = 512 * 1024
private const val PICTURE_LIMIT = 3 * 1024 * 1024
private val TYPED_LINK = Regex("""https://[^\s<>"]+""", RegexOption.IGNORE_CASE)

/** The first secure link in a message, without the punctuation that ends a sentence. */
internal fun typedLink(text: String): String? = TYPED_LINK.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '\'', '…')
    ?.takeIf { it.length in 12..2048 }

/** Reads what a page says about itself. Only for a link the user typed, never for a received one. */
internal object LinkFetcher {
    suspend fun fetch(url: String): LinkCard? = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(12_000) {
                val (page, address) = runInterruptible { read(URL(url), PAGE_LIMIT, "text/html", cut = true) } ?: return@withTimeoutOrNull null
                val card = parsePage(url, page.decodeToString()) ?: return@withTimeoutOrNull null
                val picture = card.picture.takeIf { it.isNotEmpty() }?.let { source ->
                    runInterruptible { runCatching { read(URL(address, source), PICTURE_LIMIT, "image/", cut = false)?.first }.getOrNull() }
                }
                LinkCard(url, card.title, card.description, picture?.let(::shrink).orEmpty())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }

    // Redirects are followed by hand, so every step is checked and none can leave https.
    private fun read(start: URL, limit: Int, type: String, cut: Boolean): Pair<ByteArray, URL>? {
        var url = start
        repeat(4) {
            if (url.protocol != "https" || InetAddress.getAllByName(url.host).any { !isPublic(it) }) return null
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                // Many sites only describe themselves to clients that look like a preview reader.
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; LinkPreview)")
                connection.setRequestProperty("Accept", if (cut) "text/html" else "image/*")
                when (connection.responseCode) {
                    200 -> return if (connection.contentType.orEmpty().startsWith(type, true))
                        connection.inputStream.use { readUpTo(it, limit, cut) }?.let { it to url } else null
                    301, 302, 303, 307, 308 -> url = URL(url, connection.getHeaderField("Location") ?: return null)
                    else -> return null
                }
            } finally { connection.disconnect() }
        }
        return null
    }

    private fun readUpTo(input: InputStream, limit: Int, cut: Boolean): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            if (Thread.interrupted()) return null // A page that drips forever ends with the time limit.
            val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) return out.toByteArray()
            out.write(buffer, 0, count)
            if (out.size() >= limit) return if (cut) out.toByteArray() else null
        }
    }

    private fun shrink(data: ByteArray): String {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return ""
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / (sample * 2) >= 288) sample *= 2
        val picture = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return ""
        return try { picture.thumbnail() } finally { picture.recycle() }
    }
}

/** False for this phone, the home network and other addresses that no public page has. */
internal fun isPublic(address: InetAddress): Boolean {
    if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address.map { it.toInt() and 0xff }
    if (address is Inet6Address) return bytes[0] and 0xfe != 0xfc
    return !(bytes[0] == 100 && bytes[1] in 64..127) && bytes[0] != 0 && bytes[0] < 240
}

// Every length has a limit, or a page made of open brackets would keep the search busy for minutes.
private val META = Regex("""<meta\s[^>]{0,3000}>""", RegexOption.IGNORE_CASE)
private val ATTRIBUTE = Regex("""([a-zA-Z:-]{1,40})\s{0,9}=\s*(?:"([^"]*)"|'([^']*)')""")
private val TITLE = Regex("""<title[^>]{0,300}>([^<]{0,2000})</title>""", RegexOption.IGNORE_CASE)

/** The picture is still an address here. */
internal fun parsePage(url: String, html: String): LinkCard? {
    val about = HashMap<String, String>()
    for (tag in META.findAll(html)) {
        val values = ATTRIBUTE.findAll(tag.value).associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }
        val name = (values["property"] ?: values["name"] ?: continue).lowercase()
        values["content"]?.takeIf { it.isNotBlank() }?.let { about.putIfAbsent(name, it) }
    }
    fun clean(text: String?, limit: Int) = text?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString() }
        .orEmpty().replace(Regex("\\s+"), " ").trim().take(limit)
    val title = clean(about["og:title"] ?: about["twitter:title"] ?: TITLE.find(html)?.groupValues?.get(1), 200)
    if (title.isEmpty()) return null
    return LinkCard(url, title, clean(about["og:description"] ?: about["description"], 300),
        about["og:image"].orEmpty().replace("&amp;", "&"))
}

/** The preview that goes with the message being written. */
@Stable
internal class LinkDraft {
    var card by mutableStateOf<LinkCard?>(null)
    var loading by mutableStateOf(false)
    var url by mutableStateOf<String?>(null)
    private var refused: String? = null
    val shown get() = loading || card != null
    fun remove() { refused = url; card = null; loading = false }

    /** Only if the finished text still has the link it describes. */
    fun encoded(text: String) = card?.takeIf { it.url in text }?.encode().orEmpty()

    suspend fun follow(text: TextFieldState) = snapshotFlow { text.text }.map { typedLink(it.toString()) }
        .distinctUntilChanged().collectLatest { found ->
            url = found
            card = null
            loading = false
            if (found == null || found == refused) return@collectLatest
            delay(700)
            loading = true
            try { card = LinkFetcher.fetch(found) } finally { loading = false }
        }
}

@Composable
internal fun LinkDraftRow(draft: LinkDraft) {
    AnimatedVisibility(draft.shown, enter = unfold(), exit = ExitTransition.None) { LinkDraftCard(draft) }
}

@Composable
private fun LinkDraftCard(draft: LinkDraft) {
    val colors = MaterialTheme.colorScheme
    val card = draft.card
    Row(Modifier.fillMaxWidth().padding(6.dp).clip(RoundedCornerShape(18.dp)).background(colors.surfaceContainerHighest)
        .padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Here from the start, so the words stay put when the page answers.
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceContainerLow), Alignment.Center) {
            Icon(Icons.Rounded.Link, null, tint = colors.onSurfaceVariant)
            if (card != null) LinkPicture(card.picture, Modifier.matchParentSize())
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(card?.title ?: stringResource(R.string.link_preview_loading), style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(hostOf(draft.url.orEmpty()), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(draft::remove, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Rounded.Close, stringResource(R.string.link_preview_remove)) }
    }
}

internal fun hostOf(url: String) = runCatching { URL(url).host.removePrefix("www.") }.getOrDefault("")

@Composable
private fun LinkPicture(picture: String, modifier: Modifier) {
    if (picture.isEmpty()) return
    var unreadable by remember(picture) { mutableStateOf(false) }
    val bitmap by produceState<android.graphics.Bitmap?>(null, picture) {
        value = withContext(Dispatchers.IO) { smallPicture(picture) }
        unreadable = value == null
    }
    // Keeps its place while it decodes, or the bubble would grow under the reader.
    if (!unreadable) Box(modifier) { bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
}

/** A picture someone else chose, so its real size is checked before it is decoded. */
internal fun smallPicture(base64: String): android.graphics.Bitmap? = runCatching {
    val data = android.util.Base64.decode(base64, android.util.Base64.NO_WRAP)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    if (bounds.outWidth in 1..1280 && bounds.outHeight in 1..1280) BitmapFactory.decodeByteArray(data, 0, data.size) else null
}.getOrNull()

/** The preview inside a bubble. It shows only what came with the message and opens nothing by itself. */
@Composable
internal fun LinkCardView(card: LinkCard, colors: WaColors, enabled: Boolean) {
    val context = LocalContext.current
    Row(Modifier.padding(bottom = 4.dp).widthIn(min = 220.dp).clip(RoundedCornerShape(WhatsYapRadius.Medium)).background(colors.quotedBg)
        .then(if (enabled) Modifier.clickable { openLink(context, card.url) } else Modifier).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        LinkPicture(card.picture, Modifier.size(56.dp).clip(RoundedCornerShape(WhatsYapRadius.Small)).background(Color.Transparent))
        Column(Modifier.weight(1f, fill = false)) {
            Text(card.title, color = colors.textPrimary, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (card.description.isNotBlank()) Text(card.description, color = colors.textSecondary,
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Always the real address, so a made-up title can't hide where a tap leads.
            Text(hostOf(card.url), color = colors.brightGreen, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
