# On this device

On this device lists each saved or cached song on the phone once (picking a finished download before a cached copy, newest first), while the summary size covers every copy on the device. It shows how much each part uses, filters by kind, searches, sorts, and plays or shuffles the songs shown. Failed or interrupted saves can be retried. It is drawn by `SavedScreen.kt`, with `SavedLibrary.kt` (deduplication, search, filter, order), `SavedPresentation.kt`, `SavedRetry.kt` and `OfflineUi.kt` (saving progress).

## Sub-features

- `saved-summary`: `<n> songs · <size> · this phone` (or `phone and SD card`), `Downloads · <n>` with `kept until deleted`, `Played-song cache` with `<used> of <limit> · oldest removed when full`.
- `saved-why`: `Offline only · Why?` explains that Tauon can reuse track numbers, so Muon can't confirm a copy still matches the live song. `Got it` closes it.
- `saved-search`: `Search saved songs` field with `Clear search`.
- `saved-filter`: `All`, `Downloads`, `Cached` chips; one is `checked`.
- `saved-play`: `Play` and `Shuffle` for the copies shown.
- `saved-order`: `Order: A–Z` menu (A–Z, Artist, Recently added).
- `saved-rows`: each song as `title, artists, m:ss`; a tap plays the shown list from it. A long press opens its details (`Kept as`, `Stored on`, `Plays from`) with `Play` and `Delete`. Delete asks first and removes any hidden copies of the same song too.
- `saved-retry`: `Retry save` per interrupted or failed copy, `Retry all` with two or more. A song that is also cached still plays, reads `Save didn't finish`, and has both `Play` and `Retry save` in its details. If a finished download of the song is already kept, Retry removes the unfinished row without saving it again.

## How to get to it (user POV)

- Settings → Storage → `On this device`.
- Offline, the same copies are the Library tab itself: see `library-offline` in [library](library.md).
- Tap **View** on the floating `Saving 3 of 12 · View` pill while a save runs.

## Driving it with phone.py

Preconditions:

- Baseline state (README). At least one saved copy and one cached song exist (Settings shows `<n> downloads` and a used cache).

- **Open it.** From Settings, tap the row. Run `untuck`, `tap Settings --exact`, `tap Storage --exact`, then `tap "On this device"`. The header `On this device` and the summary line `<n> songs · <size> · this phone`.
- **Filter.** Run `tap Downloads --exact`, then `ui`. `Downloads  clickable checked`, `All  … unchecked`, and the count line reads `<shown> of <total> songs`. Tap `Cached` and check its count; tap `All` to return.
- **Search.** Run `tap "Search saved songs"`, `type blame`. Only matching copies remain. Run `tap "Clear search"`.
- **Details.** Run `tap <title> --hold`. The sheet shows `Kept as`, `Stored on` and `Plays from`. Run `back`.
- **Leave.** Run `back`. Settings returns. After a search, the first `back` only closes the keyboard.
- **Proof.** `shot <run>/saved-all`, `shot <run>/saved-downloads` after filtering, and the counts in each `.ui.txt`.

## Gotchas

- Two nodes read `Downloads`: the summary line `Downloads · 49` and the filter chip. `tap Downloads --exact` hits the chip.
- The filter, order and search text reset when you leave the screen. They survive rotation.
- `Play`, `Shuffle` and row taps replace the queue. Tap them only when the task is about playing offline copies.
- `Delete` removes a copy the user saved. Only delete copies the run itself saved.
- `Retry save` downloads again. It needs Tauon and the library loaded, and it skips songs that changed on the desktop.
