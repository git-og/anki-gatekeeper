package eu.isaacdempsey.ankigatekeeper

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLConnection
import java.net.URLEncoder
import java.util.Locale

private val soundTag = Regex("""\[sound:([^\]]+)\]""", RegexOption.IGNORE_CASE)
private val videoExtensions = setOf("mp4", "mov", "avi", "mkv", "webm")
private val byteRange = Regex("""bytes=(\d*)-(\d*)""", RegexOption.IGNORE_CASE)

internal fun validName(name: String) =
    name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it.isISOControl() }

internal fun preprocessHtml(html: String, autoPlayFirst: Boolean): String {
    var autoplay = autoPlayFirst
    return soundTag.replace(html) { match ->
        val name = match.groupValues[1]
        if (!validName(name)) return@replace "[Invalid media filename]"
        val src = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        if (name.substringAfterLast('.').lowercase(Locale.ROOT) in videoExtensions) {
            """<video src="$src" controls></video>"""
        } else {
            val play = if (autoplay) " autoplay" else ""
            autoplay = false
            """<audio src="$src" controls$play></audio>"""
        }
    }
}

internal data class MediaResponse(
    val status: Int,
    val reason: String,
    val mime: String,
    val headers: Map<String, String> = emptyMap(),
    val body: InputStream? = null,
)

private fun mediaType(name: String): String = when (name.substringAfterLast('.').lowercase(Locale.ROOT)) {
    "mp3" -> "audio/mpeg"
    "mp4" -> "video/mp4"
    "webm" -> "video/webm"
    "wav" -> "audio/wav"
    "ogg", "oga", "opus" -> "audio/ogg"
    "m4a" -> "audio/mp4"
    "aac" -> "audio/aac"
    "flac" -> "audio/flac"
    "svg" -> "image/svg+xml"
    "webp" -> "image/webp"
    else -> URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"
}

// Chromium requests byte ranges for media metadata, playback and seeking.
internal fun openCardMedia(directory: File, name: String, range: String?): MediaResponse {
    val missing = MediaResponse(404, "Not Found", "text/plain")
    if (!validName(name)) return missing
    try {
        val root = directory.canonicalFile
        val file = File(root, name).canonicalFile
        if (file.parentFile != root || !file.isFile) return missing
        val length = file.length()
        val mime = mediaType(name)
        val headers = mutableMapOf("Accept-Ranges" to "bytes", "Content-Length" to length.toString())
        if (range == null) return MediaResponse(200, "OK", mime, headers, file.inputStream())
        val bounds = resolveRange(range, length)
            ?: return MediaResponse(416, "Range Not Satisfiable", mime, mapOf("Content-Range" to "bytes */$length"))
        val count = bounds.last - bounds.first + 1
        headers["Content-Length"] = count.toString()
        headers["Content-Range"] = "bytes ${bounds.first}-${bounds.last}/$length"
        val stream = file.inputStream()
        try {
            stream.channel.position(bounds.first)
            return MediaResponse(206, "Partial Content", mime, headers, LimitedStream(stream, count))
        } catch (e: IOException) {
            stream.close()
            throw e
        }
    } catch (_: IOException) {
        return missing
    } catch (_: SecurityException) {
        return missing
    }
}

private fun resolveRange(header: String, length: Long): LongRange? {
    val (first, last) = byteRange.matchEntire(header.trim())?.destructured ?: return null
    if (length == 0L) return null
    if (first.isEmpty()) {
        val count = last.toLongOrNull() ?: return null
        return if (count > 0) (length - count).coerceAtLeast(0) until length else null
    }
    val start = first.toLongOrNull() ?: return null
    val end = if (last.isEmpty()) length - 1 else last.toLongOrNull() ?: return null
    return if (start < length && end >= start) start..minOf(end, length - 1) else null
}

private class LimitedStream(stream: InputStream, private var left: Long) : FilterInputStream(stream) {
    override fun available() = minOf(left, super.available().toLong()).toInt()

    override fun read(): Int {
        if (left == 0L) return -1
        return super.read().also { if (it >= 0) left-- }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return -1
        val read = super.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (read > 0) left -= read
        return read
    }

    override fun skip(count: Long) = super.skip(minOf(count, left)).also { left -= it }
}
