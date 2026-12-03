<img width="150" alt="AnkiGatekeeper icon" src="https://github.com/user-attachments/assets/fe424732-5508-44e8-9535-ae4c68899d65"/>

# AnkiGatekeeper

An Android app that displays an undismissable Anki flashcard on phone unlock.

## Requirements

- Android 8.0+ (API 26)
- [AnkiDroid](https://f-droid.org/en/packages/com.ichi2.anki/) with the AnkiDroid API enabled

## Installation

1. Download the latest `anki-gatekeeper-*.apk` from [Releases](../../releases) on your Android.
2. Open the downloaded file and click install.
   - If prompted, allow your browser or file manager to install unknown apps — this is a one-time permission for sideloaded APKs.
5. Launch AnkiGatekeeper and follow the on-screen prompts:
   - **Display over other apps** — required to launch over the lock screen
   - **Notifications** — required to keep the background service running
   - **All files access** — required to load card images and audio
   - **Accessibility service** — required to keep the card screen in the foreground; find AnkiGatekeeper in Settings → Accessibility and enable it
   - **Deck selection** — pick which AnkiDroid deck to draw cards from (can be changed later via the gear icon)
6. Done. Lock the screen and unlock to see your first card.

Open the gear icon and enable **Close after one card** to return to your previous app immediately after rating a card. The setting is off by default. For audio and images, see [Media / Images](#media--images).

### LeechBlock integration

AnkiGatekeeper also runs a minimal HTTP server on `127.0.0.1:8765`. This can be used by Firefox's [LeechBlock](https://www.proginosko.com/leechblock/) extension to trigger a card review whenever the user attempts to access a distracting website. To set it up, open LeechBlock's options for a block set and enter `http://127.0.0.1:8765` as the redirect URL.

## Building from source

1. Open the project in Android Studio and sync Gradle.
2. Build and install on your device (`Run` or `adb install`).
3. Launch the app and follow the on-screen setup prompts.

## How it works

1. A foreground service (`ScreenUnlockService`) listens for `ACTION_USER_PRESENT` (keyguard dismissed).
2. When the screen unlocks, the service launches `MainActivity`, which fetches the next due card from AnkiDroid via ContentProvider.
3. The accessibility service (`AnkiGatekeeperAccessibilityService`) monitors window changes and brings the app back to the foreground if the user tries to navigate away.
4. Tap Again, Hard, Good, or Easy. When AnkiDroid accepts the rating, Gatekeeper releases the lock. A failed submission leaves the answer on screen for another attempt.
5. With **Close after one card** enabled, the gate closes immediately. With it disabled, review continues and an Exit button appears.
6. If no cards are due, the gate is skipped instantly.

## Architecture

| File                                    | Role                                                                                                               |
|-----------------------------------------|--------------------------------------------------------------------------------------------------------------------|
| `MainActivity.kt`                       | Setup flow, deck picker, card review UI (Compose); delegates state and logic to `MainViewModel`                    |
| `MainViewModel.kt`                      | Business logic and durable UI state; survives configuration changes and process death via `SavedStateHandle`        |
| `AnkiRepository.kt`                     | AnkiDroid ContentProvider queries: deck list, due card, submit answer                                              |
| `ScreenUnlockService.kt`                | Foreground service; 1×1 invisible overlay window (BAL bypass) + unlock broadcast receiver + LeechBlock HTTP server |
| `GatekeeperServer.kt`                   | Minimal raw-socket HTTP server on `127.0.0.1:8765`; serves the holding page and fires the card gate intent         |
| `AnkiGatekeeperAccessibilityService.kt` | Monitors window changes and returns the app to the foreground                                                      |
| `CardWebView.kt`                        | Renders card HTML via WebView with local media served through a WebView request handler; supports dark mode              |

### Why the invisible overlay window?

Android 10+ blocks background `startActivity()` calls unless the calling UID has a visible window (`callingUidHasNonAppVisibleWindow`). A 1×1 transparent `TYPE_APPLICATION_OVERLAY` view in the service satisfies this check, allowing the unlock receiver to reliably bring the app to the foreground on every unlock.

### Why the accessibility service?

The accessibility service listens for `TYPE_WINDOW_STATE_CHANGED` events. If the user tries to navigate away while a card is still due (before answering the first card of the session), the service calls `startActivity` to bring AnkiGatekeeper back to the foreground. Once the first card is answered, `isLocked` is set to false and the service stops intercepting.

## AnkiDroid API

Cards are fetched and answered via AnkiDroid's public ContentProvider (`com.ichi2.anki.flashcards`):

- `reviewInfo` — returns the next due card for an optional deck filter
- `notes/{noteId}/cards/{ord}` — returns rendered question and answer HTML
- Updating `reviewInfo` with `ease` (1–4) and `time_taken` submits the answer to the scheduler

Permission required: `com.ichi2.anki.permission.READ_WRITE_DATABASE`

## Media / Images

AnkiDroid supplies rendered cards and sound filenames through its review API. Gatekeeper reads the matching files from shared storage. By default it uses `/storage/emulated/0/AnkiDroid/collection.media`. Give Gatekeeper storage access during setup.

If a clip is missing, verify it plays in AnkiDroid and that media sync is complete. Open the gear icon, tap **Media folder**, and enter the full Android path to the folder containing those files. For an AnkiDroid collection in private storage (such as `Android/data/com.ichi2.anki`), copy the contents of a synced desktop Anki profile's `collection.media` folder to a shared folder on the phone, for example `/storage/emulated/0/Documents/AnkiMedia`, and select that path. Refresh the copy when you add media. The deck and ratings still come from AnkiDroid.

Gatekeeper supports Anki `[sound:filename]` tags and relative HTML audio, video, and image sources. Playback depends on the codecs supported by the phone's Android WebView.

### Import deck audio

In desktop Anki or AnkiDroid, export a deck as an Anki Deck Package (`.apkg`) with media included. Transfer the package to your phone. Open Gatekeeper’s gear icon, tap **Import deck audio**, and select the package from Downloads. The confirmation shows how many recordings were imported. You can import additional decks or repeat the import after adding audio.

Gatekeeper looks in the configured media folder first, then in its private imported recordings. Importing audio leaves the cards and review history in AnkiDroid.
