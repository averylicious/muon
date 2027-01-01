# Connect

Connect shows one step at a time on a panel at the bottom, over a big slowly turning shape, contour lines and a wave. Sideways the panel is a low card at the left with the title over it, and the player’s card stands at the right if a song is waiting, as beside the Library; it plays and skips, but opens Now Playing only once Muon is connected. It is what Muon opens on with no server, and while it reconnects to a saved one at launch. The lines pulse while Muon is looking or reconnecting, and the shape moves to the middle and grows as playlists load. It is drawn by `ConnectScreen.kt` (the panel), `ConnectStep.kt` (which step shows) and `GroundArt.kt` (the art, which `MuonApp.kt` puts behind the whole app, and which moves on into the Library header).

## Sub-features

- `connect-allow`: `Allow local network access` with `Allow`, or `Open settings` once refused.
- `connect-looking`: `Looking for Tauon…` with `Enter address`. Exactly one server found is connected to without asking.
- `connect-found`: `On this network` lists servers, each with `Use`, then `Scan again`. Shows for two or more, or for one after `Cancel` or a failure.
- `connect-none`: `No server found` with `Scan again` and `Enter address`.
- `connect-address`: `Server address` with the keyboard up, `Connect` (disabled while empty) and `Scan again`.
- `connect-loading`: the address, `Loading playlists 3 / 4`, a progress bar and `Cancel`.
- `connect-reconnecting`: `Reconnecting…`, `Not answering yet`, `Play offline songs` when there are any, and `Use another server`.
- `connect-another`: `Another server` with `desc=Back to reconnecting`, the server list and an empty address field.

## How to get to it (user POV)

- Open Muon with no server saved.
- Open Muon while Tauon is unreachable, for `Reconnecting…`.

## Driving it with phone.py

Preconditions:

- **Use the Diagnostic app,** never Canary: reaching the first run in Canary needs Disconnect, which forgets the user's server. Muon diag installs beside it and starts with no server. Pass `--package dev.avery.muon.diagnostic`. Disconnect is fine there.
- Tauon is running on the desktop.

- **First run.** Run `launch`, then `tap Allow --exact` twice: Muon's button, then Android's. `Looking for Tauon…` shows for about ten seconds, then the Library.
- **Address.** On `Looking for Tauon…`, run `tap "Enter address"`. The title stays fully on screen above the keyboard. Run `back` twice to return to looking.
- **Reconnecting.** Close the app, write an unused address into its `connection` preferences with `run-as`, then `launch`. Without saved copies it gives up after a few seconds and looks for a server instead, so tap `Use another server` at once.
- **Motion.** Record with `adb shell screenrecord`; screenshots can't show the pulse, the growing or a jolt between steps.
- **Proof.** `shot <run>/connect-<step>` for each step. Leave out shots that show a real server address when posting them.

## Gotchas

- The app keeps the granted permission, so `connect-allow` shows once per install.
- Debug builds run slower than Canary. Judge smoothness in Canary.
