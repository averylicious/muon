# Library

The Library tab greets the user by time of day and shows the desktop library in four views. Songs, Albums and Artists each have a count and an order. With Tauon unreachable, it shows the copies on this phone instead (`library-offline`). Tapping into an artist, album or playlist opens a page with Play, Shuffle and Save copies above its songs. A long press on any song opens the song menu. It is drawn by `LibraryScreen.kt` (header, views, order menu), `GroundArt.kt` (the shape and lines beside the greeting, which fold away with it), `TrackList.kt` (song rows), `MuonApp.kt` (playlist pages), `AlbumScreens.kt` and `ArtistPage.kt` (pages), `PageToolbar.kt` (floating toolbar), `SongActions.kt` (song menu), `SwipeToQueue.kt` and `RecentAlbums.kt` (Jump back in).

## Sub-features

- `library-views`: `Songs`, `Albums`, `Artists`, `Playlists` segmented buttons; the chosen one is `checked`.
- `library-count`: a count line in Songs, Albums and Artists (`959 songs`, `890 albums`, `1141 artists`). Playlists shows a count per playlist instead.
- `library-order`: the `Order: <label>` menu (Songs and Albums: Recently added, A–Z; Artists: Most songs, A–Z), remembered per view. Playlists has none. Songs in A–Z order adds a letter scroller at the edge.
- `library-shuffle-all`: the round button beside the order in Songs, `desc=Shuffle all`. It replaces the queue.
- `library-playlist-tile`: a playlist's cover tile opens it, and `desc=Play <playlist>` on the cover plays it from the top. It replaces the queue.
- `library-jump-back-in`: `Jump back in` shelf atop Albums once three or more albums were played.
- `library-page`: artist page (their picture in the top corner, `<n> albums, <n> songs`, `Albums` shelf, `Songs`), album page and playlist page, each with `Play`, `Shuffle`, `Save copies` and a size line (`Saves 42 songs, about 98 MB on this device.`).
- `library-page-toolbar`: on artist and album pages, once Play scrolls away, a floating bar with Back, `Back to top`, `Shuffle`, `Play`. The Back label names where it goes: `Back to artists`, `Back to albums`, `Back to artist` or `Back to search`. A playlist page keeps `Back to playlists` at the top and has no floating bar.
- `library-song-menu`: sheet with `Play`, `Play next`, `Add to queue`, `Go to album`, `Go to artist` (one per credited artist) and `Save a copy`. On an album's or artist's own page, the entry for that album or artist is left out.
- `library-swipe-queue`: swipe a song toward the end for Play next, toward the start for Add to queue, with Undo. Rows on an album page don't swipe.
- `library-refresh`: pull down to reload from the desktop.
- `library-offline` (`OfflineLibrary.kt`, `SavedGroups.kt`, with the same album and artist tiles and page frames as online): while Tauon is unreachable, `Your music,` `with you.`, `Offline · <n> songs on this phone`, a dashed shape, and `Songs`, `Albums` and `Artists` only. Each view, Search and Settings start with `Tauon isn't answering` and `Retry`, `Asking Tauon…` and `Stop`, or, when Android has taken the permission away, `Allow local network access` and `Allow`. `Search saved songs` opens a field over Songs; `Play <n>`, `Shuffle` and `Order: A–Z` sit above the rows, which end in `Download` or `Cached`. An album or artist opens a page of its copies, with `Back to albums` or `Back to artists`.

## How to get to it (user POV)

- Tap the `Library` tab. It is the tab Muon opens on.
- Views: tap a segmented button under the greeting.
- Pages: tap an artist, album cover or playlist in its view, choose `Go to album` or `Go to artist` in any song menu, or tap an artist or album in Search.
- Song menu: long-press a song row, or tap its ⋮. Only album pages list the ⋮ in `ui`, as `More options for <title>, <artist>`. Elsewhere use `--hold`.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Media muted if you will tap Play, Shuffle or a song.

- **Switch views.** Tap each view. Run `phone.py -s $S tap Albums`, then `ui --grep Albums`. `Albums  clickable checked` and a count line `<n> albums`; `Songs` reads `unchecked`. Repeat for `Artists` (`Order: Most songs`) and `Playlists` (each playlist with `<n> songs`).
- **Order menu.** In Songs, tap the order button. Run `tap "Order:"`. A menu lists `Recently added  checked` and `A–Z  clickable unchecked`. Press `back` to close it without changing anything. Muon remembers the option you choose, so choose the original again afterwards.
- **Open an artist.** In Artists, tap a name. Run `tap Vicetone`. The page shows `desc=Back to artists`, `Vicetone`, `36 albums, 42 songs`, `Play`, `Shuffle`, `desc=Save copies` and a `Saves … on this device.` line.
- **Floating toolbar.** Scroll the page. Run `swipe up`, then `ui --grep "Back to"`. `Back to artists`, `Back to top`, `Shuffle` and `Play` sit in one floating bar near the bottom.
- **Song menu.** Long-press a song. Run `tap Collide --hold --scroll 8`. A sheet shows the title, artists, then `Play`, `Play next`, `Add to queue`, `Go to album`, `Go to artist`, `Save a copy`. Run `back` to close it without acting.
- **Return.** Run `tap "Back to artists"`. The Artists view returns, still `checked`.
- **Proof.** `shot <run>/library-artists` before opening the artist and `shot <run>/library-artist-page` and `shot <run>/library-song-menu` after each step.

## Gotchas

- A tap on a song row starts it and replaces the queue, with no Undo. Never tap the list by coordinates. For a touch that must do nothing, tap the greeting.
- After a page or a long scroll, the floating bar can come back tucked. The tabs then vanish from the UI tree, so TalkBack can't reach them either, and only an unlabelled capsule shows left of the mini player. Run `untuck`.
- The order button's description is `Order: <current>`, and the current label also appears as plain text beside it. `tap "Order:"` hits the button.
- Album and artist tiles have text but no description, and the Jump back in covers have a description but no text. `tap <album title>` works for both.
- The order menu is a popup window. While it is open, `ui` lists only its options.
- `Play`, `Shuffle`, `Play next` and `Add to queue` change the queue. With an empty queue, `Play next` and `Add to queue` start playing at once and offer no Undo. `Save copies` downloads the whole page. Tap it only when the task is about saving, and delete the copies in On this device afterwards.
- Pull-to-refresh asks the desktop for the whole library again. Skip it unless the task is about refreshing.
