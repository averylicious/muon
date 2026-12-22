# Agent workflow and starter prompts

[AGENTS.md](../AGENTS.md) is the shared instruction file; ask any client that does not load it automatically to read it. The [PR template](../.github/pull_request_template.md) records authorship, validation and test builds.

## One change through the cycle

1. **Implementation agent:** scoped change on a branch, PR, latest-head checks, then attribution, tested commit, signed Canary artifact and manual checks on the PR.
2. **You:** download the artifact ZIP, install `app-debug.apk` over Muon Canary, and report results on the PR. Testing another PR replaces that install; Stable is separate.
3. **Merge:** under the [standing permissions](../AGENTS.md#standing-permissions) the track owner merges blocker-free PRs at their verified head unless you ask to leave one open. Astra reviews when you request it.
4. **GitHub Actions:** a successful APK-producing `main` build publishes the next Canary prerelease for Obtainium. Stable is a separate explicit request.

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

## Astra review starter prompt

```text
Read AGENTS.md and review Muon PR #<number>.
My manual QA: <results, or not tested yet>.

Inspect the diff and surrounding code, regressions, test coverage and
latest-head CI. Update attribution, separating your fixes from review. No
device debugging.

This cycle: <review only and leave open / review and merge once blocking
findings are resolved and the final head passes>.

If merging, verify the main build and Canary publication and give me the
release link. Flag behaviour changes that need retesting. No Stable.
```

## Build notes

- See [CI details](ci.md). Test APKs are 14-day **Actions artifacts**, not GitHub Releases, so Obtainium does not see them. Artifact names carry the full SHA; each ZIP has `BUILD.txt` and `SHA256SUMS`.
- Branch and main builds share the Canary signing identity. If Android rejects an older APK, rerun that branch rather than uninstalling.
- Docs-only changes report a lightweight check with no APK: write "No APK generated; device QA not needed".
- Any contributor resuming work starts from [AGENTS.md](../AGENTS.md) and `python3 tools/status.py`.

## Device testing notes

Only with the user's go-ahead in the current task ([standing permissions](../AGENTS.md#standing-permissions)). Pixel 8 coordinates assume 1080 × 2400; find the wireless serial with `adb devices`.

- **Put the phone back the way you found it.** Run `python3 tools/device_settings.py save -s <serial>` before your first change and `restore -s <serial>` when you finish. It covers rotation, the Accessibility Menu and its two-finger shortcut, font and animation scale, dark mode, display size and speaker volume. Hooks for Claude Code (`.claude/settings.json`), Codex (`.codex/hooks.json`) and Antigravity (`.agents/hooks.json`) save the baseline before the first `adb` command and keep the agent going until the phone matches it. Codex runs project hooks only after the user trusts them in `/hooks`, and Antigravity only in a trusted folder; any other agent runs both steps itself. One baseline per phone is shared by every agent, so `save` never overwrites the state from before the first agent started. Run `forget` only when the user says to keep a change.
- **Landscape:** `adb shell wm user-rotation lock 1` turns the phone sideways, and `restore` brings it back. `wm user-rotation free` is not an undo: it switches auto-rotate on, which the user never uses.
- **Accessibility changes are proven by the UI tree, not by the user.** The user doesn't hand-test TalkBack. Show the labelled, clickable nodes with `tools/phone.py ui` and `shot`, attach them to the PR, and leave accessibility out of the user's manual checks.
- **Holding predictive Back works over ADB.** Inject the edge swipe yourself and screenshot mid-hold:

  ```sh
  adb shell "input motionevent DOWN 1078 1100; input motionevent MOVE 900 1100; input motionevent MOVE 600 1100; sleep 0.8"
  adb exec-out screencap -p > held.png
  adb shell "input motionevent MOVE 1070 1100; input motionevent UP 1078 1100"   # cancel; UP further in commits
  ```

  Start at x≈1078 for the right edge or x≈3 for the left. Injected swipes have perfectly even timing, so they check how the held, cancelled and committed states look; the user still judges feel.
- **Muting media:** `adb shell cmd audio set-volume 3 0` works. `cmd media_session volume --stream 3 --set N` and volume key events report success but leave the Pixel's media volume unchanged. Volume is kept per output (speaker, Bluetooth), so a headset can still play. Check before any playback, and read back after changing it:

  ```sh
  adb shell dumpsys audio | grep -A6 'STREAM_MUSIC:'   # expect "Muted: true" and "(speaker): 0"
  ```

  If it still isn't muted, ask the user. `restore` puts the speaker volume back; if it reports the volume still differs, use Muon's own Now Playing volume slider.
- **Reopening Muon:** `adb shell monkey -p <package> -c android.intent.category.LAUNCHER 1` brings the existing task forward. `am start -n …/MainActivity` stacks a second MainActivity with its own state.
- **Driving Muon:** `python3 tools/phone.py` launches Muon, taps controls by their label, and saves screenshots with the on-screen UI tree as evidence. The [verify skill](../.claude/skills/verify/SKILL.md) is the recipe, and its [feature map](../.claude/skills/verify/features/README.md) lists every screen's controls and the files that draw them. Any agent can follow both. Reading labels uses UiAutomator, which switches off accessibility services such as the Accessibility Menu; `restore` turns them back on.
- **Installing:** `versionCode` is the Actions run number, so an older run's APK cannot replace a newer one ([build notes](#build-notes)).
