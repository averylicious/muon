# Offline songs

The Library can show only the songs kept on the phone: downloads and played songs still in the cache, each listed once (a finished download before a cached copy). The button under the greeting is the switch, and Search follows it. With Tauon unreachable the Library shows nothing else (`library-offline` in [library](library.md)), in the same view. It is drawn by `OfflineLibrary.kt` (views, filters, pages), `SavedScreen.kt` (rows, notices, a song's menu) and `OfflineSearch.kt`, with `LibraryScreen.kt` (the switch), `SavedLibrary.kt` (deduplication, filter, order), `SavedPresentation.kt`, `SavedRetry.kt` and `OfflineUi.kt` (saving progress).

## Sub-features

- `saved-switch`: `desc=Offline songs only`, `checked` over offline songs. It is the button under the greeting, `From Tauon` or `<n> songs offline`. It folds away with the greeting, so scroll to the top to switch. In a short window without a greeting it is a button with a download icon, or a check while on, in the bar or at the end of the views. It is gone while Tauon is away.
- `saved-top`: `Your music,` `with you.`, and `Songs`, `Albums` and `Artists` only.
- `saved-filter`: in Songs, `Downloads` and `Cached`. A tap keeps that kind only, and a second tap shows every song again.
- `saved-order`: the order button and `desc=Shuffle all`, as in the live Songs, with the order they share.
- `saved-rows`: each song as `title, artists, album, m:ss, Download` or `Cached`, in the row the live Songs have, with the kind's icon before the length; a tap plays the shown list from it.
- `saved-menu`: long-press a song for the song menu: `Download · Phone · 2.4 MB`, then `Play`, `Retry download` when it was cut off, `Delete download` or `Delete cached copy` with what it frees, and its album and artists among the saved songs. Delete asks first and removes any hidden copies of the same song too.
- `saved-retry`: `Retry download` per interrupted or failed copy, `Retry all` with two or more. A song that is also cached still plays and reads `Download didn't finish`. If a finished download of the song is already kept, Retry removes the unfinished row without downloading it again.
- `saved-search`: over saved songs, the Search field reads `Search offline songs` and finds only them.

## How to get to it (user POV)

- Library → tap `From Tauon` under the greeting. Tap it again for Tauon's library.
- `Offline songs` among Search's shortcuts. Back returns there, to Tauon's library.
- Tap **View** on the floating `Downloading 3 of 12 · View` pill while a download runs.

## Driving it with phone.py

Preconditions:

- Baseline state (README). At least one download and one cached song exist (Settings shows `<n> downloads` and a used cache).

- **Switch.** From the Library's top, run `tap "Offline songs only"`, then `ui`. `Your music,` and `<n> songs offline` show, and `Offline songs only  … checked`.
- **Back.** Run `tap "Offline songs only"` again: `Offline songs only … unchecked`, and the live songs show.
- **Filter.** Over saved songs, run `tap Downloads --exact`. It reads `checked` and only `Download` rows remain. Tap it again.
- **Menu.** Run `tap <title> --hold`. The menu shows how the song is kept and its size. Run `back`.
- **Proof.** `shot <run>/saved-on` and `shot <run>/saved-downloads`.

## Gotchas

- Switching moves each part by itself (`LibrarySwap.kt`): the greeting changes, the button grows or shrinks, and the rows come in one by one. Film it to judge it; a still taken within half a second shows it half done.
- The switch stays where it was left, also after a rotation. Put it back to Tauon's library when done.
- `Shuffle all` and row taps replace the queue. Tap them only when the task is about playing saved songs.
- `Delete download` removes a song the user saved. Only delete copies the run itself saved.
- `Retry download` downloads again. It needs Tauon and the library loaded, and it skips songs that changed on the desktop.
