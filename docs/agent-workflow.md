# Agent workflow and starter prompts

[AGENTS.md](../AGENTS.md) is the shared instruction file; ask any client that does not load it automatically to read it. The [PR template](../.github/pull_request_template.md) records authorship, validation and test builds.

## One change through the cycle

1. **Implementation agent:** scoped change on a branch, PR, latest-head checks, then a self-review, tested commit, signed Canary artifact and manual checks on the PR.
2. **You:** download the artifact ZIP, install `app-debug.apk` over Muon Canary, and report results on the PR. Testing another PR replaces that install; Stable is separate.
3. **Merge:** under the [standing permissions](../AGENTS.md#standing-permissions) the track owner merges blocker-free PRs at their verified head unless you ask to leave one open. Ask for a subagent or a separate session when you want more than the author's self-review.
4. **GitHub Actions:** builds test APKs for every branch. A Canary for Obtainium and a Stable release each need an explicit request.

Nothing delegates or approves automatically. Parallel tasks each get their own branch and worktree.

## Implementation starter prompt

```text
Work in the Muon repository. Read AGENTS.md and run python3 tools/status.py first.

Task: <feature or bug, expected behaviour, scope limits>

Make a focused change on a dedicated branch and worktree and open a PR into
<main or gen-5-living-surfaces>, following docs/parallel-tracks.md. Add
meaningful tests and use the GitHub Actions build. Record your actual model,
tool/client, effort and role in the PR (not reported if unknown).

Give me the PR URL, successful run, signed Canary artifact, commit/version
and short manual QA steps. No ADB or device debugging. Merge under
AGENTS.md's standing permissions unless I ask to leave this PR open. No
auto-merge, release tags or Stable. If blocked, say exactly what remains
unverified.
```

## Independent review starter prompt

```text
Read AGENTS.md and review Muon PR #<number>.
My manual QA: <results, or not tested yet>.

Inspect the diff and surrounding code, regressions, test coverage and
latest-head CI. Add an "Independent review by <your model>" line to the PR, and list your
fixes separately. No device debugging.

This cycle: <review only and leave open / review and merge once blocking
findings are resolved and the final head passes>.

If merging, verify the main build and give me the
release link. Flag behaviour changes that need retesting. No Stable.
```

## Build notes

- See [CI details](ci.md). Test APKs are 14-day **Actions artifacts**, not GitHub Releases, so Obtainium does not see them. Artifact names carry the full SHA; each ZIP has `BUILD.txt` and `SHA256SUMS`.
- Branch and main builds share the Canary signing identity. If Android rejects an older APK, rerun that branch rather than uninstalling.
- Docs-only changes report a lightweight check with no APK: write "No APK generated; device QA not needed".
- Any contributor resuming work starts from [AGENTS.md](../AGENTS.md) and `python3 tools/status.py`.

## Device testing notes

Only with the user's go-ahead in the current task ([standing permissions](../AGENTS.md#standing-permissions)). Pixel 8 coordinates assume 1080 × 2400; find the wireless serial with `adb devices`.

- **The phone goes back the way you found it.** Hooks for Claude Code (`.claude/settings.json`), Codex (`.codex/hooks.json`) and Antigravity (`.agents/hooks.json`) run `tools/device_settings.py`. Before your first `adb` or `tools/phone.py` command they save the phone's settings and mute media. When you finish they pause any Muon playback you started, then restore everything and unmute. If a setting did not take, they keep you going until you fix it. Another agent still using the phone (within 30 minutes) delays the restore until it finishes.
  - Codex runs project hooks only after the user trusts them in `/hooks`, and Antigravity only in a trusted folder. Any other agent runs `python3 tools/device_settings.py save -s <serial>` first and `restore -s <serial>` last.
  - After each finished test, run `restore` yourself if you will keep working on something else.
  - Hooks read the shell command, so they do not see `adb` calls inside a script file or a Python program. For those, run `save` first and `restore` after.
  - Run `forget` only when the user says to keep a change.
- **Muon Stable is off limits.** The hooks refuse commands that open, stop or change `dev.avery.muon`, the user's daily player. Lookups such as `dumpsys package` pass. Prefix `MUON_STABLE_OK=1` only when the user asked for Stable in this conversation.
- **Play and pause with `tools/phone.py -s <serial> play|pause|next|previous`.** It reaches Muon Canary's own media session. Media key events and `cmd media_session dispatch` are refused because Android can hand them to KDE Connect, which controls the user's desktop.
- **Landscape:** `adb shell wm user-rotation lock 1` turns the phone sideways, and `restore` brings it back. Do not use `wm user-rotation free` to undo it. That switches auto-rotate on, which the user never uses.
- **Accessibility changes are proven by the UI tree, not by the user.** The user doesn't hand-test TalkBack. Show the labelled, clickable nodes with `tools/phone.py ui` and `shot`, attach them to the PR, and leave accessibility out of the user's manual checks.
- **Holding predictive Back works over ADB.** Inject the edge swipe yourself and screenshot mid-hold:

  ```sh
  python3 tools/phone.py script "input motionevent DOWN 1078 1100; input motionevent MOVE 900 1100; input motionevent MOVE 600 1100; sleep 0.8"
  adb exec-out screencap -p > held.png
  python3 tools/phone.py script "input motionevent MOVE 1070 1100; input motionevent UP 1078 1100"   # cancel; UP further in commits
  ```

  Start at x≈1078 for the right edge or x≈3 for the left. Injected swipes have even timing, so they show how the held, cancelled and committed states look. The user judges how the gesture feels.
- **Checking the mute:** `python3 tools/phone.py -s <serial> mute` mutes again and reads it back. Volume is kept per output (speaker, Bluetooth), so check before playback if a headset connects mid-test. If it does not take, ask the user.
- **Reopening Muon:** `python3 tools/phone.py -s $S launch` brings the existing task forward, as its icon does. Don't use `adb shell monkey` for it: it turns auto-rotate on.
- **Driving Muon:** `python3 tools/phone.py` launches Muon, taps controls by their label, and saves screenshots with the on-screen UI tree as evidence. The [verify skill](../.claude/skills/verify/SKILL.md) is the recipe, and its [feature map](../.claude/skills/verify/features/README.md) lists every screen's controls and the files that draw them. Any agent can follow both. Reading labels uses UiAutomator, which switches off accessibility services such as the Accessibility Menu; `restore` turns them back on.
- **Measuring:** `python3 tools/perf.py` goes through the same moments on one build after another (opening Muon, scrolling, albums, Search, the player, open lyrics, Up next) and says for each whether it got better, worse or neither. A change that is meant to make Muon faster comes with its table: old build, new build, then the old code once more from a newer run, which shows how much the phone varies by itself. Whoever wrote the change doesn't grade it. Good numbers don't show a broken picture, so compare screenshots at full size too. Don't end your turn while it runs: the hook then restores the phone, sound included.
- **Installing:** `versionCode` is the Actions run number, so an older run's APK cannot replace a newer one ([build notes](#build-notes)).
