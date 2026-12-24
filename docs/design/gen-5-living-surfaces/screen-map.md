# Gen 5 screen map

This page shows every Gen 5 screen as it is today, what is on it from top to bottom, and where the same thing appears twice. Start here before you design or change a Gen 5 screen. It describes the app, not a proposal, apart from the last section.

- **To tap through a screen or find its Compose files,** use the [feature map](../../../.claude/skills/verify/features/README.md).
- **To draw a mockup,** match the pictures here for shape, spacing and type. They are Pixel 8 screenshots (1080 × 2400), scaled down, of `0.4.1-canary.2140` and `.2174`, in the user's light theme with **Floating** bars.
- **Gen 4 pictures,** dark theme included, are in [`current/`](../current/README.md).

Delete this folder when Gen 5 ships.

## How the screens connect

```
Library ── Songs, Albums, Artists, Playlists
  ├─ artist page ── album page
  ├─ album page
  └─ playlist page
Search ── artist page, album page
Settings ── On this device
Mini player, on every tab ── Now Playing ── Lyrics, Up next
                               └─ Now Playing lab
Any song ── song menu ── album page, artist page
```

While Tauon can't be reached, the Library tab shows On this device instead.

## On every tab

The mini player and the tabs float over the content and cover the bottom 20% of the screen. With **Tuck in** on, scrolling folds them into one row that covers 11%.

- **Mini player:** cover, title, artists, `Play`, `Next track` and a thin progress line. A tap or a swipe up opens Now Playing. A sideways swipe changes the song.
- **Tabs:** `Library`, `Search`, `Settings`.

## Library

| Songs | Playlists | Artist page | Album page |
| --- | --- | --- | --- |
| ![Library, Songs](screens/library-songs.webp) | ![Library, Playlists](screens/library-playlists.webp) | ![Artist page](screens/artist-page.webp) | ![Album page](screens/album-page.webp) |

**The four views,** from the top:

1. Greeting (`Good afternoon.`). Scrolling collapses it into the title `Library`.
2. View buttons: `Songs`, `Albums`, `Artists`, `Playlists`.
3. Count and order button. Playlists has neither.
4. The content. Songs are joined rows with cover, title, artists and album, length and ⋮. Albums is a grid of covers, a big one for an album with more songs. Artists and Playlists are plain rows.

**Pages** share one shape: Back, a header, `Play`, `Shuffle` and `Save copies` with its size, then songs. An artist page puts an `Albums` shelf above the songs. An album page wears its cover's colors and ends with `More by`. A playlist page opens under a drifting wall of its covers. Once `Play` scrolls away, an artist page gains a floating `Back to top` bar, and album and playlist pages keep Back, the name and `Play` at the top.

## Song menu

<img src="screens/song-menu.webp" alt="Song menu" width="200">

A sheet over the blurred screen: cover, title, artists and album, then a `Play`, `Play next`, `Add to queue` group, then rows for `Go to album`, one `Go to artist` per artist, and `Save a copy`.

## Search

| At rest | Results |
| --- | --- |
| ![Search at rest](screens/search-rest.webp) | ![Search results](screens/search-results.webp) |

- **At rest:** the search field, `Recent searches` chips with `Clear`, an `Artists` shelf and an `Albums` grid.
- **Field open and empty:** the chips, then `From your library` with a few artists and albums.
- **Results:** `Artists`, `Albums` and `Songs`, or one line that says nothing matches.

## Now Playing

| Player | Up next | Now Playing lab |
| --- | --- | --- |
| ![Now Playing](screens/now-playing.webp) | ![Up next](screens/up-next.webp) | ![Now Playing lab](screens/backdrop-lab.webp) |

**Player,** from the top:

1. `Collapse the player`, a drag handle, `Now Playing lab` and ⋮.
2. Cover, title and artists.
3. Seek bar with elapsed and total time.
4. `Shuffle`, `Previous`, `Play`, `Next track`, `Repeat`.
5. `Media volume` slider.
6. A capsule with `Lyrics` and `Up next`.

