---
name: verify
description: Drive Muon (the Android Tauon client) on the user's real phone over adb, the way a user taps through it, and capture screenshots plus the on-screen UI tree as proof. Use to prove a Muon change works on a device, to reproduce a UI bug, or to find which screen and Compose file draws a control. Needs the user's go-ahead for the phone in the current task.
---

# Verify Muon on a phone

Muon is an app on an Android phone that streams from Tauon on the user's desktop. There is no emulator, local build or test server here. CI builds the APK. You drive the copy installed on the user's Pixel 8 with `tools/phone.py`, which finds controls by their visible text or content description.

**Before anything:** the user must have authorized phone access in the current task (AGENTS.md). Earlier permission does not carry over. Never touch a phone the user didn't name.

## Feature map

[`features/README.md`](features/README.md) indexes every mapped screen: what is on it, how to reach it, the labels to tap, and its traps. Read it before driving, and drive every entry point a feature file lists when you claim that feature works.

## Launch

```sh
python3 tools/phone.py devices                       # serial and model of each connected phone
S=<Pixel 8 serial>                                   # the wireless serial changes between sessions
python3 tools/phone.py -s $S doctor
python3 tools/phone.py -s $S launch                  # saves the settings baseline, wakes, opens Muon Canary
python3 tools/phone.py -s $S wait Playlists --exact --timeout 20
```

`launch` prints `ready: dev.avery.muon.canary has focus`. The wait line finds the Library's view buttons, which show only when the library loaded from Tauon. If Muon reopened on another tab, run `untuck` and tap `Library` first. A **Reconnecting…** screen, or a Library that reads `Offline · <n> songs on this phone`, means the desktop is unreachable. Report that and stop.

**Testing a specific build:** the APK comes from the PR's Android APKs run (artifact `app-debug-<full SHA>`). Installing replaces whatever Canary the user is running, often a lab build, so ask first:

```sh
gh run download <run id> -R averylicious/muon -n app-debug-<full SHA> -D <scratch dir>
adb -s $S install -r <scratch dir>/app-debug.apk
python3 tools/phone.py -s $S launch                  # the first launch puts Muon's profile in place
sleep 8                                             # compiling before the profile is there does nothing
adb -s $S shell cmd package compile -m speed-profile -f dev.avery.muon.canary
adb -s $S shell dumpsys package dexopt | grep -A2 '\[dev.avery.muon.canary\]'   # must say speed-profile
```

**Compile before you judge or measure smoothness.** A fresh install runs uncompiled until Android compiles it, usually overnight on a charger. On the Pixel 8, the frame that builds the Library took about 150 ms uncompiled and 30 ms compiled. Compiling doesn't stop Muon. `Success` from the compile command is not proof: it also prints that when it compiled nothing. If the status is still `verify`, wait and compile again.

`versionCode` is the run number, so an older run cannot replace a newer install. Rerun that branch's build instead of uninstalling. Doctor's `versionName` (`0.4.1-canary.<run>`) tells you which build you are driving. Stable (`dev.avery.muon`) is the user's daily player, and the hooks refuse commands that open or change it. When the user asks for Stable in this conversation, put `MUON_STABLE_OK=1` in front and pass `--package dev.avery.muon`. For a debugging trace, drive the [Diagnostic app](../../../docs/ci.md#diagnostic-build-opt-in-never-published) ("Muon diag") with `--package dev.avery.muon.diagnostic`. It installs beside Canary and must be connected to Tauon first.

## Doctor

`python3 tools/phone.py -s $S doctor` is read-only. It prints the phone, the installed Canary version, whether Muon is running and focused, media mute and volume with the output route, the accessibility services, and whether a settings baseline is saved. It exits 1 with a `PROBLEM:` line when the app is missing or the screen is off or locked. Run it first, and again whenever a tap lands somewhere unexpected.

## Drive

