# Library

The Library tab greets the user by time of day and shows the desktop library in four views. Songs, Albums and Artists each have a count and an order. The button under the greeting switches it to saved songs only (see [saved songs](saved-songs.md)), and with Tauon unreachable it shows nothing else (`library-offline`). Tapping into an artist, album or playlist opens a page with Play, Shuffle and Save copies above its songs. A long press on any song opens the song menu. It is drawn by `LibraryScreen.kt` (header, order, album filter), `LibraryWords.kt` (the views as words), `Arrival.kt` (rows sliding in after a change), `GroundArt.kt` (the shape and lines beside the greeting, which fold away with it), `TrackList.kt` (song rows), `MuonApp.kt` (playlist pages), `AlbumScreens.kt` and `ArtistPage.kt` (pages), `PageToolbar.kt` (floating toolbar), `SongActions.kt` (song menu) and `SwipeToQueue.kt`.

## Sub-features

- `library-views`: `Songs`, `Albums`, `Artists`, `Playlists` as words under the greeting, the chosen one largest and `checked`.
- `library-count`: a count line in Songs and Artists (`959 songs`, `1141 artists`). Playlists shows a count per playlist instead.
- `library-album-kind`: in Albums, `All`, `Albums` (more than one song) and `Singles`, remembered. In `ui` they read `All albums`, `Only albums` and `Only singles`. Among all albums, one with more songs has a big cover, with its song count.
- `library-order`: the `Order: <label>` button, which a tap turns to the other order (Songs and Albums: Recently added, A–Z; Artists: Most songs, A–Z), remembered per view. It shows `New`, `Most` or `A–Z`. Playlists has none. While a list moves, a thumb stands at its right edge. Pulled, it shows a bubble with the letter (A–Z) or the place in the list. Neither is in `ui`: scroll, then drag from the thumb within a second (`script`), and take a `shot` while holding.
- `library-shuffle-all`: the round button beside the order in Songs, `desc=Shuffle all`. It replaces the queue.
- `library-playlist-tile`: a playlist's cover tile opens it, and `desc=Play <playlist>` on the cover plays it from the top. It replaces the queue.
- `library-page`: artist page (their picture in the top corner, `<n> albums, <n> songs`, `Albums` shelf, `Songs`), album page and playlist page, each with `Play`, `Shuffle` and `Save copies, about 98 MB` (it shows only the size), which is `Stop saving`, a ring with a cross, while its songs are being saved. An album page wears its cover's colors, with its songs and length beside the cover, a button for each of its artists, and `More by <artist>` under its songs. Back from an album opened there returns to the one before. Holding Back on a page opened from its tile shrinks it to a card that lands on the tile; opened from a song menu, an artist button or Search, it plays a step to the side instead.
- `library-page-toolbar`: on artist pages, once Play scrolls away, a floating bar with Back, `Back to top`, `Shuffle`, `Play`. On an album page Back stays at the top, and the cover, name and `Play` join it there. The Back label names where it goes: `Back to artists`, `Back to albums`, `Back to artist`, `Back to album` or `Back to search`. A playlist page opens under a drifting wall of its covers (one picture, not in `ui`), and its Back, `Back to playlists`, is joined by the name and `Play` in the same way.
- `library-top`: `desc=Back to top`, more than a screen down any of the four views and over saved songs: a round button above the bars, or with `Edge to edge` bars a tab on the mini player's top edge. It unfolds the greeting too. Not sideways.
- `library-song-menu`: sheet in the song's colors with `Play`, `Play next`, `Add to queue` and `Save a copy`, then the album and each credited artist by name, which `ui` reads as `Go to album, <title>` and `Go to artist, <name>`. On an album's or artist's own page, the entry for that album or artist is left out. `Save a copy` says `Saving “<title>”` over the bars, with `Undo`.
- `library-swipe-queue`: swipe a song toward the end for Play next, toward the start for Add to queue, with Undo. Rows on an album page don't swipe.
- `library-refresh`: pull down to reload from the desktop.
- `library-offline` (`OfflineLibrary.kt`, `SavedGroups.kt`, with the same album and artist tiles and page frames as online): while Tauon is unreachable, `Your music,` `with you.`, `Offline · <n> songs saved` (`on this phone` with the SD card out), a dashed shape, and `Songs`, `Albums` and `Artists` only, with each song listed and played once (finished download before cached copy). Each view, Search and Settings start with `Tauon isn't answering` and `Retry`, `Asking Tauon…` and `Stop`, or, when Android has taken the permission away, `Allow local network access` and `Allow`. Songs has the filters, order and shuffle of [saved songs](saved-songs.md). An album or artist opens a page of its copies, with `Back to albums` or `Back to artists`.

## How to get to it (user POV)

- Tap the `Library` tab. It is the tab Muon opens on.
- Views: tap a word under the greeting.
- Pages: tap an artist, album cover or playlist in its view, choose `Go to album` or `Go to artist` in any song menu, or tap an artist or album in Search.
- Song menu: long-press a song row, or tap its ⋮. Only album pages list the ⋮ in `ui`, as `More options for <title>, <artist>`. Elsewhere use `--hold`.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Media muted if you will tap Play, Shuffle or a song.

- **Switch views.** Tap each view. Run `phone.py -s $S tap Albums`, then `ui --grep Albums`. `Albums  clickable checked` and `Only albums  clickable unchecked`; `Songs` reads `unchecked`. Repeat for `Artists` (`Order: Most songs`) and `Playlists` (each playlist with `<n> songs`).
- **Order.** In Songs, tap the order button. Run `tap "Order:"`. It reads `Order: A–Z` and the songs start from the top in that order. Muon remembers it, so tap again to go back.
- **Album filter.** In Albums, run `tap "Only albums"`. It reads `checked`, and every cover has a song count under it. Muon remembers it, so run `tap "All albums"` afterwards.
- **Open an artist.** In Artists, tap a name. Run `tap Vicetone`. The page shows `desc=Back to artists`, `Vicetone`, `36 albums, 42 songs`, `Play`, `Shuffle`, and `desc=Save copies, about <n> MB`.
- **Floating toolbar.** Scroll the page. Run `swipe up`, then `ui --grep "Back to"`. `Back to artists`, `Back to top`, `Shuffle` and `Play` sit in one floating bar near the bottom.
- **Song menu.** Long-press a song. Run `tap Collide --hold --scroll 8`. A sheet shows the title, artists, then `Play`, `Play next`, `Add to queue`, `Go to album`, `Go to artist`, `Save a copy`. Run `back` to close it without acting.
- **Return.** Run `tap "Back to artists"`. The Artists view returns, still `checked`.
- **Proof.** `shot <run>/library-artists` before opening the artist and `shot <run>/library-artist-page` and `shot <run>/library-song-menu` after each step.

## Gotchas

- A tap on a song row starts it and replaces the queue, with no Undo. Never tap the list by coordinates. For a touch that must do nothing, tap the greeting.
- After a page or a long scroll, the floating bar can come back tucked. Only the current tab is then in the UI tree, as `desc=Library  clickable`, and a tap on it brings the others back. Run `untuck`.
- The order button's description is `Order: <current>`; the short word on it is not in `ui`.
- Album and artist tiles have text but no description. `tap <album title>` works.
- `Play`, `Shuffle`, `Play next` and `Add to queue` change the queue. With an empty queue, `Play next` and `Add to queue` start playing at once and offer no Undo. `Save copies` downloads the whole page. Tap it only when the task is about saving, and delete the copies among the saved songs afterwards.
- Pull-to-refresh asks the desktop for the whole library again. Skip it unless the task is about refreshing.