`Lyrics` and `Up next` replace the cover and the volume slider, and shrink the title into a small header. Behind everything is the moving backdrop, in the cover's colours.

**Now Playing lab** has 20 controls with drifting shapes: 5 choices, 4 sliders, 9 switches, `Play` and `Reset`. The picture shows the older `Style` row, which is now Static, Topo and Shapes. Whether it stays is still open ([#923](https://github.com/averylicious/muon/issues/923)).

## On this device

<img src="screens/on-this-device.webp" alt="On this device" width="200">

1. Back, title, and a line with the song count and size.
2. Storage card: `Downloads`, `Played-song cache` with a meter, and `Offline only · Why?`.
3. `Search saved songs`.
4. Filter: `All`, `Downloads`, `Cached`.
5. `Play` and `Shuffle`.
6. Count and order button.
7. The songs.

## Settings

<img src="screens/settings-appearance.webp" alt="End of Settings" width="200">

`Theme` first, with `Auto`, `Light` and `Dark` always shown and the colors, `Pure black` and `Blur` when opened. Then six rows that open in place, one at a time:

| Row | Holds |
| --- | --- |
| `Tauon desktop` | The address, `Refresh library`, `Disconnect` |
| `Bars` | Bar pictures, `Edge to edge` or `Floating`, and `Preview and adjust` |
| `Now Playing` | `Backdrop` and `Lyrics on the player`, both as pictures |
| `Even volume` | `Loudness` |
| `Synced lyrics` | What it sends to LRCLIB |
| `Storage` | `On this device`, `Played-song cache`, `Cache limit`, `Download quality`, plus `Store on SD card` with a card |

The page ends with a note about trusted networks.

## Landscape

| Library | Now Playing |
| --- | --- |
| ![Library, landscape](screens/landscape-library.webp) | ![Now Playing, landscape](screens/landscape-now-playing.webp) |

The tabs become a rail on the left. The mini player becomes a panel on the right, where `Lyrics` and `Up next` take the cover's place and a handle narrows it to a strip. Now Playing puts the cover on the left and the controls on the right, and moves `Lyrics` and `Up next` to the top bar.

## Where it is crowded

These are measured from the screenshots, on a 2400 px tall screen.

| Screen | Bands above the first song | First song starts at |
| --- | --- | --- |
| On this device | 6 | 71% |
| Artist page | 4, one of them the album shelf | 70% |
| Album page | 3 | 59% |
| Library, Songs, at the top | 3 | 36% |
| Library, Songs, scrolled | 3 | 23% |
| Playlist page | 3 | 25% |

On this device shows the least music: with the bars in place, about two songs fit.

**The same thing in more than one place:**

- `Theme` and the backdrop style are in both Settings and the Now Playing lab.
- `Vibrant mini player` changes the bars but is only in the Now Playing lab, not with the other bar settings.
- Eight of the 12 `Appearance` rows are about the bars, blur or the backdrop.
- The song menu's `Play` does what a tap on the song does.
- Artists and albums appear as Library views, as Search shelves, and again when the search field opens.

## Ideas to mark up

These are suggestions from an agent, not decisions. Write **keep**, **change** or **no** in the last column.

| # | Idea | Why | User's call |
| --- | --- | --- | --- |
| 1 | On this device: move the storage card into Settings, and put search behind an icon | Brings the first song from 71% to roughly the middle of the screen | |
| 2 | Settings: give `Appearance` its own page, or split it into Colours, Bars and Now Playing | It holds 12 of the 22 rows | |
| 3 | Fold `Blur`, `Bars` and `Android 17 backdrop blur` into one choice | All three decide how the bars look | |
| 4 | Keep the backdrop style in one place | It is in Settings and the lab | |
| 5 | Now Playing: hide the volume slider until it is needed | The phone's volume keys already do this | |
| 6 | Artist page: show songs first, albums after | Songs start at 70% | |
| 7 | Search: drop either the shelves at rest or `From your library` | They show the same kind of thing twice | |
