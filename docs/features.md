# Using Muon

A tour of every screen and setting. For pictures of each one, see the [reference screens](design/current/README.md).

## Library

Beside the greeting, a big shape turns slowly with contour lines around it. It folds away as you scroll, slows to a stop 30 seconds after your last touch, and stays still on battery saver or with animations off.

The library has four views, named in words under the greeting. The chosen one grows, and its rows slide in from the side you moved to:

| View | Shows | Sort by |
|---|---|---|
| **Songs** | every track in Tauon's playlists, without duplicates, with a button that shuffles them all | Recently added, A–Z |
| **Albums** | covers in two sizes, a big one for an album with more songs. **All**, **Albums** and **Singles** choose which are listed | Recently added, A–Z |
| **Artists** | each credited artist, pictured by an album cover in a shape of their own. By **Most songs** the top artists stand largest | Most songs, A–Z |
| **Playlists** | Tauon's playlists as large tiles, each with a mosaic of its covers and its own **Play** | Tauon's order |

Albums and songs without a cover show Muon's hills instead. Each album has its own, the same everywhere.

- **Sorting:** tap the order to change it. More than a screen down, a button in the corner goes back to the top. While a list moves, pull the bar at its edge to go through it quickly. A bubble shows the letter in A–Z order, ticking lightly at each new one, and the place in the list in any other order. Muon remembers each view's order.
- **Refreshing:** pull down to reload changes from the desktop.
- **Album, artist and playlist pages:** each starts with **Play**, **Shuffle** and **Save copies**, then its songs. An artist's page opens under their picture in the top corner, in their own shape, and also shows the albums they appear on. On artist pages, once those buttons scroll away, a floating toolbar brings back Play, Shuffle, Back and Back to top. An album's page wears its cover's colors, opens its artists, and ends with more albums by them; its name and Play stay at the top as you scroll. A playlist's page does the same, under a wall of its covers that drifts slowly; the wall holds still on battery saver or with Android's animations off.
- **Back:** hold the Back gesture on a page to preview the page underneath, then let go or cancel. An album, artist or playlist you opened from its tile shrinks to a card and lands back on that tile.
- **Song menu:** long-press a song, or tap its ⋮, for Play next, Add to queue, Go to album, Go to artist for each artist credited, and Save a copy, which offers Undo. In Up next, ⋮ opens the same menu, with Remove from queue.
- **Swipe a song** towards the end for Play next, or towards the start for Add to queue. Each queue action offers Undo.

## Search

With floating bars, the Search tab widens into a field. Tapped, it takes over the bar and rises with the keyboard; Back closes it. With the other bar styles, or sideways, the field is at the top of the page. At rest, Search shows your recent searches, shortcuts, top artists and recent albums. **Surprise me** shuffles everything, **With lyrics** shuffles the songs Tauon has lyrics for, **Remixes** searches for them and **Saved songs** opens them in the Library. Typing searches titles, artists and albums across the whole library. The closest match leads as a card in its cover's colours, then matching artists, albums and songs. Playing a song from the results continues through the whole library in the Songs order. While Tauon can't be reached, Search looks through the copies on the phone instead, by song, artist and album. Recent searches stay on the phone (at most eight); **Clear** forgets them.

## Playing

- **Mini player:** it sits above the navigation bar. Swipe it sideways to skip, and tap it or swipe up to grow it into Now Playing. With the phone sideways, it becomes a panel beside the list instead: the cover, or **Lyrics** or **Up next** in its place, a seek bar and the buttons. Pull its handle, or tap it, to narrow the panel to a strip and give the list more room. Tap the cover to open Now Playing.
- **Now Playing:**
  - It takes its colours from the song's cover and, with **Blur** on, sits on a blurred copy of it.
  - Swipe the cover sideways to skip; drag the top down, or use Back, to put the player away. While you hold Back, the player shrinks to a card of its cover, song and artist.
  - A tray at the bottom shows the line being sung, or the next song when there are no timed lyrics. A long line wraps over the next one's place. Tap the tray or pull it up for Lyrics or Up next. Upright phones only; sideways, tap the cover to show the lyrics on it. **Both** in the Now Playing lab does that upright too.
  - The sliders icon opens the **Now Playing lab**: **Layout** switches back to the older design (**Today**) and picks what stays under open lyrics and Up next; **Lyrics** tunes the size, dimming and blur of lyrics on the cover and open, with five looks for open ones; **Backdrop** tunes what moves behind it. Its **Hills** are map lines around the big shape, which can sit under the cover, in the corner or twice, and kicks ripple out from it (Android 13 and up).
  - It has a seek bar, previous, play/pause, next, shuffle and repeat, a media volume slider and a ⋮ for the song menu. The played part of the seek bar is a wave that rolls while the song plays, and it turns wavy in place while a track buffers.
  - Previous restarts the song; pressed again within three seconds, or in a song's first three seconds, it goes to the song before.
  - **Lyrics** shows the lyrics Tauon has stored. With **Synced lyrics** on, timed lyrics from LRCLIB show first. The button stands out when the song has lyrics.
  - **Up next** shows what's playing and what's next. Drag to reorder when shuffle is off. Swipe a song left to remove it, or right to play it next. With shuffle on, only removing works.
