package com.ankit.whatsyap

import org.json.JSONObject
import java.io.File
import java.util.UUID

/** What a file is part of or carries, beyond the file itself. Kept in the row's media JSON. */
data class MediaExtra(
    /** The message id that holds the album together. */
    val album: String = "",
    /** Only on what we send: this file's place, then how many photos and videos there are. */
    val place: List<Int> = emptyList(),
    val gif: Boolean = false,
    val animated: Boolean = false,
    /** A sticker's sound: "seconds,ticket" when received, "seconds" for our own file. */
    val sound: String = "",
    /** A voice note as text, made on this phone. */
    val transcript: String = "",
) {
    internal fun write(out: JSONObject) {
        if (album.isNotEmpty()) out.put("a", album)
        if (place.isNotEmpty()) out.put("ap", place.joinToString(","))
        if (gif) out.put("g", true)
        if (animated) out.put("i", true)
        if (sound.isNotEmpty()) out.put("o", sound)
        if (transcript.isNotEmpty()) out.put("x", transcript)
    }

    /** What the engine needs to know when sending. Empty for an ordinary file. */
    internal fun options(file: File): String {
        val out = JSONObject()
        if (gif) out.put("gif", true)
        if (animated) out.put("animated", true)
        if (album.isNotEmpty() && place.size == 3) out.put("album", JSONObject().put("id", album)
            .put("index", place[0]).put("photos", place[1]).put("videos", place[2]))
        val recorded = soundFile(file)
        if (sound.isNotEmpty() && recorded.isFile) out.put("sound", JSONObject().put("path", recorded.path)
            .put("mime", "audio/mp4").put("seconds", sound.toIntOrNull() ?: 0))
        return if (out.length() == 0) "" else out.toString()
    }

    internal companion object {
        fun read(from: JSONObject) = MediaExtra(from.optString("a"),
            from.optString("ap").split(',').mapNotNull(String::toIntOrNull),
            from.optBoolean("g"), from.optBoolean("i"), from.optString("o"), from.optString("x"))

        fun soundFile(sticker: File) = File(sticker.path + ".sound")
    }
}

/** The engine's "key=value" lines. A key this version doesn't know is skipped. */
internal fun MediaSpec.withTraits(lines: String): MediaSpec {
    if (lines.isEmpty()) return this
    val traits = lines.split('\n').associate { it.substringBefore('=') to it.substringAfter('=', "") }
    return copy(extra = MediaExtra(album = traits["album"].orEmpty(), gif = traits["gif"] == "1",
        sound = traits["sound"].orEmpty()))
}

/** A set of photos and videos that travels as one album. One file stays an ordinary message. */
internal fun List<StagedAttachment>.asAlbum(): List<StagedAttachment> {
    val shown = filter { it.spec.kind.visual && !it.spec.extra.gif }
    if (shown.size < 2) return this
    val id = UUID.randomUUID().toString()
    val photos = shown.count { it.spec.kind == MediaKind.Photo }
    return map { item ->
        val index = shown.indexOf(item)
        if (index < 0) item else item.copy(spec = item.spec.copy(
            extra = item.spec.extra.copy(album = id, place = listOf(index, photos, shown.size - photos))))
    }
}
