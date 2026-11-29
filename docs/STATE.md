# Muon current state

Updated 2026-11-30. Coordinator and resume entry point. GitHub is authoritative for heads, checks and merge state; verify live before acting. [Issue state](issues/README.md) · [Release plan](release-plan.md) · [Parallel tracks](parallel-tracks.md).

## Where things are

- **Stable `v0.3.1`** (in release preparation on `main`): retires the opt-in `PartitionV1` storage backend and *Saved-song storage* setup UI (#836, #839), returning Muon to standard Media3 `SimpleCache`. Previous Stable: [v0.3.0](https://github.com/averylicious/muon/releases/tag/v0.3.0) (`89b933a7`, #801).
- **`main`** is preparing `0.3.1` on top of `d8326577` (#839; published Canary [0.3.1-canary.1850](https://github.com/averylicious/muon/releases/tag/0.3.1-canary.1850)).
- **`gen-4-progressive-blur`** (Gen 4 - Progressive Blur) sits on Compose BOM `2026.11.01` / Compose `1.13.0` and Android SDK `37.2`, synced through #839 (#840) with `#826` UI microcopy cleanup (#837, #838) landed. Plan: #796; Lyrics in Focus: #797; #823, #825, #827 open.
- `claude/m3-expressive-alpha` is retired and deleted; its frozen-RC policy (#679) and post-RC staging draft (#701) are closed.
- **Branch protection:** `main` requires `Build, test and sign` and `Branch direction` (strict mode, `0` required approvals).

## Open work

- **#83** / draft PR **#683** Baseline Profile benefit measurement.
- **#796**, **#797**, **#823**, **#825**, **#827** Gen 4 and maintenance work.
- Historical `#401`, `#646`, and `#671` were closed during spring clean on 2026-11-30; their snapshots are archived under [docs/archive/audits/issues/](archive/audits/issues/README.md). `#806`, `#826`, and `#836` are closed.
- Pending device checks and build prerequisites: [phone QA queue](phone-qa-queue.md).

## Standing permissions

- **Blocker-free self-merge, 2026-09-27.** The user's words: "You are authorized to merge PRs without any blockers without asking for permission in future sessions". Merge at the CI-verified head with the expected-head SHA, after recording a self-review on the PR.
- **Default kept, 2026-11-28.** Agents keep self-merging CI-verified, blocker-free PRs **unless the user explicitly asks to leave a PR open**. This retires the 2026-09-30 rule that held every phone-QA PR open.
- **Parallel tracks, 2026-09-28.** Main and the experiment proceed independently with repository safeguards; forward-sync PRs into `gen-4-progressive-blur` land under the same rule with a regular merge commit.
- **Always per request:** Stable releases, `vMAJOR.MINOR.PATCH` tags, auto-merge, anything with a blocker, and device access (ADB, scrcpy, device settings) need the user's go-ahead in the current conversation. Main and experimental Canary share one package; authorized agent device tests use the Diagnostic app so the user's everyday Canary survives.

## Resume order

1. Read this page, [AGENTS.md](../AGENTS.md), [parallel tracks](parallel-tracks.md) and only the relevant [issue-state file](issues/README.md).
2. Verify live `main`, `gen-4-progressive-blur` and PR heads, required checks, worktree ownership and the user's current authorization. Preserve dirty work.
3. One writer per branch/worktree/session; never resume the user's Claude session. Record the actual model and effort you run with.
4. Keep exact-head CI, automated device results and user acceptance distinct.
5. Before yielding, edit the relevant issue file in place and update this page with active/idle ownership, exact commits, outstanding checks, unanswered questions and the next slice. Use [the handoff template](handoff-template.md) for a longer checkpoint.

## History

Earlier state is evidence, not current permission. Historical audits, handoffs and closed issue snapshots live in [docs/archive/](archive/README.md); key entries: [status archive](archive/handoffs/2026-10-21-status-archive/STATE.md), [coordinator chronology](archive/handoffs/2026-10-21-status-archive/coordinator-handoff.md), [v0.2.0 release](archive/handoffs/2026-10-23-stable-020-release.md), [frozen M3E RC](archive/handoffs/2026-10-24-frozen-m3e-rc.md), [M3E RC2](archive/handoffs/2026-11-10-m3e-rc2.md). Do not replay old gates that were later accepted, completed or deferred.
