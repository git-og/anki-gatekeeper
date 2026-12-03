package eu.isaacdempsey.ankigatekeeper

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ImportedAudioPlaybackTest {
    @Test fun importedClipPlaysToCompletionInCardWebView() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val context = instrumentation.targetContext
        val supplied = args.getString("deckFile")
        val archive = supplied?.let(::File) ?: File(context.cacheDir, "playback-test.apkg")
        val name = args.getString("clipName") ?: "review-test.wav"
        if (supplied == null) createTestDeck(archive)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var vm: MainViewModel
            scenario.onActivity { activity ->
                vm = ViewModelProvider(activity)[MainViewModel::class.java]
                vm.importAudio(Uri.fromFile(archive))
            }
            await { !vm.importingAudio.value }
            assertTrue(vm.importMessage.value, vm.importMessage.value?.startsWith("Imported ") == true)
            val imported = File(importedAudioFolder(context), name)
            assertTrue(imported.isFile)
            args.getString("sha256")?.let { expected ->
                val digest = MessageDigest.getInstance("SHA-256").digest(imported.readBytes())
                assertEquals(expected, digest.joinToString("") { "%02x".format(it) })
            }
            scenario.onActivity { activity ->
                activity.setContent {
                    CardWebView("[sound:$name]", "", File(context.cacheDir, "absent-media-folder").path, autoPlay = true)
                }
            }
            var last = ""
            await {
                val result = LinkedBlockingQueue<String>()
                scenario.onActivity { activity ->
                    val player = findWebView(activity.window.decorView)
                    if (player == null) result.offer("loading") else {
                        player.settings.javaScriptEnabled = true
                        player.evaluateJavascript(
                            """(function(){var a=document.querySelector('audio');return a ?
                                [a.ended,a.currentTime,a.duration,a.error && a.error.code].join('|') : 'loading';})()"""
                        ) { result.offer(it.trim('"')) }
                    }
                }
                last = result.poll(2, TimeUnit.SECONDS) ?: "pending"
                last.startsWith("true|")
            }
            val parts = last.split('|')
            assertTrue(last, parts[1].toDouble() > 0 && parts[2].toDouble() > 0)
            android.util.Log.i("GatekeeperPlaybackTest", "${vm.importMessage.value} WebView played ${parts[1]} seconds.")
        }
    }

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (index in 0 until view.childCount) {
            findWebView(view.getChildAt(index))?.let { return it }
        }
        return null
    }

    private fun await(ready: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        while (!ready()) {
            assertTrue("Timed out waiting for the import or WebView playback", System.nanoTime() < deadline)
            Thread.sleep(100)
        }
    }

    private fun createTestDeck(file: File) {
        val pcm = ByteArray(16000)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(8000); putInt(16000)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size)
        }
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("media")); it.write("""{"0":"review-test.wav"}""".toByteArray()); it.closeEntry()
            it.putNextEntry(ZipEntry("0")); it.write(header.array()); it.write(pcm); it.closeEntry()
        }
    }
}
