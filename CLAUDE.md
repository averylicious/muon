# Muon: instructions for Claude Code

@AGENTS.md

## Start here, every session

1. Run `python3 tools/status.py` for where things stand. The standing permissions are in AGENTS.md above.
2. Read [parallel tracks](docs/parallel-tracks.md) before any branch, sync or merge.

## Claude Code notes

- **Waiting on CI:** poll `gh api "repos/averylicious/muon/actions/runs?head_sha=<sha>"` in a background task, not a foreground sleep.
- **Phones:** drive them with the [`verify` skill](.claude/skills/verify/SKILL.md).
