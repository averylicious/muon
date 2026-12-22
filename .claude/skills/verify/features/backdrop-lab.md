# Backdrop lab

The Backdrop lab is a sheet over Now Playing that tunes the moving backdrop while the song plays. Every change applies and saves at once. It is drawn by `BackdropLab.kt`. The backdrop itself is drawn by `LivingBackdrop.kt` (styles and motion), `ShapeField.kt` (M3E shapes) and `CoverBackdrop.kt` (cover wash), and `PlaybackBeat.kt` reads the beat from the player's audio. `Appearance.kt` stores the choices.

## Sub-features

- `lab-header`: `Backdrop lab`, `Play` or `Pause`, and `Reset`, which puts back every choice except `Theme`.
- `lab-look`: `Theme` (Auto, Light, Dark), `Style` (Static, Breathing, Topo, M3E, Shape), `Ground` (Auto, Tonal, Vibrant) and the `Opacity` slider.
- `lab-motion`: `Pause taper` and `Play ramp` sliders, and the `Beat reactive`, `Beat pulse` and `Beat speed` switches.
- `lab-pause`: `On pause` (Keep, Dim, Hide), the `Blur on pause` switch and the `Pause blur` slider.
- `lab-legibility`: `Focus zone`, `Soft line ink` and `Lower blur` switches.
- `lab-surfaces`: `Vibrant mini player` and `Glass controls` switches.
- `lab-style-only`: `Topo veil` shows only with Breathing, and `Filled` only with M3E.

## How to get to it (user POV)

- Open Now Playing, then tap the sliders icon at the top right (`Backdrop lab`).
- `Theme` and the style, as `Now Playing backdrop`, are also in Settings under Appearance.
- Close: Back, swipe the sheet down, or tap outside it.

## Driving it with phone.py

Preconditions:

- Baseline state (README); a song is in the queue.
- Record the user's choices first with two `shot`s, one before and one after `swipe up`. They are tuned by hand.

- **Open.** Run `tap Mini-player`, then `tap "Backdrop lab"`. The sheet lists `Theme`, `Style`, `Ground` and `Opacity`, with the chosen option `checked`.
- **Read the rest.** Run `swipe up`. The switches and the `On pause` choice show. To return to the top, run `back` and open the sheet again.
- **Try a style.** Note the checked style. Run `tap Breathing --exact`, which then reads `checked`. Take a `shot`, then tap the recorded style again and check it.
- **See it move.** Run `phone.py play`, close the sheet with `back`, and take two `shot`s a second apart. The lines or shapes sit in different places. Run `phone.py pause`.
- **Proof.** `shot <run>/lab-before`, `shot <run>/lab-style`, `shot <run>/lab-restored`.

## Gotchas

- Never tap `Reset`. It wipes the user's tuning with no undo.
- `swipe down` closes the sheet instead of scrolling it up.
- Don't drag sliders. `phone.py` can't put a slider back to an exact value.
- The switches have no accessible name, so `ui` lists them as `(switch with no label)`. Match each one to the text on its left by its bounds.
- Controls appear and disappear with the style. `Ground` hides for Static and Breathing, and Static hides the motion controls.
- `Lower blur` and `Glass controls` work only on Android 17 QPR2 with **Blur** on.
- With **Pure black** on in dark mode, Now Playing shows no backdrop.
