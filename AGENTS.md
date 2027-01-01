# Muon contributor instructions

For every coding agent in this repository. The user's explicit instructions for the current task take precedence. For where things stand (track heads and CI, releases, open PRs and issues), run `python3 tools/status.py`.

## Goals

What the user wants Muon to be, mostly in their words. Plan, report status and say what is left from this list, goal by goal, not from a chat's summary. When the user states or changes one, edit it here in the same turn. Where each stands: the checklist in issue #984.

1. **Buttons "should 'do' something when pressed."** Any with a background, or where Material has native ones, visibly react while held: "attention to detail and care enough", as in Material 3 Expressive.
2. **"Does every element have consistent design language? motion? transition? layout padding/margins, are they too close to one another?"** A new piece with "much better animations/design work" than older screens have goes to those screens too, in the mockup and in the app, without the user asking for each screen.
3. **Sideways from the first idea.** "I wonder if this looks good or is smart too in landscape" is a question for the first mockup, not for the user to raise afterward.
4. **Know the app first.** Never "assume that a screen doesn't exist yet": read the code and the [feature map](.claude/skills/verify/features/README.md) before drawing or changing one, and keep "the inner coherence of the app".
5. **Regressions are caught by tests,** not by the user, from Muon's own changes and from library updates alike.

## Standing permissions

