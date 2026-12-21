# Release plan

Updated 2026-12-20. Workstream names are not version numbers ([release naming](release-naming.md)); verify live heads on GitHub and check [STATE.md](STATE.md) for standing permissions.

## Current release: v0.4.0

[Stable v0.4.0](https://github.com/averylicious/muon/releases/tag/v0.4.0) ships **Gen 4 - Progressive Blur** (#796, #937) — Compose BOM `2026.11.01`, Android SDK `37.2`, progressive/backdrop blur, floating navigation bar, opt-in LRCLIB synced lyrics (#797), playback error UX (#927), dedicated Reconnecting state (#928), queue persistence (#929), Play/Pause perf isolation (#926), and the refreshed post-Gen-4 Baseline Profile (#83, #950). It supersedes v0.3.1 / v0.3.0 (Gen 3 - M3 Expressive).

## Open follow-ups, not fixed claims

- **#646** post-reset/SD-card Delete refusal: open and unresolved by user decision. Keep exact-route evidence if it recurs.
- **#401** saved-card startup and Move latency: accepted for release, further work deferred.
- **#671** intermittent stream buffering: not recurred, non-blocking.
- **#83** measured Baseline Profile benefit, with draft PR #683.
- Dependency verification and runner/SDK/cache provenance limits remain deferred, with no compromise shown.

A confirmed security, privacy, data-loss or crash regression can block a release; speculative hardening and polish go to maintenance. Keep deferred issues open rather than labelling them fixed. Keep meaningful regression coverage; there is no test-count target.

## Next cycle: Gen 5 - Living Surfaces

Active on `gen-5-living-surfaces` (#923, #924, #931). It ships to `main` only through a reviewed promotion following [parallel tracks](parallel-tracks.md), with release-configuration acceptance and an explicit Stable request. Distribute candidates through existing Canary artifacts; no RC tags or new channels.

Earlier gates and receipts: [v0.2.0 release](archive/handoffs/2026-10-23-stable-020-release.md), [frozen M3E RC](archive/handoffs/2026-10-24-frozen-m3e-rc.md), [archived issue snapshots](archive/audits/issues/README.md).
