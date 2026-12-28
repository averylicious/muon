# Gen 5 screen map

This page shows every Gen 5 screen as it is today, what is on it from top to bottom, and where the same thing appears twice. Start here before you design or change a Gen 5 screen. It describes the app, not a proposal, apart from the last section.

- **To tap through a screen or find its Compose files,** use the [feature map](../../../.claude/skills/verify/features/README.md).
- **To draw a mockup,** match the pictures here for shape, spacing and type. They are Pixel 8 screenshots (1080 × 2400), scaled down, of `0.4.1-canary.2140` and `.2174`, in the user's light theme with **Floating** bars.
- **Gen 4 pictures,** dark theme included, are in [`current/`](../current/README.md).

Delete this folder when Gen 5 ships.

## How the screens connect

```
Library ── Songs, Albums, Artists, Playlists, over Tauon or saved songs
  ├─ artist page ── album page
  ├─ album page
  └─ playlist page
Search ── artist page, album page
Mini player, on every tab ── Now Playing ── Lyrics, Up next
                               └─ Now Playing lab
Any song ── song menu ── album page, artist page
```

The button under the greeting switches the Library, and Search with it, to saved songs. While Tauon can't be reached, they show nothing else.

## On every tab

The mini player and the tabs float over the content and cover the bottom 20% of the screen. With **Shrink on scroll** on, scrolling folds them into one row that covers 11%.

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

A sheet over the blurred screen: cover, title, artists and album, then a `Play`, `Play next`, `Add to queue` group, then rows for `Go to album`, one `Go to artist` per artist, and `Download`.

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

1. `Close Now Playing`, a drag handle, `Now Playing lab` and ⋮.
2. Cover, title and artists.
3. Seek bar with elapsed and total time.
4. `Shuffle`, `Previous track`, `Play`, `Next track`, `Repeat`.
5. `Media volume` slider.
6. A capsule with `Lyrics` and `Up next`.

`Lyrics` and `Up next` replace the cover and the volume slider, and shrink the title into a small header. Behind everything is the moving backdrop, in the cover's colours.

**Now Playing lab** has 20 controls with drifting shapes: 5 choices, 4 sliders, 9 switches, `Play` and `Reset`. The picture shows the older `Style` row, which is now Static, Topo and Shapes. Whether it stays is still open ([#923](https://github.com/averylicious/muon/issues/923)).

## Settings

<img src="screens/settings-appearance.webp" alt="End of Settings" width="200">

`Theme` first, with `Auto`, `Light` and `Dark` always shown and the colors, `Pure black` and `Blur` when opened. Then six rows that open in place, one at a time:

| Row | Holds |
| --- | --- |
| `Tauon desktop` | The address, `Refresh library`, `Disconnect` |
| `Bottom bars` | Bar pictures, `Docked` or `Floating`, and `Customize` |
| `Now Playing` | Tabs `Backdrop` and `Lyrics`. Lyrics has `At a glance` and `Lyrics page`, all as pictures |
| `Volume leveling` | `Quiet`, `Normal` or `Loud` |
| `Synced lyrics` | What it sends to LRCLIB |
| `Storage` | `Cache limit`, `Download quality`, `Clear cache` and `Clear data`, plus `Store on SD card` with a card |

The page ends with a note about trusted networks.

## Landscape

| Library | Now Playing |
| --- | --- |
| ![Library, landscape](screens/landscape-library.webp) | ![Now Playing, landscape](screens/landscape-now-playing.webp) |

The tabs become a rail on the left. The mini player becomes a panel on the right, where `Lyrics` and `Up next` take the cover's place and a handle narrows it to a strip. Now Playing puts the cover on the left and the controls on the right, under three buttons: `Cover`, `Lyrics` and `Up next`. A view takes the cover's place in a wider card.

## Where it is crowded

These are measured from the screenshots, on a 2400 px tall screen.

| Screen | Bands above the first song | First song starts at |
| --- | --- | --- |
| Artist page | 4, one of them the album shelf | 70% |
| Album page | 3 | 59% |
| Library, Songs, at the top | 3 | 36% |
| Library, Songs, scrolled | 3 | 23% |
| Playlist page | 3 | 25% |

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
| 2 | Settings: give `Appearance` its own page, or split it into Colours, Bars and Now Playing | It holds 12 of the 22 rows | |
| 3 | Fold `Blur`, `Bottom bars` and `Blur made by` into one choice | All three decide how the bars look | |
| 4 | Keep the backdrop style in one place | It is in Settings and the lab | |
| 5 | Now Playing: hide the volume slider until it is needed | The phone's volume keys already do this | |
| 6 | Artist page: show songs first, albums after | Songs start at 70% | |
| 7 | Search: drop either the shelves at rest or `From your library` | They show the same kind of thing twice | |
