package eu.isaacdempsey.ankigatekeeper

import java.io.File
import java.net.URI
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardMediaTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun ankiSoundTagResolvesToExactFilenameAndBytes() {
        val name = "Lição #1 + 100% & \"olá\"?.m4a"
        val bytes = byteArrayOf(21, 42, 63)
        // The URL round trip also covers names that Windows filesystems cannot store.
        val html = preprocessHtml("[sound:$name]", false)
        val src = Regex("""src="([^"]+)"""").find(html)!!.groupValues[1]
        assertEquals("/media/$name", URI("https://appassets.androidplatform.net/media/").resolve(src).path)
        val diskName = "Lição #1 + 100% & olá.m4a"
        File(folder.root, diskName).writeBytes(bytes)
        val url = preprocessHtml("[sound:$diskName]", true).substringAfter("src=\"").substringBefore('"')
        val media = openCardMedia(folder.root, URI(url).path, null)
        assertEquals(200, media.status)
        assertEquals("audio/mp4", media.mime)
        assertArrayEquals(bytes, media.body!!.use { it.readBytes() })
    }

    @Test fun autoplayOnlyAppliesToFirstAudioOnAnswer() {
        val card = "[sound:movie.mp4][sound:um.mp3][sound:dois.ogg]"
        assertFalse(preprocessHtml(card, false).contains("autoplay"))
        val html = preprocessHtml(card, true)
        assertTrue(html.contains("""<video src="movie.mp4" controls>"""))
        assertTrue(html.contains("""<audio src="um.mp3" controls autoplay>"""))
        assertTrue(html.contains("""<audio src="dois.ogg" controls>"""))
    }

    @Test fun chromiumGetsTheRequestedBytesAndLengths() {
        File(folder.root, "clip.mp3").writeText("0123456789")
        for ((request, expected) in mapOf("bytes=0-" to "0123456789", "bytes=3-5" to "345",
            "bytes=8-99" to "89", "bytes=-4" to "6789")) {
            val result = openCardMedia(folder.root, "clip.mp3", request)
            assertEquals(206, result.status)
            assertEquals("audio/mpeg", result.mime)
            assertEquals("bytes", result.headers["Accept-Ranges"])
            assertEquals(expected.length.toString(), result.headers["Content-Length"])
            assertEquals(expected, result.body!!.bufferedReader().use { it.readText() })
            val first = expected.first().digitToInt()
            val last = expected.last().digitToInt()
            assertEquals("bytes $first-$last/10", result.headers["Content-Range"])
        }
    }

    @Test fun rejectsMissingFilesEscapesAndInvalidRanges() {
        val root = folder.newFolder("media")
        folder.newFile("outside.mp3")
        for (name in listOf("missing.mp3", "../outside.mp3", "..\\outside.mp3", "/outside.mp3", "..")) {
            assertEquals(404, openCardMedia(root, name, null).status)
        }
        File(root, "a.wav").writeText("sample")
        for (range in listOf("bytes=8-", "bytes=-0", "bytes=4-2", "bytes=1-2,4-5")) {
            val result = openCardMedia(root, "a.wav", range)
            assertEquals(416, result.status)
            assertEquals("bytes */6", result.headers["Content-Range"])
        }
    }
}
