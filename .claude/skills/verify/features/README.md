# Muon verification map

This map lists what a user can see and do in Muon, and how to drive it on a phone with `tools/phone.py`. Read this index, then the feature file for the screen you are proving. Each file also names the Compose files that draw the screen. Look a control up here before you read the source for it.

## Baseline preconditions

- The user authorized phone access in this task, and `python3 tools/phone.py -s $S doctor` exits 0.
- Muon Canary is connected to Tauon: the Library shows its four view buttons. `Streaming from Tauon on your desktop` also shows, but only with the list scrolled to the top.
- The library has songs, albums, artists and playlists. Labels below come from the user's library (Vicetone, Collide). Substitute what `ui` shows on the day.
- Media is muted before any step that can start playback. Your first phone command does it.

## Driving conventions

- Start from the Library tab, `Songs` view, scrolled to the top, Now Playing closed.
- Tabs are `Library`, `Search`, `Settings`. After scrolling, the floating bar may tuck them away. Run `untuck` before tapping a tab.
- Tap by label. Song rows are matched by title, since their description is `title, artists, album, m:ss`.
- `checked`/`unchecked` on a `ui` line is the state of the switch, chip or segmented button that label belongs to.
- Back (`phone.py back`) closes the keyboard, then sheets, pages and the player.
- Landscape: run `adb shell wm user-rotation lock 1`. The tabs move to a rail on the left, and the mini player becomes a panel on the right (`PlayerPanel.kt`, `WindowLayout.kt`). `restore` turns the phone back.

## Proof and skip reporting

- Shot before and after each action under one run directory (see SKILL.md Evidence).
- Name the feature ID and entry point you used with each shot.
- A step that changes user data says so in its feature file. Undo it through the app and record the undo.
- If a precondition is missing (no lyrics for the playing song, Tauon unreachable), report the step as not verified and why. Do not prove it through a different entry point.

## Feature entry contract

Each feature file has an H1, one paragraph on what the user sees (ending with the files that draw it), then four H2s in order: `Sub-features`, `How to get to it (user POV)`, `Driving it with phone.py`, `Gotchas`. Drive steps pair the user action, the exact command and the observable result.

## Features

- [Library](./library.md): the four views, order menu, artist/album/playlist pages, floating page toolbar and song menu.
- [Search](./search.md): recent searches, browse shelves, typed search and results.
- [Now Playing](./now-playing.md): mini player, the player, Lyrics, Up next and playback controls.
- [On this device](./on-this-device.md): saved and cached copies with search, filter, order, Play and Shuffle.
- [Settings](./settings.md): connection, playback, lyrics, storage, appearance and navigation bar options.

## Not mapped yet

- **Connect and Reconnecting…** (`ConnectScreen.kt`): reaching it needs Disconnect, which forgets the user's server, or a Tauon outage. Map it when the user sets one up.
- **Dialogs that need a fault:** `Loudness tags missing` (`MuonApp.kt`) and `Playback error details` (`NowPlayingScreen.kt`).
- **Lab-only rows:** a lab build may show extra Settings rows and a `Backdrop lab` button in Now Playing. Map them on the lab branch, not here.
