# Now Playing lab

The Now Playing lab is a sheet over Now Playing that tunes the moving backdrop while the song plays. Every change applies and saves at once. It is drawn by `BackdropLab.kt`. The backdrop itself is drawn by `LivingBackdrop.kt` (styles and motion), `ShapeField.kt` (how the drifting shapes bump) and `CoverBackdrop.kt` (cover wash), and `PlaybackBeat.kt` reads the beat from the player's audio, where `DrumEar.kt` tells drums from other notes. `Appearance.kt` stores the choices.

## Sub-features

- `lab-pages`: `Tune` switches between `Layout` (the page it opens on), `Lyrics` and `Backdrop`.
- `lab-song-list`: `Song list` `Today`/`Room`/`Ribbon`/`Blend`, on the Layout page. It changes the joined song rows in the Library and on artist and playlist pages, so close Now Playing to see it.
- `lab-layout`: `Layout` `Today`/`New`; with `New`, `Lyrics while closed` `Bottom`/`Tap cover`/`Cover`/`Off`, `Under open lyrics` and `Under Up next` `Volume`/`No volume`/`Full screen`, and the `Swipe to play next` switch.
- `lab-lyrics`: with `New`. `On the cover`: sliders `Active size`, `Inactive size`, `Inactive opacity`, `Inactive blur`, `Gap at the bottom` and `Shadow`, then `Cover lines` and `While swiping the cover` `Fade away`/`Stay`. `Open lyrics`: `Look` `Blur`/`Old spotlight`/`Sing`/`Spotlight`/`Roller`, sliders `Open active size`, `Open inactive size`, `Open inactive opacity` and `Open inactive blur`, then `Lines kept clear each side`.
- `lab-header`: `Now Playing lab`, `Play` or `Pause`, and `Reset`, which puts back the page on show, except `Theme`.
- `lab-look`: `Theme` (Auto, Light, Dark), `Style` (Album blur, Map lines, Shapes, Hills), `Ground` (Auto, Tonal, Vibrant) and the `Opacity` slider.
- `lab-motion`: `Pause taper` and `Play ramp` sliders, and the `Beat reactive`, `Beat pulse`, `Tell drums apart` and `Beat speed` switches. `Tell drums apart` makes kicks and snares count for more than bass, voices and synths.
- `lab-pause`: `On pause` (Keep, Dim, Hide), the `Blur on pause` switch and the `Pause blur` slider.
- `lab-legibility`: `Focus zone`, `Soft line ink` and `Lower blur` switches.
- `lab-surfaces`: `Vibrant mini player` and `Glass controls` switches.
- `lab-hills`: with Hills, `Hill` (None, Cover, Corner, Two) is where the big shape stands, then `Light on high ground` and `Map crosses`. With `Beat pulse` on, also `Kicks` (`Ripple out`, `Swell`), `Snares and hats` and `Kick strength`. Beside `Beat reactive`, a bar shows how loud the song is, then a dot each for kicks and for snares and hats. Drawn by `HillBackdrop.kt`; Android 13 and up.
- `lab-shape`: with Shapes, `Shape` (Filled, Outline, Big, Tide). Filled and Outline drift and bump. Big is one giant shape at the top right. Tide adds two slow swells behind the playback buttons.

## How to get to it (user POV)

- Open Now Playing, then tap the sliders icon at the top right (`Now Playing lab`).
- The theme is also first in Settings; the style, and `Lyrics while closed` as `Lyrics on the player`, are there under `Now Playing`.
- Close: Back, swipe the sheet down, or tap outside it.

## Driving it with phone.py

Preconditions:

- Baseline state (README); a song is in the queue.
- Record the user's choices first with two `shot`s, one before and one after `swipe up`. They are tuned by hand.

- **Open.** Run `tap "Mini player"`, then `tap "Now Playing lab"`. It opens on `Layout`; run `tap Backdrop --exact`. The sheet lists `Theme`, `Style`, `Ground` and `Opacity`, with the chosen option `checked`.
- **Read the rest.** Run `swipe up`. The switches and the `On pause` choice show. To return to the top, run `back` and open the sheet again.
- **Try a style.** Note the checked style. Run `tap "Album blur"`, which then reads `checked`. Take a `shot`, then tap the recorded style again and check it.
- **See it move.** Run `phone.py play`, close the sheet with `back`, and take two `shot`s a second apart. The lines or shapes sit in different places. Run `phone.py pause`.
- **Proof.** `shot <run>/lab-before`, `shot <run>/lab-style`, `shot <run>/lab-restored`.

## Gotchas

- Never tap `Reset`. It wipes the user's tuning with no undo.
- `swipe down` closes the sheet instead of scrolling it up.
- With Hills, the `Hill` choice sits just below the sheet's edge, and `--scroll` jumps past it. Run `script 'input swipe 540 2150 540 1850 400'` first.
- Before you compare a song, check its title. `phone.py previous` restarts a song only after its first three seconds, and otherwise goes to the song before.
- Don't drag sliders. `phone.py` can't put a slider back to an exact value.
- Controls appear and disappear with the style. Album blur hides everything but the header, `Theme`, `Style` and the two surface switches. Big and Tide hide `Focus zone` and `Soft line ink`, Hills hides `Focus zone`, and Tide also hides `Lower blur`.
- `Lower blur` and `Glass controls` work only on Android 17 QPR2 with **Blur** on.
- With **Pure black** on in dark mode, Now Playing shows no backdrop.
