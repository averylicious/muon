# Settings

Settings shows the version, then the server connection, playback loudness, online lyrics, storage, appearance and navigation bar options, and ends with a note about Tauon's trusted-network API. It is drawn by `SettingsScreen.kt`. The stored choices are in `Appearance.kt` (appearance, bars, blur), `LibraryModel.kt` (connection), `ReplayGain.kt` and `PlaybackModePreferences.kt`.

## Sub-features

- `settings-version`: `Version <versionName>` under the title; matches doctor.
- `settings-connection`: `Tauon desktop` with the address and `Connected`, `Refresh library` (`<n> songs`), `Disconnect` (`Stops playback and forgets this server`).
- `settings-playback`: `Even out volume` switch with its status line, `Loudness` choice `Quiet`/`Normal`/`Loud`.
- `settings-lyrics`: `Find synced lyrics online` switch, with what it sends to LRCLIB.
- `settings-storage`: `Muon uses <size>` bar (Downloads, Played-song cache, Free), `On this device`, `Played-song cache` with `Clear`, `Cache limit` `1 GB`/`2 GB`/`5 GB`/`10 GB`, `Download quality`.
- `settings-appearance`: `Material You` or `Muon` palette, `Pure black`. Light and dark follow the system.
- `settings-nav`: `Navigation bar` `Edge to edge`/`Floating`; with Floating, `Bar width` and `Tab height` sliders and `Tuck in while scrolling`.
- `settings-blur`: `Blur` switch, `Bar surface` `Frosted`/`Tinted`/`Solid`, `Android 17 backdrop blur` (only where offered).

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
- Scroll in small steps: `swipe` moves a fifth of the screen. Rows near the top edge report clipped bounds. Scroll until a row is fully on screen before tapping it.
- `Even out volume` shows `Checking loudness…` while it reads tags. Wait for its status before judging it.
- A lab build adds rows, for example `Theme` with `Auto`/`Light`/`Dark`, and `Now Playing backdrop` with `Static`/`Breathing`/`Topo`/`M3E`/`Shape`. They aren't on `main`. Doctor's version tells you which build you have.
