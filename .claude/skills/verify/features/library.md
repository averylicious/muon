# Library

The Library tab greets the user by time of day and shows the desktop library in four views, each with its own count and order. Tapping into an artist, album or playlist opens a page with Play, Shuffle and Save copies above its songs. A long press on any song opens the song menu. Drawn by `LibraryScreen.kt` (header, views, order menu), `TrackList.kt` (song rows), `AlbumScreens.kt` and `ArtistPage.kt` (pages), `PageToolbar.kt` (floating toolbar), `SongActions.kt` (song menu), `SwipeToQueue.kt` and `RecentAlbums.kt` (Jump back in).

## Sub-features

- `library-views`: `Songs`, `Albums`, `Artists`, `Playlists` segmented buttons; the chosen one is `checked`.
- `library-count`: a count line per view (`959 songs`, `890 albums`, `1141 artists`).
- `library-order`: the `Order: <label>` menu (Songs and Albums: Recently added, A–Z; Artists: Most songs, A–Z), remembered per view.
- `library-jump-back-in`: `Jump back in` shelf atop Albums once three or more albums were played.
- `library-page`: artist page (`<n> albums, <n> songs`, `Albums` shelf, `Songs`), album page and playlist page, each with `Play`, `Shuffle`, `Save copies` and a size line (`Saves 42 songs, about 98 MB on this device.`).
- `library-page-toolbar`: once Play scrolls away, a floating bar with `Back to artists`, `Back to top`, `Shuffle`, `Play`.
- `library-song-menu`: sheet with `Play`, `Play next`, `Add to queue`, `Go to album`, `Go to artist` (one per credited artist) and `Save a copy`.
- `library-swipe-queue`: swipe a song toward the end for Play next, toward the start for Add to queue, with Undo.
- `library-refresh`: pull down to reload from the desktop.

## How to get to it (user POV)

- Tap the `Library` tab. It is the tab Muon opens on.
- Views: tap a segmented button under the greeting.
- Pages: tap an artist, album cover or playlist in its view; or `Go to album` / `Go to artist` from the song menu anywhere; or an artist or album from Search.
- Song menu: long-press a song row, or tap a row's ⋮ (`More options for <title>`) where one is shown.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Media muted if you will tap Play, Shuffle or a song.

- **Switch views.** Tap each view. Run `phone.py -s $S tap Albums`, then `ui --grep Albums`. `Albums  clickable checked` and a count line `<n> albums`; `Songs` reads `unchecked`. Repeat for `Artists` (`Order: Most songs`) and `Playlists` (each playlist with `<n> songs`).
- **Order menu.** In Songs, tap the order button. Run `tap "Order:"`. A menu lists `Recently added  checked` and `A–Z  clickable unchecked`. Press `back` to close it without changing anything. Choosing an option changes a remembered preference: choose the original back afterwards.
- **Open an artist.** In Artists, tap a name. Run `tap Vicetone`. The page shows `desc=Back to artists`, `Vicetone`, `36 albums, 42 songs`, `Play`, `Shuffle`, `desc=Save copies` and a `Saves … on this device.` line.
- **Floating toolbar.** Scroll the page. Run `swipe up`, then `ui --grep "Back to"`. `Back to artists`, `Back to top`, `Shuffle` and `Play` sit in one floating bar near the bottom.
- **Song menu.** Long-press a song. Run `tap Collide --hold --scroll 8`. A sheet shows the title, artists, then `Play`, `Play next`, `Add to queue`, `Go to album`, `Go to artist`, `Save a copy`. Run `back` to close it without acting.
- **Return.** Run `tap "Back to artists"`. The Artists view returns, still `checked`.
- **Proof.** `shot <run>/library-artists` before opening the artist and `shot <run>/library-artist-page` and `shot <run>/library-song-menu` after each step.

## Gotchas

- After a page or a long scroll, the floating bar can come back tucked: the tabs vanish from the UI tree (TalkBack can't reach them either) and only an unlabelled capsule shows left of the mini player. Run `untuck`.
- The order button's description is `Order: <current>`, and the current label also appears as plain text beside it. `tap "Order:"` hits the button.
- Album cards in the grid have text but no description, and the Jump back in covers have a description but no text. `tap <album title>` works for both.
- On an artist's page, `Go to artist` lists only the other credited artists (Collide on Vicetone's page shows `Rosi Golan`).
- The order menu is a popup window: while it is open, `ui` lists only its options.
- `Play`, `Shuffle` and `Save copies` change the queue or storage. `Save copies` downloads the whole page; never tap it unless the task is about saving, and delete the copies in On this device afterwards.
- Pull-to-refresh asks the desktop for the whole library again; skip it unless the task is about refreshing.
