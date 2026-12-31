# Settings

Settings shows the version, the theme, then six rows that open in place, one at a time, then open-source licenses and a note about Tauon's trusted-network API. `SettingsScreen.kt` draws it, `SettingsFolds.kt` the folds, `LookPictures.kt` the picture choices, `BarsEditor.kt` the page behind `Customize`, and `PlayerPreview.kt` the one behind `Preview`. The stored choices are in `Appearance.kt` (appearance, bars, blur), `PlayerLab.kt` (lyrics on the player), `LibraryModel.kt` (connection), `ReplayGain.kt` (loudness), `SyncedLyrics.kt` (online lyrics) and `OfflineStore.kt` (cache limit and SD card).

## Sub-features

- `settings-version`: `Version <versionName>` under the title; matches doctor.
- `settings-theme`: `Theme` with Auto, Light, Dark always shown; open, `Color` with `Material You` or `Muon`, `Pure black` and `Blur`. It opens apart from the rows below.
- `settings-folds`: `Tauon desktop`, `Bottom bars`, `Now Playing`, `Volume leveling`, `Synced lyrics`, `Storage`. Each reads `Open` or `Closed`, with its current choice under its name. Opening one shuts the other, and scrolls what opened into view. Settings keeps its place and its open fold when another tab or a page below it shows.
- `settings-connection`: `Tauon desktop` with `<n> songs` and `Connected`; open, the address, `Refresh library` and `Disconnect`.
- `settings-bars`: moving pictures `Glass` (Android 17 QPR2 with `Floating` only)/`Frosted`/`Translucent`/`Solid`, with a line only for what costs battery or can't be used, `Docked`/`Floating`, and `Customize`.
- `settings-player`: `Now Playing` with the backdrop and the look of open lyrics as its line (`Hills, Roller lyrics`); open, two tabs. `Backdrop` has pictures (Album blur, Map lines, Shapes, Hills) and, on a screen faster than 60 Hz, the `Smoother backdrop` switch, off at first: turning it on asks (`Keep off`/`Turn on`), and it is unavailable with Album blur or with Battery Saver on. `Lyrics` has `At a glance` (Bottom, Tap cover, Cover, Off) and `Lyrics page` (Spotlight, Roller; none is chosen while the lab has another look). `Preview` is under both. The [Now Playing lab](./backdrop-lab.md) has the rest.
- `settings-playback`: `Volume leveling` switch beside its row; open, `Quiet`/`Normal`/`Loud`, only while the switch is on, and the status line. With no loudness tags found, the switch can't be turned on.
- `settings-lyrics`: `Synced lyrics` switch beside its row. While it is off, the row says what it sends to LRCLIB.
- `settings-storage`: a headline (`<n> of <total> songs offline`, `All <n> songs offline`, `<n> songs offline` without the live library, `No offline songs yet`) over a bar of the library, then one line each for `Downloads`, `Cached songs`, `Covers and lyrics` and `Muon uses`, and per place (`SD card` only with one, `This phone`) what Muon takes and what is free, `Cache limit` `1 GB`/`2 GB`/`5 GB`/`10 GB`, `Download quality`. `Store on SD card` shows only on a phone with a card. `Clear cache` and `Clear data` (every download) stand at the end, off while there is nothing to clear, and both ask first.
- `settings-bars-editor`: `Customize` opens the bars at their real size, in place of the app's own, under `Cancel`, `Bottom bars` and `Apply`. `Apply` is off until something changes. Drawn by `BarsEditor.kt`; nothing is stored before `Apply`.
- `editor-style`: the pictures and `Docked`/`Floating`, as in the row.
- `editor-shape`: with `Floating`, a tile each for `Width`, `Height`, `Corners`, `Lift` and `Gap`, one slider for the chosen one, a handle on the bar that does the same, and `Separate`/`Joined`.
- `editor-glass`: the tab `Effect`, which only a style with something to adjust has. With `Glass`, `Clear`/`Soft`/`Deep`, then tiles `Bend`, `Blur`, `Opacity` and `Shine` with one slider.
- `editor-blur`: the same tab for blurred bars, with `Blur made by` `Android`/`Muon`. Without Android 17 QPR2, `Android` is off and a note says why.
- `editor-behavior`: with `Floating`, `Tab labels` `All`/`Current`/`None`, the switch `Shrink on scroll`, and `Bounce`. The bars act it out: the highlight walks along the tabs, then they tuck.
- `settings-player-preview`: `Preview` in `Now Playing` opens a small player over the real backdrop, under `Cancel`, `Now Playing` and `Apply`, with tabs `Backdrop` and `Lyrics` for the same pictures as in the row. It has the playing song's cover and Muon's own lyrics; only the cover (`Album artwork`, with `Tap cover`) can be tapped. The app's bars leave while it is open, and sideways the tabs and the panel do, as for the bars. There the backdrop fills the screen instead, under the cover with the tray in front of it, which steps down while the lyrics are on the cover. Nothing is stored before `Apply`.
- `settings-about`: `Open-source licenses` opens a sheet with a line about Tauon and LRCLIB, then `Third-party notices` and one row a license. A tap opens or closes its text in place, and its state reads `Open` or `Closed`.

## How to get to it (user POV)

- Tap the `Settings` tab, then a row to open it. `Customize` in `Bottom bars` leads to the editor, and `Preview` in `Now Playing` to the player's; Back or `Cancel` returns without storing anything.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Note every switch and choice you will touch from `ui` before touching it.

- **Open.** Run `untuck`, `tap Settings --exact`. `Settings`, `Version 0.4.1-canary.<run>`, `Tauon desktop`, `Connected`. Then `tap "Bottom bars" --exact` to open a fold.
- **Read state.** Open each fold in turn. Scroll with `swipe up` and `ui` after each. Every switch and choice line ends in `checked` or `unchecked`. Record them. This is the state to put back.
- **Toggle and prove (example: the bars).** Open `Bottom bars`. With the bars on `Frosted`, run `tap Translucent --exact`. The line reads `Translucent  clickable checked`, and the bars change. Take a `shot`. Run `tap Frosted --exact` to put it back, and check `Frosted  clickable checked`.
- **Prove where it shows.** A choice must also show where it applies: the bar pictures on the bars, the leveled volume on a playing song's level. Visit that screen after the change and take a `shot`.
- **Proof.** `shot <run>/settings-before`, `shot <run>/settings-after`, and the screen where the change applies.

## Gotchas

- Never tap `Disconnect` (forgets the server, stops playback) or `Clear cache` or `Clear data` (they delete the user's songs). Map them by reading, not tapping.
- Every choice here is a saved preference. Put each one back the way you found it in the same run.
- Two choices can't be fully undone. Lowering `Cache limit` deletes the oldest cached songs at once, and turning `Synced lyrics` off deletes the lyrics it had fetched. Don't change them.
- Scroll in small steps: `swipe` moves a fifth of the screen. Rows near the top edge report clipped bounds. Scroll until a row is fully on screen before tapping it.
- `Volume leveling` shows `Checking loudness…` while it reads tags, and `Play a song to check loudness` with no song. Wait for its status before judging it.
