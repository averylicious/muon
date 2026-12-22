# Muon as it is: reference screens (Gen 4 — Progressive Blur)

These are real screenshots of **Gen 4 - Progressive Blur** (`dev.avery.muon.canary`, `0.3.2-canary.2030`, `versionCode=2030`) on the user's Pixel 8 (Android 17 QPR2, 1080 × 2400, 420 dpi), captured on 2026-12-16 against their 959-song Tauon library. Every screen is shown in light and dark, plus two landscape views. They exist so an agent without phone access can see exactly what the app draws today.

**This folder is the single visual baseline for the current Gen 4 app.** The superseded `docs/design/gen-4-progressive-blur/` proposal mockups have been retired. Where anything here differs from code, trust the Compose source and retake these screenshots after major UI changes.

Two README showcase composites are built from the same Pixel 8 capture (each with a `-dark` twin for GitHub's dark theme):

- `hero.jpg` / `hero-dark.jpg`: editorial split showcase with Library Songs (light, Floating glass capsules), Now Playing (light, progressive cover blur and wavy seek bar), and On this device (dark, Floating glass capsules).
- `features-bento.jpg` / `features-bento-dark.jpg`: four-tile feature overview highlighting Now Playing, the side-by-side landscape player, Floating frosted glass capsules + live `Up next`, and On this device.

![Light](overview-light.jpg)

![Dark](overview-dark.jpg)

## The screens

| File | Screen | Worth knowing |
| --- | --- | --- |
| `*-01-songs` | Library, Songs (idle) | Collapsing time-of-day greeting, connected segmented library tabs (`Songs \| Albums \| Artists \| Playlists`), song count, tonal sort pill (`Recently added ⌄`), and Expressive joined track cards with `⋮` action buttons. |
| `*-02-albums` | Library, Albums | Horizontal **Jump back in** carousel above the album count, tonal sort pill, and two-column cover grid. |
| `*-03-artists` | Library, Artists | Round artist avatars using their newest album cover, count, and `Most songs ⌄` tonal sort pill. |
| `*-04-playlists` | Library, Playlists | Playlists with 2×2 cover mosaics (or single cover for single-album lists) and song counts. |
| `*-05-songs-miniplayer` | Songs, with playback active | Playing row highlighted with Material 3's native `SegmentedListItem(selected)` pill, equalizer bars over the cover, `⏸ Playing` label, and frosted mini player above the nav bar. |
| `*-06-album` | Album page | Centered hero cover, title, `artist · N songs, M minutes`, connected `Play \| Shuffle \| Save copies` button group, size estimate note, and joined numbered track rows. |
| `*-07-artist` | Artist page | Circular 2×2 artist mosaic, album/song count, connected `Play \| Shuffle \| Save copies` group, horizontal Albums shelf, and joined Songs rows. |
| `*-08-playlist` | Playlist page | Compact top bar with playlist title and count, connected `Play \| Shuffle \| Save copies` group, and joined track rows. |
| `*-09-now-playing` | Now Playing | Blurred cover backdrop with artwork-tinted controls, `⋮` song menu in top bar, animated **wavy seek bar** while playing, tonal circular prev/next buttons flanking a squircle play/pause button, media volume slider, and integrated `Lyrics \| Up next` switcher capsule. |
| `*-10-queue` | Now Playing → Up next | Compact current-song header over the blurred cover, `Next up` joined queue cards with left drag handles (when shuffle is off) and per-row `⋮` menus, wavy seek bar, and playback controls kept in reach. |
| `*-11-lyrics` | Now Playing → Lyrics | Integrated lyrics view over the blurred cover with optional LRCLIB synced-lyrics opt-in card. Lyrics text is blurred here only because lyrics are copyrighted; in the app it renders crisp and selectable. |
| `*-12-search` | Search at rest | Frosted pill search bar with recent search chips, circular artist mosaics, and a 3-column album grid. |
| `*-13-song-actions` | Song actions sheet (`⋮` / long press) | Blurred library backdrop, track header, connected `Play \| Play next \| Add to queue` group, and joined `Go to album`, `Go to artist`, and `Save a copy` rows. |
| `*-14-settings` | Settings (top) | Accent section headings, leading icons on every row, `● Connected` pill, `Refresh library`, `Disconnect`, `Even out volume`, and opt-in `Find synced lyrics online` (LRCLIB). |
| `*-15-settings-storage` | Settings (Storage & Appearance) | Storage usage summary bar (`Muon uses 145 MB`), `On this device` row with Clear action and chevron, `Played-song cache` wavy meter, segmented `1 GB \| 2 GB \| 5 GB \| 10 GB` cache limit selector, download quality, and Appearance / Blur / Navigation bar switches below. |
| `*-16-on-this-device` | On this device (saved copies) | Collapsing large header (`60 songs · 145 MB · this phone`), breakdown card (`Downloads`, `Played-song cache`, wavy meter, `Offline only · Why?`), pill search bar, connected `All \| Downloads \| Cached` filter, `Play \| Shuffle`, `A–Z ⌄` sort, and unified copy list with offline covers. |
| `landscape-01-library` | Library, landscape | Left navigation rail, full-height track list, and right-side artwork-tinted `PlayerPanel` card with wavy progress bar, squircle pause button, and lyrics/queue icons. |
| `landscape-02-now-playing` | Now Playing, landscape | Two-pane layout over blurred cover: cover on the left, controls, wavy seek bar, volume slider, and top-right lyrics/queue/menu icons on the right. |

Not shown separately: the Connect screen (first run / after Disconnect), offline mode, Pure black dark theme, active download wavy progress rings / Retry save, and SD-card storage rows (hardware-dependent).

## Retaking them

Over ADB, and only with the user's explicit go-ahead for device access in that session. Run `python3 tools/device_settings.py save -s <serial>` before the first change and `restore -s <serial>` afterwards; it puts back dark mode, rotation and volume ([device notes](../../agent-workflow.md#device-testing-notes)). Mute with `python3 tools/phone.py -s <serial> mute`, toggle dark/light with `cmd uimode night yes|no`, and capture landscape with `wm user-rotation lock 1`. Never undo landscape with `wm user-rotation free`: it turns auto-rotate on. Save portrait screens at 540 × 1200 JPEG, landscape at 1200 × 540 JPEG, blur copyrighted lyrics, and regenerate `overview-light.jpg`, `overview-dark.jpg`, `hero.jpg`/`hero-dark.jpg`, and `features-bento.jpg`/`features-bento-dark.jpg`.
