package eu.isaacdempsey.ankigatekeeper

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import java.io.IOException
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {

    // Persisted through process death via SavedStateHandle
    val hasAnsweredCard = mutableStateOf(savedStateHandle.get<Boolean>(KEY_HAS_ANSWERED) ?: false)
    val noDueMode      = mutableStateOf(savedStateHandle.get<Boolean>(KEY_NO_DUE_MODE)   ?: false)
    val showSettings   = mutableStateOf(savedStateHandle.get<Boolean>(KEY_SHOW_SETTINGS)  ?: false)

    // Transient state is restored from preferences or fetched again.
    val deckSelected     = mutableStateOf(hasDeckSelection())
    val cardScreenState  = mutableStateOf<CardScreenState>(CardScreenState.Loading)
    val deckPickerState  = mutableStateOf<DeckPickerState>(DeckPickerState.Loading)

    val singleCard = mutableStateOf(prefs().getBoolean("single_card", false))
    val mediaFolder = mutableStateOf(prefs().getString("media_folder", null) ?: defaultMediaFolder.path)
    val sessionEnded = mutableStateOf(savedStateHandle.get<Boolean>("ended") ?: false)

    fun setSingleCard(enabled: Boolean) {
        singleCard.value = enabled
        prefs().edit().putBoolean("single_card", enabled).apply()
    }

    fun setMediaFolder(path: String) {
        mediaFolder.value = path
        prefs().edit().putString("media_folder", path).apply()
    }

    val importingAudio = mutableStateOf(false)
    val importMessage = mutableStateOf<String?>(null)

    fun importAudio(uri: Uri) {
        if (importingAudio.value) return
        importingAudio.value = true
        importMessage.value = "Importing recordings…"
        viewModelScope.launch {
            try {
                val count = withContext(Dispatchers.IO) {
                    val app = getApplication<Application>()
                    val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Could not open the package.")
                    input.use { importDeckAudio(it, app.cacheDir, importedAudioFolder(app)) }
                }
                importMessage.value = "Imported $count recordings."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                importMessage.value = "Could not import deck audio. ${e.localizedMessage ?: "Choose an Anki .apkg with media included."}"
            } finally {
                importingAudio.value = false
            }
        }
    }

    private var answerJob: Job? = null
    private var decksJob: Job? = null
    private var fetchJob: Job? = null

    fun loadDecks() {
        decksJob?.cancel()
        deckPickerState.value = DeckPickerState.Loading
        decksJob = viewModelScope.launch(Dispatchers.IO) {
            val decks = AnkiRepository.fetchDecks(getApplication())
            withContext(Dispatchers.Main) {
                deckPickerState.value = DeckPickerState.Ready(decks)
            }
        }
    }

    fun fetchCard() {
        fetchJob?.cancel()
        cardScreenState.value = CardScreenState.Loading
        val pendingAnswer = answerJob
        fetchJob = viewModelScope.launch(Dispatchers.IO) {
            pendingAnswer?.join()
            val result = AnkiRepository.fetchDueCard(getApplication(), getSavedDeckId())
            withContext(Dispatchers.Main) {
                cardScreenState.value = when (result) {
                    is CardFetchResult.NoDue -> {
                        applyLock(false)
                        setNoDueMode(true)
                        loadDecks()
                        CardScreenState.Loading
                    }
                    is CardFetchResult.Error        -> { applyLock(false); CardScreenState.Error }
                    is CardFetchResult.NotInstalled -> { applyLock(false); CardScreenState.AnkiNotInstalled }
                    is CardFetchResult.PermissionDenied -> { applyLock(false); CardScreenState.PermissionDenied }
                    is CardFetchResult.Success -> {
                        if (!hasAnsweredCard.value) applyLock(true)
                        CardScreenState.ShowingFront(result.card, SystemClock.elapsedRealtime())
                    }
                }
            }
        }
    }

    fun onShowAnswer() {
        val s = cardScreenState.value
        if (s is CardScreenState.ShowingFront) {
            cardScreenState.value = CardScreenState.ShowingBack(s.card, s.startTime)
        }
    }

    fun onAnswer(ease: Int) {
        val s = cardScreenState.value
        if (s !is CardScreenState.ShowingBack || ease !in 1..4) return
        val elapsed = SystemClock.elapsedRealtime() - s.startTime
        cardScreenState.value = CardScreenState.Submitting
        answerJob = viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                AnkiRepository.submitAnswer(getApplication(), s.card.noteId, s.card.cardOrd, ease, elapsed)
            }
            // An unlock may have started a fresh session while AnkiDroid was writing.
            if (cardScreenState.value != CardScreenState.Submitting) return@launch
            if (!saved) {
                cardScreenState.value = s.copy(saveFailed = true)
                return@launch
            }
            setHasAnsweredCard(true)
            if (singleCard.value) {
                endSession()
            } else {
                applyLock(false)
                fetchCard()
            }
        }
    }

    fun endSession() {
        applyLock(false)
        sessionEnded.value = true
        savedStateHandle["ended"] = true
    }

    fun startNewSession() {
        fetchJob?.cancel()
        sessionEnded.value = false
        savedStateHandle["ended"] = false
        setHasAnsweredCard(false)
        setNoDueMode(false)
        setShowSettings(false)
        cardScreenState.value = CardScreenState.Loading
    }

    fun onDeckSelected(deckId: Long) {
        saveDeckSelection(deckId)
        deckSelected.value = true
        setShowSettings(false)
        setNoDueMode(false)
        cardScreenState.value = CardScreenState.Loading
        fetchCard()
    }

    fun openSettings() {
        if (cardScreenState.value == CardScreenState.Submitting) return
        setShowSettings(true)
        cardScreenState.value = CardScreenState.Loading
        loadDecks()
    }

    fun closeSettings() {
        setShowSettings(false)
        if (cardScreenState.value is CardScreenState.Loading) fetchCard()
    }

    fun applyLock(locked: Boolean) {
        AnkiGatekeeperAccessibilityService.isLocked = locked
    }

    fun isMidSession(): Boolean =
        deckSelected.value && !noDueMode.value && !showSettings.value && !hasAnsweredCard.value

    fun onAnkiPermissionGranted() {
        if (!deckSelected.value || showSettings.value) loadDecks() else fetchCard()
    }

    fun onAnkiPermissionDenied() {
        applyLock(false)
        if (!deckSelected.value || showSettings.value) setAnkiPermissionNeeded()
        else cardScreenState.value = CardScreenState.PermissionDenied
    }

    fun setAnkiPermissionNeeded() {
        deckPickerState.value = DeckPickerState.PermissionNeeded
    }

    private fun setHasAnsweredCard(value: Boolean) {
        hasAnsweredCard.value = value
        savedStateHandle[KEY_HAS_ANSWERED] = value
    }

    private fun setNoDueMode(value: Boolean) {
        noDueMode.value = value
        savedStateHandle[KEY_NO_DUE_MODE] = value
    }

    private fun setShowSettings(value: Boolean) {
        showSettings.value = value
        savedStateHandle[KEY_SHOW_SETTINGS] = value
    }

    // Matches Activity.getPreferences(MODE_PRIVATE) which uses the simple class name as file name
    private fun prefs() = getApplication<Application>()
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasDeckSelection(): Boolean = prefs().contains("deck_id")

    private fun getSavedDeckId(): Long = prefs().getLong("deck_id", 0L)

    private fun saveDeckSelection(deckId: Long) {
        prefs().edit().putLong("deck_id", deckId).apply()
    }

    companion object {
        private const val KEY_HAS_ANSWERED  = "has_answered"
        private const val KEY_NO_DUE_MODE   = "no_due_mode"
        private const val KEY_SHOW_SETTINGS = "show_settings"
        private const val PREFS_NAME        = "MainActivity"
    }
}
