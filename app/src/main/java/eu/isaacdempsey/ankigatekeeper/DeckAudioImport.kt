package eu.isaacdempsey.ankigatekeeper

import android.content.Context
import com.github.luben.zstd.ZstdInputStream
import com.google.protobuf.CodedInputStream
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

internal fun importedAudioFolder(context: Context) = File(context.noBackupFilesDir, "deck-audio")

private val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "opus", "ogg", "oga", "flac", "3gp")
private val numericIndex = Regex("[0-9]+")
private const val MAX_PACKAGE = 2L * 1024 * 1024 * 1024
private const val MAX_MANIFEST = 16L * 1024 * 1024
private data class Entry(val index: String, val name: String, val size: Long? = null, val sha1: ByteArray? = null)

private fun InputStream.copyBounded(out: OutputStream, limit: Long): Long {
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        val n = read(buffer)
        if (n < 0) return total
        total += n
        if (total > limit) throw IOException("The package exceeds the import limit.")
        out.write(buffer, 0, n)
    }
}

private fun modernEntries(bytes: ByteArray): List<Entry> = buildList {
    val input = CodedInputStream.newInstance(bytes)
    while (!input.isAtEnd) {
        val tag = input.readTag()
        if (tag != 10) {
            require(input.skipField(tag))
            continue
        }
        // Anki MediaEntries.entries uses the entry position as the ZIP member name.
        require(size < 100_000) { "Too many media entries." }
        val item = CodedInputStream.newInstance(input.readByteArray())
        var index = size.toString()
        var name = ""
        var length = 0L
        var hash: ByteArray? = null
        while (!item.isAtEnd) {
            when (val field = item.readTag()) {
                10 -> name = item.readStringRequireUtf8()
                16 -> length = item.readUInt32().toLong() and 0xffffffffL
                26 -> hash = item.readByteArray()
                2040 -> index = item.readUInt32().toString()
                else -> require(item.skipField(field))
            }
        }
        add(Entry(index, name, length, hash))
    }
}

private fun legacyEntries(bytes: ByteArray): List<Entry> {
    val names = JSONObject(bytes.toString(Charsets.UTF_8))
    return names.keys().asSequence().map { Entry(it, names.getString(it)) }.toList()
}

internal fun importDeckAudio(input: InputStream, cache: File, destination: File): Int {
    val work = Files.createTempDirectory(cache.toPath(), "deck-audio-").toFile()
    try {
        val archive = File(work, "deck.apkg")
        archive.outputStream().use { input.copyBounded(it, MAX_PACKAGE) }
        val staged = File(work, "audio").also { check(it.mkdir()) }
        ZipFile(archive).use { zip ->
            val manifest = zip.getEntry("media") ?: throw IOException("The package has no media index.")
            val modern = zip.getEntry("collection.anki21b") != null
            fun decoded(stream: InputStream): InputStream = if (modern) ZstdInputStream(stream) else stream
            val bytes = decoded(zip.getInputStream(manifest)).use { stream ->
                ByteArrayOutputStream().also { stream.copyBounded(it, MAX_MANIFEST) }.toByteArray()
            }
            val entries = if (modern) modernEntries(bytes) else legacyEntries(bytes)
            var remaining = MAX_PACKAGE
            for (entry in entries) {
                if (entry.name.substringAfterLast('.').lowercase() !in audioExtensions) continue
                require(validName(entry.name) && numericIndex.matches(entry.index)) { "Invalid media entry." }
                val member = zip.getEntry(entry.index) ?: throw IOException("A referenced recording is missing.")
                val file = File(staged, entry.name)
                require(file.createNewFile()) { "Duplicate audio filename." }
                val digest = MessageDigest.getInstance("SHA-1")
                val count = DigestInputStream(decoded(zip.getInputStream(member)), digest).use { audio ->
                    file.outputStream().use { out -> audio.copyBounded(out, minOf(remaining, entry.size ?: remaining)) }
                }
                if ((entry.size != null && count != entry.size) ||
                    (entry.sha1 != null && !digest.digest().contentEquals(entry.sha1))) {
                    throw IOException("A recording failed its integrity check.")
                }
                remaining -= count
            }
        }
        val clips = staged.listFiles() ?: throw IOException("Could not read the imported recordings.")
        if (clips.isEmpty()) throw IOException("No recordings found. Export the deck with media included.")
        if (!destination.isDirectory && !destination.mkdirs()) throw IOException("Could not create the audio folder.")
        for (file in clips) {
            Files.move(file.toPath(), File(destination, file.name).toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        return clips.size
    } finally {
        work.deleteRecursively()
    }
}
