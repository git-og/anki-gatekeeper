package eu.isaacdempsey.ankigatekeeper

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import com.ichi2.anki.FlashCardsContract.ReviewInfo
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class ReviewSessionTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val provider = ReviewProvider()
    private val card = CardInfo(123L, 2, "front", "back", "")
    private lateinit var vm: MainViewModel

    @Before fun setup() {
        val authority = ReviewInfo.CONTENT_URI.authority!!
        provider.attachInfo(app, ProviderInfo().apply { this.authority = authority })
        ShadowContentResolver.registerProviderInternal(authority, provider)
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.ichi2.anki" })
        shadowOf(app).grantPermissions(AnkiRepository.ANKI_PERMISSION)
        vm = MainViewModel(app, SavedStateHandle())
        showCard()
    }

    private fun showCard() {
        vm.startNewSession()
        vm.applyLock(true)
        vm.cardScreenState.value = CardScreenState.ShowingFront(card, 0)
        vm.onShowAnswer()
    }

    private fun until(done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!done() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("Review did not reach expected state: ${vm.cardScreenState.value}", done())
    }

    @Test fun eachRatingClosesOnceAfterProviderConfirms() {
        vm.setSingleCard(true)
        assertTrue(MainViewModel(app, SavedStateHandle()).singleCard.value)
        for (ease in 1..4) {
            showCard()
            vm.onAnswer(ease)
            vm.onAnswer(ease)
            until { vm.sessionEnded.value }
            assertTrue(vm.hasAnsweredCard.value)
            assertFalse(AnkiGatekeeperAccessibilityService.isLocked)
        }
        assertEquals((1..4).toList(), provider.ratings.map { it.getAsInteger(ReviewInfo.EASE) })
        assertTrue(provider.ratings.all { it.getAsLong(ReviewInfo.NOTE_ID) == 123L && it.getAsInteger(ReviewInfo.CARD_ORD) == 2 })
        assertEquals(0, provider.reviewQueries.get())
    }

    @Test fun defaultModeUnlocksAndRequestsNextCard() {
        assertFalse(vm.singleCard.value)
        provider.hasNextCard = true
        vm.onAnswer(3)
        until { vm.cardScreenState.value is CardScreenState.ShowingFront }
        val next = (vm.cardScreenState.value as CardScreenState.ShowingFront).card
        assertEquals(456L, next.noteId)
        assertEquals("[sound:clip.mp3]", next.question)
        assertEquals(1, provider.reviewQueries.get())
        assertFalse(vm.sessionEnded.value)
        assertFalse(AnkiGatekeeperAccessibilityService.isLocked)
        assertTrue(vm.hasAnsweredCard.value)
    }

    @Test fun failureKeepsTheSameCardLockedAndRetryable() {
        vm.setSingleCard(true)
        for (result in listOf(0, -1)) {
            provider.updateResult = result
            vm.onAnswer(3)
            until { (vm.cardScreenState.value as? CardScreenState.ShowingBack)?.saveFailed == true }
            assertEquals(card, (vm.cardScreenState.value as CardScreenState.ShowingBack).card)
            assertFalse(vm.sessionEnded.value)
            assertFalse(vm.hasAnsweredCard.value)
            assertTrue(AnkiGatekeeperAccessibilityService.isLocked)
        }
        provider.updateResult = 1
        vm.onAnswer(3)
        until { vm.sessionEnded.value }
        assertEquals(0, provider.reviewQueries.get())
    }

    @Test fun anOldRatingCannotCloseANewUnlock() {
        vm.setSingleCard(true)
        val pending = CountDownLatch(1)
        provider.pending = pending
        vm.onAnswer(3)
        until { provider.ratings.isNotEmpty() }
        vm.startNewSession()
        vm.fetchCard()
        pending.countDown()
        until { vm.noDueMode.value }
        assertFalse(vm.hasAnsweredCard.value)
        assertFalse(vm.sessionEnded.value)
    }

    private class ReviewProvider : ContentProvider() {
        val ratings = CopyOnWriteArrayList<ContentValues>()
        val reviewQueries = AtomicInteger()
        @Volatile var hasNextCard = false
        @Volatile var updateResult = 1
        @Volatile var pending: CountDownLatch? = null

        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            check(uri == ReviewInfo.CONTENT_URI)
            ratings.add(ContentValues(values!!))
            pending?.await(10, TimeUnit.SECONDS)
            if (updateResult < 0) throw IllegalStateException("Provider unavailable")
            return updateResult
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): MatrixCursor {
            if (uri == ReviewInfo.CONTENT_URI) {
                reviewQueries.incrementAndGet()
                return MatrixCursor(arrayOf(ReviewInfo.NOTE_ID, ReviewInfo.CARD_ORD)).apply {
                    if (hasNextCard) addRow(arrayOf(456L, 0))
                }
            }
            if (uri.path == "/notes/456/cards/0") {
                return MatrixCursor(arrayOf("question", "answer")).apply {
                    addRow(arrayOf("[sound:clip.mp3]", "back"))
                }
            }
            return MatrixCursor(arrayOf("_id"))
        }

        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    }
}