- **Shuffle and repeat:** Repeat cycles Off, All and One. Both settings are remembered.
- **In the background:** playback carries on with the screen off, from the notification and the lock screen. Unplugging headphones pauses it.
- **Volume:** the slider is the phone's own media volume, for whatever speaker or headphones are in use. It doesn't change the volume on the desktop.

## Offline listening

- **Save a copy:** save a song from its menu, or a whole album, artist or playlist with **Save copies**. Saved copies play with no network and stay until you delete them. They are Opus copies at 84 kbps, made by Tauon. Saving skips songs that already have a finished or running download on an available store and tells you how many were already saved.
- **Played-song cache:** songs you play are also kept automatically, up to a limit you choose in Settings (1, 2, 5 or 10 GB; 2 GB by default), unless a finished or running download of the same song is already kept. When it's full, the oldest go first.
- **Covers and lyrics offline:** saved and cached songs keep their cover, and the lyrics Tauon has for them, so both show with no network: in the Library, Now Playing, the queue and the notification. Lyrics come only from your Tauon server; if online lyrics are on and LRCLIB already found timed lyrics for the song, those show first. Covers and lyrics of cached songs count towards the cache limit.
- **Saving progress:** while a **Save copies** batch runs, its button becomes a wavy ring that fills as songs finish, then shows a check, counting only the songs really being saved. A tap on the ring, which has a cross in it, stops the save and keeps the songs that finished. Scroll it out of view or leave the page and a **Saving 3 of 12 · View** pill floats above the bars instead; **View** opens the saved songs. Song lists never mark songs as saved.
- **Storage:** in Settings, shows how much of your library is saved, then what downloads, played songs, and covers and lyrics take up, the total, and how that is split between the phone and the SD card. While Tauon is away it counts the saved songs only.
- **Saved songs:** tap **From Tauon** under the greeting, and the Library shows only the songs kept on the phone or its SD card. The button then says how many are saved; tap it again for Tauon's library. Where there is no greeting, as with the phone sideways, a small round button does the same. **Songs**, **Albums** and **Artists** work as usual, and Songs can be narrowed to **Downloads** or **Cached**. Search then looks through saved songs too. Each song's menu says how it is kept and how big it is, and has **Delete copy**, which also removes any hidden extra copies of it. A copy being saved shows a wavy ring over its cover and its progress (**Saving · 42%**). Settings and Search open the same view.
- **Retry save:** a save that was **Interrupted** (for example by a restart or repeated failures), or that **Saving failed**, has a Retry button. Retry saves the song again from scratch, but only if Tauon still has it under the same number with the same details; otherwise it says the song changed and leaves the copy for you to delete. If a finished download of the song is already kept, Retry removes the unfinished copy without saving it again. With two or more to retry, **Retry all** sits above the list. Retry needs Tauon and the library loaded.
- **Connecting:** the first time, Muon asks for local network access, looks for Tauon on your Wi-Fi and connects when it finds exactly one server. Found several, it lists them. **Enter address** is there for the rest. The big shape's lines pulse while Muon is looking, and it grows as your playlists load. When it's connected, the shape moves up into the Library's header.
- **When Tauon can't be reached:** opening Muon shows **Reconnecting…** with **Play saved songs**, then the Library with only what's on the phone: **Songs**, **Albums** and **Artists** from your saved and cached songs. The big shape becomes a dashed outline until Tauon is back. An icon on each song shows whether it's a download or a cached copy. Muon keeps checking while it's open and returns to the live library by itself; **Retry** checks at once.
- **Lossless streams:** these play from memory and are never written to storage.
- **SD card:** on phones with a card slot, **Store on SD card** sends new copies to the card. Changing it affects only new copies; copies already saved stay where they are, and play and delete from there. Taking the card out hides its copies until it's back; songs from it stay in the queue. With Tauon there, they play from Tauon instead, and Now Playing says so for a moment. Otherwise a dashed note says the card isn't connected. Muon sees a card you put back once you reopen it.

