# Muon standing permissions and resume rules

**GitHub is the single source of truth** for current branches, commit SHAs, Canary/Stable releases, open issues, PRs, and CI checks. Do not mirror volatile commit SHAs, Canary numbers, or open-issue lists into repository Markdown; verify live with `gh` (`gh issue list`, `gh pr list`, `gh release list`, `git fetch`).

Related: [AGENTS.md](../AGENTS.md) · [Parallel tracks](parallel-tracks.md) · [Release plan](release-plan.md).

## Standing permissions

- **Blocker-free self-merge, 2026-09-27.** The user's words: "You are authorized to merge PRs without any blockers without asking for permission in future sessions". Merge at the CI-verified head with the expected-head SHA, after recording a self-review on the PR.
- **Default kept, 2026-11-28.** Agents keep self-merging CI-verified, blocker-free PRs **unless the user explicitly asks to leave a PR open**. This retires the 2026-09-30 rule that held every phone-QA PR open.
- **Parallel tracks, 2026-09-28.** Main and the experiment proceed independently with repository safeguards; forward-sync PRs into `gen-4-progressive-blur` land under the same rule with a regular merge commit (`--merge`, never squash or rebase).
- **Always per request:** Stable releases, `vMAJOR.MINOR.PATCH` tags, auto-merge, anything with a blocker, and device access (ADB, scrcpy, device settings) need the user's go-ahead in the current conversation. Main and experimental Canary share one package; authorized agent device tests use the Diagnostic or Benchmark app so the user's everyday Canary survives.

## Resume order

1. Read [AGENTS.md](../AGENTS.md), this page, and [parallel tracks](parallel-tracks.md).
2. Inspect live GitHub state (`main`, `gen-4-progressive-blur`, open issues/PRs, required checks, branch protection) and `git worktree list`. Preserve dirty work.
3. Keep one writer per branch/worktree/session; never resume the user's Claude session. Record the actual model and effort you run with.
4. Keep exact-head CI, automated device results, and user acceptance distinct.

## History

Earlier state is evidence, not current permission. Historical audits, handoffs, and archived issue snapshots live in [docs/archive/](archive/README.md). Do not replay old gates that were later accepted, completed, or deferred.
