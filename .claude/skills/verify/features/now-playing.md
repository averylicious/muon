# Now Playing

The mini player sits above the tabs with the current song, a play button and Next. Tapping it grows it into Now Playing: cover art, title, a seek bar, transport, shuffle and repeat, a media volume slider, and a tray that opens Lyrics and Up next. It is drawn by `MiniPlayer.kt`, `NowPlayingScreen.kt`, `PlayerMorph.kt` and `MiniPlayerDrag.kt`/`PlayerDismissDrag.kt` (open and close), `MediaVolumeSlider.kt`, `LyricStack.kt` (lyrics in the tray and on the cover), `LyricsScreen.kt`, `QueueScreen.kt` (Up next), `LivingBackdrop.kt`, `HillBackdrop.kt`, `ShapeField.kt`, `CoverBackdrop.kt` and `ArtworkTheme.kt` (backdrop and colours), and `PlaybackBeat.kt`, which reads the beat from the player's audio, where `DrumEar.kt` tells drums from other notes.

## Sub-features

- `np-mini`: `desc=Mini player, <title>, <artists>` with `desc=Play`/`Pause` and `desc=Next track`.
- `np-open`: the player with `desc=Close Now Playing`, `desc=More options for this song`, `desc=Album artwork, …`, title and artists.
- `np-transport`: `Playback position` seek bar with elapsed and total time, `Shuffle` and `Repeat` toggles (`checked`/`unchecked`), `Previous track`, `Play`/`Pause`, `Next track`.
- `np-volume`: `Media volume` slider (the phone's media volume).
- `np-tray`: with timed lyrics, the tray shows the line being sung as `desc=Lyrics`, and its round button is `desc=Up next`. Without them it shows the next song as `desc=Up next`, and the button is `desc=Lyrics`.
- `np-cover-lyrics`: with timed lyrics, a tap on the cover moves them onto it, and another tap moves them back. Upright that is the default, set by `At a glance` in Settings.
- `np-lyrics`: `Lyrics` view. Timed lyrics are one tappable row per line, and a tap seeks there. Plain lyrics are one block of text. The first line of either names the source: `desc=Lyrics from <source>`, with `(fallback)` after Tauon when LRCLIB was asked and had none. With nothing to show there is an icon in a cookie shape over `Instrumental`, `No lyrics found` or `No lyrics in Tauon`, or an error with `Retry`. An empty Up next reads `End of queue` the same way.
- `np-menu`: upright on the cover, `desc=More options for this song` moves the cover into its corner and shows the album, each artist, `Play again next`, `Add to queue` and `Download`. The cover, the button or Back closes it. Sideways, with large text and over Lyrics or Up next, it is the Library's song menu without `Play`.
- `np-up-next`: `Up next` view: `Next up`, `<n> songs, <h> hours <m> min`, rows with `More options for <title>`. A tap on a row plays it. Its ⋮ opens the song menu with `Play`, `Play next` (not with shuffle on, nor for the first song), `Remove from queue`, and the album and artists.
- `np-close`: `Close Now Playing`, or dragging the top bar down, returns to the mini player. Back does too: held, the player shrinks to a card of its cover, song and artist, which turns into the mini player when let go (sideways into the panel, and the top bar is dragged to the right instead of down). But from Lyrics or Up next it returns to the cover first.
- `np-card-out`: a song saved on an SD card that is out. With Tauon there, `Streaming from Tauon` with `SD card isn't connected` under it for five seconds, and the song plays from Tauon. Without Tauon, a dashed `SD card isn't connected` with `Details`, which opens a dialog with `Got it`; the mini player says `SD card isn't connected` in place of the artist. Needs the card ejected and Muon reopened: ask first.

## How to get to it (user POV)

- Tap the mini player, or swipe it up. A sideways swipe on the mini player or the cover changes the track.
- Lyrics and Up next: tap or pull up the tray under the volume slider, or tap its round button. From one, the round button beside the playback buttons or the capsule leads to the other. To close either, pull down from its handle or just under it; in Up next, the whole `Next up` line pulls too while the list is at its top.
- Close: Back, the collapse button, or drag the player down.

## Driving it with phone.py

Preconditions:

- Baseline state (README); a song is in the queue so the mini player shows.
- Media is muted (your first phone command does it; `doctor` shows `muted=true`).

- **Open the player.** Tap the mini player. Run `tap "Mini player"`. `desc=Close Now Playing`, the title, `Playback position`, `Shuffle`, `Previous track`, `Play`, `Next track`, `Repeat`, `Media volume`, `Lyrics`, `Up next`.
- **Lyrics.** Run `tap Lyrics --exact`. The title moves to the top and lyric lines fill a scroll area. Run `back` to return to the player.
- **Up next.** Run `tap "Up next"`. `Next up` and a count line; the next songs with ⋮ buttons. Run `back`.
- **Playback moves (muted).** Run `tap Play --exact`, then `ui --grep ":"` twice a few seconds apart. The elapsed time grows and the button reads `Pause`. Tap `Pause` to stop. When the button is not what you are proving, `phone.py play` and `pause` do the same. This moves the user's place in the song. Leave it paused as you found it.
- **Close.** Run `back`. The mini player returns above the tabs.
- **Proof.** `shot <run>/np-player`, `shot <run>/np-lyrics`, `shot <run>/np-up-next`, and for playback two `.ui.txt` reads with different elapsed times.

- **The backdrop moves.** Run `phone.py play` and take two `shot`s a second apart: the lines or shapes sit in different places. Run `phone.py pause`.

## Gotchas

- With `Pure black` on in dark mode, Now Playing shows no backdrop. `Hills` and `Map lines` need Android 13; before that, `Hills` is one big shape.
- After a restart, the queue is restored paused with `0:00` and a `disabled` seek bar until Play is tapped. That is not a bug.
- Lyrics need the song to have them (from Tauon, or from LRCLIB when **Synced lyrics** is on). Without them the view says so. Report the step as not verified for that song.
- Shuffle and Repeat are remembered settings. Toggle them back to their starting state.
- Reordering or removing in Up next changes the user's queue. Removing offers Undo. Use it.
- The `Media volume` slider is the phone's media volume. Don't drag it. The hooks mute media and restore the volume.
- `phone.py swipe down` does not close the player, because only the top bar drags. Use `back`.
- Repeat cycles Off, All, One. `ui` shows All and One both as `checked`, so take a screenshot to tell them apart.
- In landscape a panel on the right replaces the mini player. It has no `Mini player` label. Open the player with `tap "Album artwork"`, with `Open Now Playing` in its corner, or by dragging the panel's handle to the left. In the panel, `Lyrics` and `Up next` swap the cover for their view and back, and `Collapse player panel` (its handle, which can also be dragged) turns it into a strip with `Expand player panel`. It steps aside while a preview in Settings is open. In the open player, `Cover`, `Lyrics` and `Up next` are three buttons at the top, the chosen one `checked`. The view opens in a card on the left; `Shuffle` and `Repeat` show only beside the cover.