```sh
python3 tools/phone.py -s $S ui [--grep TEXT]        # one line per labelled node: label, state, bounds
python3 tools/phone.py -s $S tap "Albums"            # exact text or description first, then substring
python3 tools/phone.py -s $S tap "Play" --exact --nth 1
python3 tools/phone.py -s $S tap "Collide" --hold    # long-press, e.g. a song for its menu
python3 tools/phone.py -s $S tap "Collide" --scroll 8  # scroll down until it shows, then tap
python3 tools/phone.py -s $S type "sun burns"        # into the focused field
python3 tools/phone.py -s $S wait "Next up" [--gone] [--timeout 10]
python3 tools/phone.py -s $S swipe up|down|left|right
python3 tools/phone.py -s $S back
python3 tools/phone.py -s $S untuck                  # brings back tabs a scroll tucked away
python3 tools/phone.py -s $S play|pause|next|previous  # Muon's own session; play needs media muted
python3 tools/phone.py -s $S mute                    # mute again and read it back
```

- `ui` lines read `[i] text | desc=description  flags  @left,top-right,bottom`. Flags: `clickable`, `checked`/`unchecked` (switches, segmented buttons and chips), `selected`, `scrollable`, `disabled`. A line that reads `(switch with no label)` is a switch TalkBack can't name. Match it to the text beside it by its bounds, and report it as an accessibility bug. Song rows are one description: `title, artists, album, m:ss`.
- Prefer labels from the feature map. Coordinates are a last resort, and the only one needed today is inside `untuck`.
- `tap` fails with the list of labels on screen when nothing matches. Read it rather than retrying.
- Every `ui`, `tap`, `wait` and `shot` runs UiAutomator, which switches the Accessibility Menu off. `restore` turns it back on, and the Stop hook runs it when you finish.
- **Sound:** your first phone command mutes media, and `restore` unmutes it. Never unmute yourself. Play and pause with `phone.py play` and `pause`, or tap Muon's button. Media key events are refused because KDE Connect can pass them to the user's desktop.
- **Rotation, dark mode, font size:** change them with `adb shell settings put …` only when the feature under test needs it. `restore` reverts them.
- Predictive Back mid-hold, and other gestures `input` can't express as a tap, use the raw `input motionevent` recipe in [agent workflow](../../../docs/agent-workflow.md#device-testing-notes).

## Evidence

```sh
python3 tools/phone.py -s $S shot <run>/<step>       # writes <step>.png and <step>.ui.txt
```

Evidence lives in `~/.local/state/muon/verify/` (override with `MUON_VERIFY_DIR`), outside the repository, and nothing in cleanup deletes it. Name the run `<yyyymmdd-hhmm>-<feature id>` and steps in order (`01-before`, `02-after-tap`).

Proof standards:

- Drive the user's path: tabs, rows, buttons and gestures. No ADB intents into internal screens or settings writes that stand in for a tap.
- Capture before and after: a `shot` of the state you start from, the action, and a `shot` of the result. The `.ui.txt` shows state (`checked`, the order label, counts) that a screenshot only implies.
- Prove persistence from a second view: leave the screen and come back, or check where the change shows up elsewhere. A Settings choice shows in the UI it changes, and a queue action shows in Up next.
- Playback claims need the position to move. Take two `ui` reads of Now Playing's time a few seconds apart, with the phone muted.
- How it looks and feels (motion, blur, haptics) is the user's call. Attach the screenshots and say what still needs their eyes.
- Put the proof on the PR: what you drove, the build (`versionName`), and the screenshots that show it.

## Cleanup

```sh
python3 tools/phone.py -s $S back                    # leave Muon where the user had it, usually the Library tab
python3 tools/phone.py -s $S restore                 # rotation, Accessibility Menu, volume, mute, dark mode…
```

`restore` reports anything it couldn't put back. Fix that before you stop. Don't force-stop or uninstall Muon, because its queue belongs to the user. Undo what you changed in the app (a reordered queue, a Settings choice, a saved copy you made) through the app itself. Evidence stays.

## Isolation

The user's own phone, server and library are the only copy. You can't start a second one or use a disposable data directory. So:

- Drive only while the user expects you to. If doctor shows another app focused, launching Muon covers it. Say so first.
- Read-only journeys need no undo. Anything that changes the user's data needs an undo plan before you start, and the feature files say which steps change data.
- Never tap **Disconnect** in Settings. It forgets the server and stops playback. Never **Clear** downloads or the played-song cache.
- Muon's recent searches, Jump back in, play modes and queue belong to the user. The feature files say which steps change them.
