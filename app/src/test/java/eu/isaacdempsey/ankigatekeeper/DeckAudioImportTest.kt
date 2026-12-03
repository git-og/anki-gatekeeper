package eu.isaacdempsey.ankigatekeeper

import com.github.luben.zstd.Zstd
import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class DeckAudioImportTest {
    @get:Rule val temp = TemporaryFolder()

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArrayInputStream {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray().inputStream()
    }

    private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        CodedOutputStream.newInstance(bytes).apply { write(); flush() }
        return bytes.toByteArray()
    }

    @Test fun modernAudioIsDecompressedAndCheckedBeforeReplacement() {
        val destination = temp.newFolder()
        val name = "lição #1.mp3"
        val content = "new recording".toByteArray()
        val entry = message {
            writeString(1, name)
            writeUInt32(2, content.size)
            writeByteArray(3, MessageDigest.getInstance("SHA-1").digest(content))
        }
        val manifest = Zstd.compress(message { writeByteArray(1, entry) })
        fun deck(audio: ByteArray) = archive("collection.anki21b" to byteArrayOf(),
            "media" to manifest, "0" to Zstd.compress(audio))
        assertEquals(1, importDeckAudio(deck(content), temp.root, destination))
        val wrong = content.copyOf().apply { this[0] = 0 }
        assertThrows(java.io.IOException::class.java) { importDeckAudio(deck(wrong), temp.root, destination) }
        assertArrayEquals(content, File(destination, name).readBytes())
    }

    @Test fun sparseLegacyIndexKeepsOtherDecksAndSkipsImages() {
        val destination = temp.newFolder()
        File(destination, "previous.mp3").writeText("previous")
        val deck = archive("media" to """{"7":"lesson.mp3","3":"photo.jpg"}""".toByteArray(),
            "7" to byteArrayOf(99), "3" to byteArrayOf(42))
        assertEquals(1, importDeckAudio(deck, temp.root, destination))
        assertEquals(setOf("previous.mp3", "lesson.mp3"), destination.list()!!.toSet())
    }

    @Test fun unsafeOrIncompleteArchivesNeverPublishPartialRecordings() {
        val destination = temp.newFolder()
        for (second in listOf("../escape.mp3", "missing.mp3")) {
            val deck = archive("media" to """{"0":"ok.mp3","1":"$second"}""".toByteArray(), "0" to byteArrayOf(1))
            assertThrows(Exception::class.java) { importDeckAudio(deck, temp.root, destination) }
            assertTrue(destination.list()!!.isEmpty())
            assertFalse(File(temp.root, "escape.mp3").exists())
        }
    }
}
