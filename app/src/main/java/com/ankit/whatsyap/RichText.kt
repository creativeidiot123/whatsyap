package com.ankit.whatsyap

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

internal val EVERYONE = Regex("""(?<![\w@])@all(?!\w)""", RegexOption.IGNORE_CASE)
internal val MENTION = Regex("""(?<![\w@])@([0-9]{5,20})(?![0-9])""")

// Bounded on purpose. A stranger chooses this text, so no pattern may backtrack across all of it.
private val WEB_LINK = Regex("""(?i)(?<![\w@./-])(?:https?://|www\.)[^\s<>"“”]{2,2000}""")
private val BARE_LINK = Regex("""(?i)(?<![\w@./-])(?:[a-z0-9][a-z0-9-]{0,62}\.){1,5}""" +
    """(?:com|org|net|io|app|dev|co|me|info|edu|gov|de|es|fr|it|tr|in|uk|eu)(?![\w@.-]*[\w@])(?:/[^\s<>"“”]{0,2000})?""")
private val EMAIL = Regex("""(?i)(?<![\w.+-])[a-z0-9._%+-]{1,64}@(?:[a-z0-9-]{1,63}\.){1,5}[a-z]{2,24}(?![\w@])""")

internal data class TextLink(val start: Int, val end: Int, val url: String)

/** Links in [text], in order. The address is always the text itself, so nothing can hide behind a label. */
internal fun findLinks(text: String): List<TextLink> {
    if ('.' !in text && "://" !in text) return emptyList()
    val found = ArrayList<TextLink>()
    fun add(match: MatchResult, prefix: String) {
        val value = match.value.trimLink()
        val end = match.range.first + value.length
        if (value.length > 3 && found.none { match.range.first < it.end && it.start < end })
            found.add(TextLink(match.range.first, end, prefix + value))
    }
    WEB_LINK.findAll(text).forEach { add(it, if (it.value.startsWith("www.", true)) "https://" else "") }
    EMAIL.findAll(text).forEach { add(it, "mailto:") }
    BARE_LINK.findAll(text).forEach { add(it, "https://") }
    return found.sortedBy { it.start }
}

// The full stop after a link ends the sentence. A bracket belongs to it only when it was opened inside.
private fun String.trimLink(): String {
    var end = length
    while (end > 0) {
        val last = this[end - 1]
        val open = when (last) { ')' -> '('; ']' -> '['; '}' -> '{'; else -> null }
        val extra = open != null && substring(0, end).let { part -> part.count { it == last } > part.count { it == open } }
        if (last in ".,!?;:'’*_~`" || extra) end-- else break
    }
    return substring(0, end)
}

/** [mention] is the ink on the chip that [mentionChips] draws. [everyone] also marks "@all". */
internal class RichColors(val link: Color, val quote: Color, val code: Color, val mention: Color = link, val everyone: Boolean = false)

/** WhatsApp's own markup: *bold*, _italic_, ~strike~, `code`, ```block```, "> quote" and "- item". */
internal fun richText(
    text: String, contacts: ContactBook, colors: RichColors, open: ((String) -> Unit)? = null,
): AnnotatedString = RichTextBuilder(text, contacts, colors, open).build()

