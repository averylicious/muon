# On this device

On this device lists every saved copy and played-song cache entry on the phone in one list. It shows how much each part uses, filters by kind, searches, sorts, and plays or shuffles the copies shown. Failed or interrupted saves can be retried. Drawn by `SavedScreen.kt`, with `SavedLibrary.kt` (search, filter, order), `SavedPresentation.kt`, `SavedRetry.kt` and `OfflineUi.kt` (saving progress).

## Sub-features

- `saved-summary`: `<n> songs · <size> · this phone`, `Downloads · <n>` with `kept until deleted`, `Played-song cache` with `<used> of <limit> · oldest removed when full`.
- `saved-why`: `Offline only · Why?` explains why lossless songs play offline only.
- `saved-search`: `Search saved songs` field with `Clear search`.
- `saved-filter`: `All`, `Downloads`, `Cached` chips; one is `checked`.
- `saved-play`: `Play` and `Shuffle` for the copies shown.
- `saved-order`: `Order: A–Z` menu (A–Z, Artist, Recently added).
- `saved-rows`: each copy as `title, artists, m:ss`; a tap plays the shown list from it; details and `Delete` per copy.
- `saved-retry`: `Retry save` per interrupted or failed copy, `Retry all` with two or more.

## How to get to it (user POV)

- Settings → Storage → `On this device`.
- Tap **View** on the floating `Saving 3 of 12 · View` pill while a save runs.

## Driving it with phone.py

Preconditions:

- Baseline state (README). At least one saved copy and one cached song exist (Settings shows `<n> downloads` and a used cache).

- **Open it.** From Settings, tap the row. Run `untuck`, `tap Settings --exact`, then `tap "On this device"`. The header `On this device` and the summary line `<n> songs · <size> · this phone`.
- **Filter.** Run `tap Downloads --exact`, then `ui --grep "songs"`. `Downloads  clickable checked`, `All  … unchecked`, and the count line drops to the download count. Tap `Cached` and check its count; tap `All` to return.
- **Search.** Run `tap "Search saved songs"`, `type blame`. Only matching copies remain. Run `tap "Clear search"`.
- **Leave.** Run `back`. Settings returns.
- **Proof.** `shot <run>/saved-all`, `shot <run>/saved-downloads` after filtering, and the counts in each `.ui.txt`.

## Gotchas

- Two nodes read `Downloads`: the summary line `Downloads · 49` and the filter chip. `tap Downloads --exact` hits the chip.
- The filter and order are screen state, not saved settings. Still, leave `All` and `A–Z` showing.
- `Play`, `Shuffle` and row taps replace the queue. Mute first, and only when the task is about playing offline copies.
- `Delete` removes a copy the user saved. Only delete copies the run itself saved.
- `Retry save` downloads again from Tauon and needs the library loaded.
