# Saved songs

The Library can show only the songs kept on the phone: downloads and played songs still in the cache, each listed once (a finished download before a cached copy). The line under the greeting is the switch, and Search follows it. With Tauon unreachable the Library shows nothing else (`library-offline` in [library](library.md)), in the same view. It is drawn by `OfflineLibrary.kt` (views, filters, pages), `SavedScreen.kt` (rows, notices, a song's menu) and `OfflineSearch.kt`, with `LibraryScreen.kt` (the switch), `GroundArt.kt` (the shape, stronger over saved songs), `SavedLibrary.kt` (deduplication, filter, order), `SavedPresentation.kt`, `SavedRetry.kt` and `OfflineUi.kt` (saving progress).

## Sub-features

- `saved-switch`: `desc=Saved songs`, `checked` over saved songs. It is the line under the greeting, `From Tauon` or `<n> songs saved`. Once the greeting has folded away it is a round button in the bar, outlined or filled. In a short window without a greeting it stands in the bar, or at the end of the views. It is gone while Tauon is away.
- `saved-top`: `Your music,` `with you.`, and `Songs`, `Albums` and `Artists` only.
- `saved-filter`: in Songs, `Downloads` and `Cached`. A tap keeps that kind only, and a second tap shows every song again.
- `saved-order`: the order button and `desc=Shuffle all`, as in the live Songs, with the order they share.
- `saved-rows`: each song as `title, artists, m:ss, Download` or `Cached`; a tap plays the shown list from it.
- `saved-menu`: long-press a song for the song menu: `Download · Phone · 2.4 MB`, then `Play`, `Retry save` when its save was cut off, `Delete copy` with what it frees, and its album and artists among the saved songs. Delete asks first and removes any hidden copies of the same song too.
- `saved-retry`: `Retry save` per interrupted or failed copy, `Retry all` with two or more. A song that is also cached still plays and reads `Save didn't finish`. If a finished download of the song is already kept, Retry removes the unfinished row without saving it again.
- `saved-search`: over saved songs, the Search field reads `Search saved songs` and finds only them.

## How to get to it (user POV)

- Library → tap `From Tauon` under the greeting. Tap the line again for Tauon's library.
- Settings → Storage → `Saved songs`, or `Saved songs` among Search's shortcuts. Back returns there, to Tauon's library.
- Tap **View** on the floating `Saving 3 of 12 · View` pill while a save runs.

## Driving it with phone.py

Preconditions:

- Baseline state (README). At least one download and one cached song exist (Settings shows `<n> downloads` and a used cache).

- **Switch.** From the Library's top, run `tap "Saved songs"`, then `ui`. `Your music,` and `<n> songs saved` show, and `Saved songs  … checked`.
- **Folded.** Run `swipe up`, then `ui --grep "Saved songs"`. The button is now in the bar, still `checked`. Tap it: `Saved songs … unchecked`, and the live songs show.
- **Filter.** Over saved songs, run `tap Downloads --exact`. It reads `checked` and only `Download` rows remain. Tap it again.
- **Menu.** Run `tap <title> --hold`. The menu shows how the song is kept and its size. Run `back`.
- **From Settings.** Run `untuck`, `tap Settings --exact`, `tap Storage --exact`, then `tap "Saved songs"`. Run `back`: Settings returns.
- **Proof.** `shot <run>/saved-on`, `shot <run>/saved-folded` and `shot <run>/saved-downloads`.

## Gotchas

- The switch stays where it was left, also after a rotation. Put it back to Tauon's library when done.
- `Shuffle all` and row taps replace the queue. Tap them only when the task is about playing saved songs.
- `Delete copy` removes a song the user saved. Only delete copies the run itself saved.
- `Retry save` downloads again. It needs Tauon and the library loaded, and it skips songs that changed on the desktop.