private class RichTextBuilder(
    private val text: String, private val contacts: ContactBook, private val colors: RichColors,
    private val open: ((String) -> Unit)?,
) {
    private val links = findLinks(text).associateBy { it.start }
    private val mentions = if ('@' !in text) emptyMap() else
        (MENTION.findAll(text) + if (colors.everyone) EVERYONE.findAll(text) else emptySequence()).associateBy { it.range.first }
    private val out = AnnotatedString.Builder()
    // Once no closing marker exists up to a point, no later opener before it needs to look again.
    private val exhausted = HashMap<Char, Int>()

    fun build(): AnnotatedString {
        var at = 0
        while (at < text.length) {
            if (text.startsWith("```", at)) {
                val close = text.indexOf("```", at + 3)
                if (close > at + 3) {
                    out.withStyle(code()) { append(text.substring(at + 3, close).trim('\n')) }
                    at = close + 3
                    continue
                }
            }
            val lineEnd = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            // A block can open in the middle of a line, so stop the line there.
            val block = text.indexOf("```", at + 1).takeIf { it in (at + 1) until lineEnd && text.indexOf("```", it + 3) > it + 3 }
            val end = block ?: lineEnd
            line(at, end, lineStart = at == 0 || text[at - 1] == '\n')
            at = end
            if (at == lineEnd && at < text.length) { out.append('\n'); at++ }
        }
        return out.toAnnotatedString()
    }

    private fun code() = SpanStyle(fontFamily = FontFamily.Monospace, background = colors.code)

    private fun line(from: Int, end: Int, lineStart: Boolean) {
        if (lineStart && text.startsWith("> ", from) && end > from + 2) {
            out.withStyle(SpanStyle(color = colors.quote, fontStyle = FontStyle.Italic)) {
                append("▏ ")
                inline(from + 2, end, "")
            }
        } else if (lineStart && (text.startsWith("- ", from) || text.startsWith("* ", from)) && end > from + 2) {
            out.append("•  ")
            inline(from + 2, end, "")
        } else inline(from, end, "")
    }

    private fun inline(from: Int, end: Int, active: String) {
        var at = from
        while (at < end) {
            val link = links[at]
            val mention = mentions[at]
            val char = text[at]
            if (link != null && link.end <= end) {
                link(link)
                at = link.end
            } else if (mention != null && mention.range.last < end) {
                val number = mention.groupValues.getOrNull(1)
                out.pushStringAnnotation(MENTION_CHIP, "")
                out.withStyle(SpanStyle(color = colors.mention, fontWeight = FontWeight.Medium)) {
                    append(if (number == null) mention.value else "@" + name(number))
                }
                out.pop()
                at = mention.range.last + 1
            } else if (char in MARKERS && char !in active) {
                val close = closing(at, end)
                if (close < 0) { out.append(char); at++; continue }
                if (char == '`') out.withStyle(code()) { append(text, at + 1, close) }
                else out.withStyle(style(char)) { inline(at + 1, close, active + char) }
                at = close + 1
            } else { out.append(char); at++ }
        }
    }

    private fun link(link: TextLink) {
        val shown = text.substring(link.start, link.end)
        val style = SpanStyle(color = colors.link, textDecoration = TextDecoration.Underline)
        val action = open
        if (action == null) out.withStyle(style) { append(shown) }
        else out.withLink(LinkAnnotation.Url(link.url, TextLinkStyles(style)) { action(link.url) }) { append(shown) }
    }

    // Text naming someone unknown keeps the number, so it never points at the wrong person.
    private fun name(number: String): String {
        val jid = listOf("$number@lid", "$number@s.whatsapp.net").firstOrNull { contacts.find(it) != null } ?: return number
        return contacts.displaySender(jid).removePrefix("~")
    }

    private fun style(marker: Char) = when (marker) {
        '*' -> SpanStyle(fontWeight = FontWeight.Bold)
        '_' -> SpanStyle(fontStyle = FontStyle.Italic)
        else -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    }

    // Markers only count at the edge of a word, so snake_case and 2*3*4 stay as typed.
    private fun closing(at: Int, end: Int): Int {
        val marker = text[at]
        if (at > 0 && text[at - 1].isLetterOrDigit()) return -1
        if (at + 1 >= end || text[at + 1].isWhitespace() || text[at + 1] == marker) return -1
        if ((exhausted[marker] ?: 0) > at) return -1
        var i = at + 2
        while (i < end) {
            if (text[i] == marker && !text[i - 1].isWhitespace() && (i + 1 == text.length || !text[i + 1].isLetterOrDigit()))
                return i
            i = links[i]?.end?.takeIf { it <= end && marker != '`' } ?: (i + 1)
        }
        exhausted[marker] = end
        return -1
    }

    private companion object { const val MARKERS = "*_~`" }
}

private const val MENTION_CHIP = "mention"

/** A rounded chip behind every tagged name. A name that wraps gets one on each line. */
internal fun Modifier.mentionChips(text: AnnotatedString, color: Color, layout: () -> TextLayoutResult?): Modifier {
    val names = text.getStringAnnotations(MENTION_CHIP, 0, text.length)
    if (names.isEmpty()) return this
    return drawBehind {
        val lines = layout()?.takeIf { it.layoutInput.text == text } ?: return@drawBehind
        for (name in names) for (line in lines.getLineForOffset(name.start)..lines.getLineForOffset(name.end - 1)) {
            val from = maxOf(name.start, lines.getLineStart(line))
            val to = minOf(name.end, lines.getLineEnd(line, visibleEnd = true))
            if (from >= to) continue
            val box = lines.getPathForRange(from, to).getBounds()
            val side = 3.dp.toPx()
            drawRoundRect(color, Offset(box.left - side, box.top + 1.dp.toPx()),
                Size(box.width + side * 2, box.height - 2.dp.toPx()), CornerRadius(8.dp.toPx()))
        }
    }
}

private val PLAIN = RichColors(Color.Unspecified, Color.Unspecified, Color.Unspecified)

/** The same words without markup, for places that can't style text. */
internal fun String.plainStyle(contacts: ContactBook): String = richText(this, contacts, PLAIN).text

/** One to three emoji and nothing else are drawn large. */
internal fun isEmojiOnly(text: String): Boolean {
    if (text.isEmpty() || text.length > 40 || text.any { it.isLetterOrDigit() || it.isWhitespace() }) return false
    val points = text.codePoints().toArray()
    if (points.none { it > 0x2190 && Character.getType(it) == Character.OTHER_SYMBOL.toInt() }) return false
    if (points.any { Character.getType(it).let { type -> type != Character.OTHER_SYMBOL.toInt() &&
            type != Character.MODIFIER_SYMBOL.toInt() && type != Character.FORMAT.toInt() &&
            type != Character.NON_SPACING_MARK.toInt() } }) return false
    val clusters = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(text) }
    var count = 0
    while (clusters.next() != android.icu.text.BreakIterator.DONE) count++
    return count in 1..3
}

internal fun openLink(context: Context, url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme?.lowercase() !in listOf("http", "https", "mailto", "geo")) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: android.content.ActivityNotFoundException) {
        Toast.makeText(context, R.string.error_open_link, Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.error_open_link, Toast.LENGTH_SHORT).show()
    }
}
