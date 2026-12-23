# Settings

Settings shows the version, then the server connection, playback loudness, online lyrics, storage, appearance and navigation bar options, open-source licenses, and ends with a note about Tauon's trusted-network API. It is drawn by `SettingsScreen.kt`. The stored choices are in `Appearance.kt` (appearance, bars, blur), `LibraryModel.kt` (connection), `ReplayGain.kt` (loudness), `SyncedLyrics.kt` (online lyrics) and `OfflineStore.kt` (cache limit and SD card).

## Sub-features

- `settings-version`: `Version <versionName>` under the title; matches doctor.
- `settings-connection`: `Tauon desktop` with the address and `Connected`, `Refresh library` (`<n> songs`), `Disconnect` (`Stops playback and forgets this server`).
- `settings-playback`: `Even out volume` switch with its status line. While it is on, a `Loudness` choice shows `Quiet`/`Normal`/`Loud`. With no loudness tags found, the switch can't be turned on.
- `settings-lyrics`: `Find synced lyrics online` switch, with what it sends to LRCLIB.
- `settings-storage`: `Muon uses <size>` bar (Downloads, Played-song cache, Free), `On this device`, `Played-song cache` with `Clear`, `Cache limit` `1 GB`/`2 GB`/`5 GB`/`10 GB`, `Download quality`. `Store on SD card` shows only on a phone with a card.
- `settings-appearance`: `Material You` or `Muon` palette, `Theme` (Auto, Light, Dark), `Pure black`.
- `settings-nav`: `Navigation bar` `Edge to edge`/`Floating`; with Floating, sliders `Bar width`, `Tab height`, `Corners`, `Distance from edge`, `Gap` and `Bounce`, `Bars` `Separate`/`Joined`, `Tab labels` `All`/`Current`/`None`, and switches `Slide between tabs` and `Tuck in while scrolling`.
- `settings-blur`: `Blur` switch, `Bar surface` `Liquid` (Android 17 QPR2 with `Floating` only)/`Frosted`/`Tinted`/`Solid`; with `Liquid`, `Start from` `Clear`/`Soft`/`Deep` and sliders `Bend`, `Glass blur`, `Tint` and `Shine`; `Android 17 backdrop blur` (only on Android 17 QPR2 with `Frosted`).
- `settings-backdrop`: `Now Playing backdrop` (Static, Topo, Shapes, Hills), the last Appearance row. The [Now Playing lab](./backdrop-lab.md) has the rest.
- `settings-about`: `Open-source licenses` opens a sheet with a line about Tauon and LRCLIB, then `Third-party notices` and one row a license. A tap opens or closes its text in place, and its state reads `Open` or `Closed`.

## How to get to it (user POV)

- Tap the `Settings` tab and scroll.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Note every switch and choice you will touch from `ui` before touching it.

- **Open.** Run `untuck`, `tap Settings --exact`. `Settings`, `Version 0.4.1-canary.<run>`, `Connection`, `Tauon desktop`, `Connected`.
- **Read state.** Scroll with `swipe up` and `ui` after each. Every switch and choice line ends in `checked` or `unchecked`. Record them. This is the state to put back.
- **Toggle and prove (example: Bar surface).** With Bar surface on `Frosted`, run `tap Tinted --exact`. The line reads `Tinted  clickable checked`, and the bars change. Take a `shot`. Run `tap Frosted --exact` to put it back, and check `Frosted  clickable checked`.
- **Prove where it shows.** A choice must also show where it applies: Bar surface on the bars, Loudness on a playing song's level. Visit that screen after the change and take a `shot`.
- **Proof.** `shot <run>/settings-before`, `shot <run>/settings-after`, and the screen where the change applies.

## Gotchas

- Never tap `Disconnect` (forgets the server, stops playback) or the `Clear` buttons beside On this device and Played-song cache (deletes the user's copies). Map them by reading, not tapping.
- Every choice here is a saved preference. Put each one back the way you found it in the same run.
- Two choices can't be fully undone. Lowering `Cache limit` deletes the oldest cached songs at once, and turning `Find synced lyrics online` off deletes the lyrics it had fetched. Don't change them.
- Scroll in small steps: `swipe` moves a fifth of the screen. Rows near the top edge report clipped bounds. Scroll until a row is fully on screen before tapping it.
- `Even out volume` shows `Checking loudness…` while it reads tags, and `Play a song to check loudness` with no song. Wait for its status before judging it.