## Settings

Each row opens in place, one at a time, and shows its current choice while closed.

- **Theme** is first: **Auto**, **Light** or **Dark**, always at hand. Auto follows the system. Opened, it has the rest:
  - **Color:** **Material You** takes colors from your wallpaper (Android 12 and later). **Muon** uses the app's own palette.
  - **Pure black** makes dark mode backgrounds true black for OLED screens.
  - **Blur** puts Now Playing on its blurred cover, blurs the library behind the player and the song menu, and frosts the mini player and navigation bar in portrait. Turn it off if the app stutters. The library blur and frosted bars need Android 12 or newer.
- **Tauon desktop:** the server's address, **Refresh library**, and **Disconnect**. Disconnect stops playback and forgets the server, but saved copies are kept.
- **Bars** are **Frosted**, **Tinted** or **Solid**, and **Floating** (the default) or **Edge to edge**. Moving pictures show each one. Frosted uses more battery. Floating bars on Android 17 QPR2 can also be **Liquid**, the default there: glass that bends what is behind its edges. Other phones start with Frosted. **Preview and adjust** shows the bars at their real size. Nothing changes in the app until you tap **Apply**:
  - **Style** has the same choices.
  - **Shape**, for floating bars: **Width**, **Height**, **Corners**, **Edge** (the room under the bars) and **Gap**. Pick one, then use the slider or drag the handle on the bar. Bars are **Separate** or **Joined** into one pane.
  - **Glass**, with Liquid, starts from **Clear**, **Soft** or **Deep**, then has **Bend**, **Blur**, **Tint** and **Shine**.
  - **Behavior**, for floating bars, plays itself out in the preview: **Tab labels** (**All**, **Current** or **None**), **Tuck in**, which folds the mini player beside the current tab while you scroll, **Slide tabs**, which lets you drag along the tabs, and **Bounce**, which sets how springy that is, and how the big shape lands in the Library's header.
- **Now Playing:** two tabs. **Backdrop** is what moves behind the player: **Album blur**, **Topo**, **Shapes** or **Hills**, the default. Under **Lyrics**, **On the player** sets where they show before you open them: in the **Tray** (the default), **Both** (a tap on the cover moves them there and back), on the **Cover**, or **Hidden**. **Opened** sets how they look once open. **Preview** tries both on a stand-in for the player, with the playing song's cover and made-up lyrics, and changes nothing until you tap **Apply**. The sliders icon in Now Playing opens the **Now Playing lab**, which tunes the rest while a song plays. A moving backdrop draws 60 times a second. **Smoother backdrop** lets it follow a faster screen, for more battery.
- **Even volume** plays songs at a similar loudness, using the ReplayGain tags in your music files. It turns loud songs down and never turns quiet ones up. It's off by default. Once it's on, **Loudness** sets how loud that is: **Quiet** (-18 LUFS), **Normal** (-14 LUFS) or **Loud** (-11 LUFS, the default). Louder levels turn songs down less, so more of the quieter songs stay as they are. See [tagging](#even-volume) below.
- **Synced lyrics** looks songs up on LRCLIB (lrclib.net) and falls back to Tauon. It sends the title, artist, album and length, and it's off by default.
- **Storage:** your saved songs, the played-song cache and its limit, download quality and the SD card switch.
- **Open-source licenses** lists the projects Muon is built on, with the full text of each license.

## Even volume

This needs ReplayGain tags in the music files on the desktop; Muon can't measure loudness itself. Tag the library with a ReplayGain tool such as `rsgain`, and tag new songs as you add them. Songs without tags are turned down by the library's typical amount, so they stay close to their neighbours.

## Two apps, side by side

**Muon** (Stable) and **Muon β** (Canary) are separate apps with separate settings and saved copies. Canary gets changes first, when a build is released for testing. See [Obtainium](obtainium.md).