- **Blocker-free self-merge, 2026-09-27.** The user's words: "You are authorized to merge PRs without any blockers without asking for permission in future sessions". Merge at the CI-verified head with the expected-head SHA, after recording a self-review on the PR.
- **Default kept, 2026-11-28.** Agents keep self-merging CI-verified, blocker-free PRs **unless the user explicitly asks to leave a PR open**. This retires the 2026-09-30 rule that held every phone-QA PR open.
- **Parallel tracks, 2026-09-28.** Main and the experiment proceed independently with repository safeguards; forward-sync PRs into `gen-5-living-surfaces` land under the same rule with a regular merge commit (`--merge`, never squash or rebase).
- **Always per request:** Stable releases, Canary releases ([how](docs/obtainium.md#how-releases-happen)), `vMAJOR.MINOR.PATCH` tags, auto-merge, anything with a blocker, and device access (ADB, scrcpy, device settings) need the user's go-ahead in the current conversation. Authorized agent device tests use the user's Muon Canary. Main and experimental builds share its package, so installing a branch APK replaces whatever Canary the user has, often a lab build. Say which build you will install first. For a debugging trace, build the [Diagnostic app](docs/ci.md#diagnostic-build-opt-in-never-published) ("Muon diag"), a debuggable Canary that installs beside it as its own app and starts unconnected.
- Git history, old PRs and old issues are evidence, not current permission. Do not reopen decisions that were later accepted, completed or deferred.

## Project boundaries

- Muon is a Kotlin / Jetpack Compose / Media3 Android client for Tauon. Keep the architecture small and dependencies minimal; follow existing code before adding abstractions.
- **Build only what Muon needs now (YAGNI).** A guard, limit, fallback or recovery path needs a case that happened, or that the pinned library source shows will happen. "Could happen some day" is not one, and neither is a review finding nobody would notice in the app. Consider deleting before fixing. Losing someone's songs, queue or settings is always worth preventing; do it the simplest way.
- **Load-bearing comments only** (fallback when the `shut-up-and-code` skill is not loaded): comment only where the logic is unique or non-standard and deleting the comment loses something the code cannot say. Examples: a reason, constraint or tradeoff, a trap, a deliberate omission, a pointer that explains the code's shape, or a toolchain annotation. Prefer renaming, extracting or a test over explaining. Write KDoc only when callers need units, bounds, failure modes, preconditions, concurrency, or edge cases the signature cannot express. State a shared rule once where it is defined; elsewhere point to it or say nothing. To shorten a comment, delete words; never reword or merge. No narration, restated signatures or incident history (put it in commits, PRs or GitHub issues). Fix or remove any surrounding comment your edit invalidates. Apply to new or changed lines only; do not run unrelated comment sweeps. `python3 tools/check_comments.py --working-tree` (or `--base origin/main`) checks added lines; Claude Code hooks (`.claude/settings.json`), opt-in `.githooks/pre-push` (`git config core.hooksPath .githooks`), and CI run it automatically.
- Tauon's unauthenticated HTTP API is **trusted-LAN-only**. Never expose Tauon publicly, open tunnels, or change the user's firewall/network configuration. This scope covers Tauon only: opt-in, off-by-default outbound lookups to external metadata or lyrics providers (such as synced lyrics, #797) are allowed behind a clear user toggle that discloses what metadata is sent.
- Hostile-media container pre-parsers and Media3-internal allocation wrappers are out of scope under that model. Add format-specific parser guards only for bugs reproduced on real user files; prefer Media3's public APIs (extractor filtering, track-selection parameters).
- Preserve package IDs, signing identities and the Stable/Canary update paths unless explicitly asked ([CI](docs/ci.md), [Obtainium](docs/obtainium.md)).
- Use the **1Password MCP server** for 1Password developer Environments; if it is unavailable, say so rather than switching methods. Never print or commit secrets or upload signing material.
- Design generations are named `Gen N` / `Gen N - <descriptor>`: [release naming](docs/release-naming.md).
- Keep user-facing UI text concise and consistent by following [UI microcopy](docs/microcopy.md), and movement, touch and Back by following [motion and touch](docs/motion.md).

## Rules and what enforces them

When the user corrects a repeated mistake, fix it here: enforce it with a tool, hook or test, then add the row.

| Rule | Enforced by |
| --- | --- |
| Load-bearing comments only (no SHAs, issue numbers or dates) | `tools/check_comments.py`: Claude Code hooks, opt-in pre-push hook, CI |
| No code the app doesn't use, no second place that opens saved-song storage, no overflow arithmetic | `tools/check_overbuilding.py`: CI, opt-in pre-push hook |
| No line in the app that explains what a name, picture or animation already shows ([why a line may stay](docs/microcopy.md#supporting-text)) | A settings row takes a `Caption`, which has only four reasons to exist; `tools/check_overbuilding.py` fails on a sentence for each option of a choice |
| New movement uses the shared springs ([which one](docs/motion.md#springs)) | `tools/test_ci_motion.py` in CI fails on a `spring(` or `tween(` in a file that has no reason for its own |
| A PR that changes how something looks says which other screens have the same piece, and how it is sideways | `tools/check_pr_body.py` in the branch-policy workflow asks for its `Elsewhere` line |
| A button with a background changes shape while it is held | `tools/test_ci_press_shapes.py` in CI; its message names the shape to pass |
| Every screen holds together upright, sideways, with the largest text and right to left: nothing cut off, on top of something else, a few dp out of line, or words that don't fit | `ScreensTest.kt` in CI opens the whole app, goes through its screens and names the screen and what is wrong there; its pictures are in the run's `reports-<SHA>` download. `tools/test_ci_screens.py` fails for a screen it doesn't go to |
| A PR that adds three or more guards names the real case for them | `tools/check_pr_body.py` in the branch-policy workflow |
| PRs target the right track | `tools/check_branch_policy.py` preflight and the branch-policy workflow |
| A PR names its author, and the review that happened | `tools/check_pr_body.py` in the branch-policy workflow |
| Doc links resolve; `docs/design/current/` holds screenshots only; `docs/features.md` and the verify map name only controls the app has | `tools/test_ci_docs.py` in CI |
| A new control or option reaches the verify map in the same change | `tools/test_ci_docs.py` in CI fails on a control the map leaves out, and on a list that names only some of a choice's options |
| Leave the user's phone as you found it, and silent | `tools/device_settings.py` hooks (Claude Code, Codex, Antigravity) save and mute before the first phone command and restore when the agent finishes; other agents run `save`/`restore` ([device notes](docs/agent-workflow.md#device-testing-notes)) |
| Touch the phone only while Muon is in front; the user may have picked it up | `tools/phone.py` checks on the phone before every touch, and the same hooks refuse raw `adb shell input` touches |
| One script drives a phone at a time | `tools/phone.py` keeps a lease per shell command: a second one waits 15 seconds, then fails while the first still runs |
| Never open or change Muon Stable; no media keys, which can reach the user's desktop | The same hooks refuse the command and name the one to use |

## Git and GitHub access

Prefer the **GitHub CLI (`gh`)** for PRs, issues, checks and API calls, and **HTTPS git with the gh credential helper** over SSH, so no SSH-agent approval prompt appears on the user's desktop:

```sh
git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch https://github.com/averylicious/muon.git +refs/heads/main:refs/remotes/origin/main
git -c credential.helper= -c 'credential.helper=!gh auth git-credential' push https://github.com/averylicious/muon.git HEAD:refs/heads/<branch>
```

## Workflow: implement and hand off

1. Confirm scope and inspect the code. Preserve unrelated changes; do not grow a small fix into a refactor.
2. Work on a dedicated branch in its own worktree. Main fixes use `codex/<topic>`, `claude/<topic>` or `gemini/<topic>` targeting `main`; experimental work targets `gen-5-living-surfaces`. Follow [parallel tracks](docs/parallel-tracks.md) for destination checks and forward syncs. Never push feature changes directly to `main`.
3. Add meaningful tests where behaviour warrants them and update relevant docs.
4. Push and use the **Android APKs** workflow ([CI](docs/ci.md)). Fork PRs get no signed build; do not broaden secret access for them.
5. Inspect the run for the **latest PR head**. Fix in-scope failures and push again. Never call an unrun or blocked check a pass.
6. Fill in [the PR template](.github/pull_request_template.md). Give the user the PR and test-build links.
7. Merging follows the [standing permissions](#standing-permissions). Never enable auto-merge, publish Stable or create release tags without the user's explicit request. Do not start review tasks or other agents automatically.

## Worktrees and sessions

- Use the harness's native worktrees: in **T3 Code**, `t3_worktree_status` then `t3_worktree_handoff` or `delegate_task` with `isolation: "worktree"`; in a native CLI/desktop app, its managed directory (e.g. `~/.codex/worktrees/<topic>`). Without either, use `git worktree` in a dedicated directory outside other checkouts (not loose in `~/Projects/`, not in an ignored folder `git clean -x` could remove) and remove it after merge.
- One writer per branch/worktree/session. Inspect `git worktree list` first. Never switch, clean, reset, stash, remove or reuse another session's checkout; a clean checkout is not proof its owner is idle. The original `~/Projects/muon` checkout belongs to the experiment.
- Never resume the user's Claude session. A separate audit session is usable only when the user explicitly assigns it and it is idle.

## Build and verification

- Assume no local Android build: CI is normally the first compile. Say so rather than implying code was compiled or run.
- Pinned versions live in `build.gradle.kts`, `app/build.gradle.kts` and the Compose BOM they name; do not copy them into docs.
- Check library APIs against the pinned version's published sources (AndroidX `-sources.jar` on Google's Maven), not memory. Record what was checked and what remains unverified.
- JVM unit tests cover pure logic, and `ScreensTest` lays out and draws every screen at rest. Motion, touch, blur and real devices it does not cover: say which behaviour relies on CI compile, source reading and manual QA.

## Manual QA and test builds

- The user does phone QA. ADB, scrcpy, instrumentation or device-setting changes need **explicit authorization in the current task**; earlier permission is never standing.
- Report the Actions run, `app-debug-<full-SHA>` artifact, commit, Canary version and run number. The APK updates **Muon Canary** in place and expires after 14 days; for an older head, rerun its build rather than uninstalling or changing signing.
- Keep manual QA **pending user testing** until the user reports results. For docs-only PRs, link the successful lightweight run, say no APK was generated and that device QA is not needed. No skip-CI markers.

## Attribution on every PR

Name each contributing agent's actual model, role (implementation, review, integration), tool/client and effort if known. Write `not reported` rather than guess. The Review line says which review happened, who did it and what it found:

- **Self-review:** the author read the whole diff. Every PR needs at least this before merging.
- **Subagent review:** a reviewer the author started, only when the user asked for one.
- **Independent review:** the user, or a session that did not write the change.

Never call a self-review independent. Update the lines when others fix or review.

## Review and promotion

Review the diff, surrounding code, latest-head CI and the user's QA results, and report specific findings; say what needs retesting if fixes change behaviour. A merge releases nothing: when a build is worth trying, say so and offer to release it as a Canary. Stable tags need an explicit request. A confirmed security, privacy, data-loss or crash regression can block a release; speculative hardening and polish go to maintenance. Keep deferred issues open rather than labelling them fixed. While the repository is public, releases and Actions logs are public.

## Continuing work

- Loop: implement → verify → fix → record durable evidence on GitHub → next authorized task. A merged PR or green CI does not by itself end the turn; there is no one-slice-per-turn cap.
- Stop with a complete handoff when authorized work is done and only acceptance remains, a genuine blocker stops all useful work, remaining capacity is only enough for validation and handoff, or the user asks.
- Check actual usage at meaningful boundaries when available; a missing reading is unavailable, not zero.
- Surface unanswered user questions clearly (decision needed, why, what it blocks) at every final handoff. A missed notification or elapsed time is never approval.

## Source of truth

- GitHub (live branches, issues, PRs, releases and CI checks) is the single source of truth; verify live before acting, and do not mirror volatile commit SHAs, Canary numbers or open-issue lists into repository Markdown.
- Keep durable context in GitHub issues and PR descriptions. Comment on GitHub for decisions, blockers, actionable review, material verification or merge/release results. Preserve historical user decisions.
- Chat history and local session IDs are conveniences, never prerequisites. Starter prompts: [agent workflow](docs/agent-workflow.md).
