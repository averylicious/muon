# Builds, installation and signing recovery

Repository: [averylicious/muon](https://github.com/averylicious/muon) (visibility is controlled by the repository owner).
Workflow: [Android APKs](https://github.com/averylicious/muon/actions/workflows/android.yml).

## What runs

Every push to any branch starts a check; **Actions → Android APKs → Run workflow** also works. A newer push to the same branch cancels an unfinished older run, so each pushed branch tip is built, not every intermediate commit; runs on `main`, and runs that release a Canary, always finish. No push releases a Canary: that takes a manual run with **publish_canary** ticked, on `main` or `gen-5-living-surfaces` (`tools/release_channel.py`). Pushed `vMAJOR.MINOR.PATCH` tags publish Stable releases; everything else only builds artifacts. See [release channels and Obtainium setup](obtainium.md).

While the repository is public, source, history, release assets and Actions logs are publicly readable; do not treat former private releases or logs as confidential, and switching back to private does not erase copies or forks. Signing keys remain GitHub secrets; never upload them or private recovery bundles. See [the scoped public-readiness check](https://github.com/averylicious/muon/blob/docs-archive-2026-12/docs/archive/audits/2026-09-30-public-readiness.md).

### Documentation-only checks

The required **Build, test and sign** check is the workflow's final gate job (below); the scope job's summary says what actually ran. Documentation-only pushes run the Python scope/publication tests and validate changed Markdown/text (UTF-8, no conflict markers, no unclosed fences). The test, lint and build jobs are skipped, so there is no Java/SDK/Gradle setup, signing-key restoration, artifact or publication, and no phone QA is needed.

`tools/ci_scope.py` selects the scope conservatively:

- **Allowlist:** root README/AGENTS/CLAUDE/CHANGELOG/CONTRIBUTING/LICENSE, the PR template, and Markdown/text/image/PDF files under `docs/`. Everything else takes the full Android path: app source/resources, Gradle, workflows, tools, documentation generator scripts, `docs/signing-certificates.txt` (an APK verification input) and unknown paths. Renames count both old and new paths.
- **Compared range:** main pushes compare the whole push, as each earlier push has a run of its own that is never cancelled; other branches also compare all unmerged changes against their merge base with main, so a README-only follow-up on a feature branch still builds the app. New branches compare against main. Missing history or an empty comparison selects a full build. Deleted-branch events build nothing; full history is checked out for the comparisons.
- **Refreshed documentation branches** may skip rebuilding inherited main changes, which main's own run builds, only when the branch itself has no non-documentation changes and the push preserves ancestry. Removed feature code, force pushes and stale main integration select a full build.

Tags and **Run workflow** always take the full signed path. Avoid commit-message skip directives and top-level path filters, which can leave required checks pending ([GitHub documentation](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/skip-workflow-runs)). Fork PRs do not receive the signed build, and no secret permissions are broadened. Check live branch protection and the latest checkpoint for server-side enforcement; prose is not evidence it is enabled. The separate read-only **Branch policy / Branch direction** workflow checks branch direction and integration freshness without secrets or APKs, including for fork PRs. See [parallel tracks](parallel-tracks.md). CI also checks that the manifest and extraction rules exclude all Android storage domains from backup and device transfer.

### Comment check

Every push runs `tools/check_comments.py` right after the Python tool tests, before any SDK or signing step, docs-only pushes included. It checks only lines the push adds, so older comments never block:

- **Long-lived branches** (`main`, `gen-4-progressive-blur`): the lines the push adds.
- **Other branches:** the lines added relative to both `main` and `gen-4-progressive-blur`. A Gen 4 branch isn't blamed for Gen 4's own lines, and a sync branch is checked only on its conflict resolutions.

It fails on issue or PR numbers in code comments and on KDoc `[Symbol]` links that name nothing in the code. It warns on dates, KDoc on private declarations, and comment-only edits that make comments longer. It reads comments with a small lexer (Kotlin strings and nested block comments; Python comments and docstrings), not a full parser, and judges no prose. Whether a comment is load-bearing stays a review question ([AGENTS.md](../AGENTS.md)). Run it locally with `python3 tools/check_comments.py --base origin/main`.

### Overbuilding check

`tools/check_overbuilding.py` runs next, over the whole app. It fails on code nothing in the app uses (tests don't count as use), on any file but `OfflineShelves.kt` opening a database or media cache, on arithmetic guarding against overflow, and on a sentence for each option of a choice that already has labels. There are no exceptions to mark: if Muon needs one, ask the user and change the check in the same PR. It finds unused code by name, so a leftover that shares its name with something in use slips through.

The **PR description** job also counts the guards a PR adds to the app (`catch`, `throw`, `require`, `check`, limits). From three up, the description needs a `- New guards:` line saying what went wrong without them and where that was seen. Whether the case is real stays a review question.

### Stable tags and release notes

Stable `vMAJOR.MINOR.PATCH` tag runs check ancestry with `tools/check_release_policy.py` in the scope job, again in the Stable build job before restoring signing keys, and again before publication: the tag must resolve to the workflow commit, and that commit must already be included in fetched `main`. Shallow history or missing refs fail closed. Branch artifacts and Canary releases are unaffected. This guards accidental cross-track promotion, not trusted writers who can edit workflows or tags pointing at workflows that predate the guard. A passing check does not authorize a Stable release; the user must still request one.

Generated release notes describe access according to the repository's current visibility and link the Obtainium guide. Published releases are never overwritten on reruns. Run numbers keep increasing on documentation-only runs, so version codes may have gaps; compare APK versions only for runs that built them.

### Toolchain and signing boundaries

- **JDK:** all three Java/Gradle workflows (Android APKs, Baseline Profile tools, Dependency graph) set up Temurin 17 through the pinned Java setup action with `verify-signature: true`. When the action downloads an archive, it checks the detached signature with its bundled key, and an invalid or missing signature stops setup before Gradle or signing. When the hosted image already provides a matching Temurin 17, the action uses that preinstalled JDK as part of the trusted runner image without downloading or re-verifying it; CI no longer quarantines it to force a download on every run. This does not authenticate the runner, action bundle, SDK or Gradle caches. [Earlier review and limits](https://github.com/averylicious/muon/blob/docs-archive-2026-12/docs/archive/audits/2026-10-04-java-action-trust.md).
- **Gradle wrapper:** restored `GRADLE_USER_HOME/wrapper/dists` is moved out of lookup before SDK setup, so the pinned wrapper reinstalls against the checked-in distribution checksum. Changed wrapper properties, unexpected paths and incomplete moves are rejected; wrapper upgrades must refresh the source-review receipt. Dependency caches remain and post-action cleanup is disabled. This does not authenticate plugins or dependencies. [Source and run evidence](https://github.com/averylicious/muon/blob/docs-archive-2026-12/docs/archive/audits/2026-10-05-gradle-distribution-refresh.md).
- **Job layout:** `Android APKs` runs these jobs on Ubuntu 24.04:

| Job | Runs when | Does | Secrets |
| --- | --- | --- | --- |
| **Scope and Python checks** (`scope`) | Every run | Python tool tests, comment check, Stable ancestry, `tools/ci_scope.py`, diagnostic mode, version and channel. No JDK or SDK. | None |
| **Unit tests and lint** (`test-lint`) | Full builds | `./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease`; uploads `reports-<commit>` | None |
| **Build and verify APKs** (`build-sign`) | Full builds except Stable tags | `./gradlew :app:assembleDebug :app:assembleRelease`, both signed with the **debug key**; verifies and uploads the APKs | `MUON_DEBUG_KEYSTORE_BASE64` only |
| **Build and sign Stable** (`build-stable`) | `v*` tags only, in the `release` environment | Rechecks ancestry, builds both APKs, release signed with **muon-release** | Debug key plus `MUON_RELEASE_*` |
| **Build, test and sign** (`gate`) | Always | `tools/ci_gate.py`: fails unless every job this run needed succeeded and the others were skipped | None |
| **Publish private release** (`publish`) | Canary when a manual run asks, Stable on tags, after the gate | `tools/publish-release.py` | `contents: write` token |

`test-lint` and the build job run in parallel after `scope`. Each Gradle job sets up JDK 17, verifies the wrapper, isolates restored Gradle distributions and installs the SDK on its own runner. Gradle runs through `tools/gradle_retry.py`, which tries again only when a download failed. When a plugin is "not found", it first warns with what each repository answered, as Gradle says the same for a refusal (403 or 429). It retries on the same runner; to get a new one, rerun the failed job. The gate always runs (`if: always()`), because GitHub treats a skipped required check as passing; a failed or cancelled job, or the wrong build job for the channel, fails it. Publication needs the gate's success.

- **Signing boundary:** the release key lives only in the `release` GitHub Environment, which accepts deployments from `v*` tags only, and only `build-stable` names that environment or any `MUON_RELEASE_*` secret. Every other build signs the release variant with the debug key, so R8 and resource shrinking are still built and verified on every push without the permanent key. `app/build.gradle.kts` uses the release key only when `MUON_RELEASE_KEYSTORE` is set; a password without a keystore, or an empty keystore path, stops the build instead of falling back. `tools/verify-apks.py` pins the release APK to the **release** certificate on tag runs and to the **debug** certificate everywhere else, so a debug-signed Stable or a release-signed branch build fails. A non-Stable `app-release-<commit>` artifact's `BUILD.txt` says `Signing: debug key (non-Stable CI verification build; Stable v* tags use muon-release)`, and `tools/publish-release.py` refuses any artifact with a `Signing:` line.

Unit tests and full lint run in a job with no secrets, on a runner that never sees a key, so they also run fully on branches without secrets (such as Dependabot's). This does not isolate the build jobs: they build the same source, and the signed assemble runs AGP's implicit checks (such as release vital lint) and all plugins with the keys present.

Four artifacts are retained for 14 days: `app-debug-<commit>`, `app-release-<commit>`, `reports-<commit>` (unit tests and lint) and `mapping-<commit>` (release R8 mapping). A diagnostic build renames the Canary artifact `app-diagnostic-<commit>` (below). APK archives include SHA256SUMS and commit/run/version information; copy anything you want to keep before expiry. Actions are pinned to verified commit SHAs, jobs get only `contents: read` except publication's `contents: write`, and checkout credentials are not persisted. See [GitHub's artifact documentation](https://docs.github.com/en/actions/tutorials/store-and-share-data).

The **Baseline Profile tools** workflow is manual-only (**Actions → Baseline Profile tools → Run workflow**); pushes and PRs never trigger it. It builds the Benchmark app and generator APKs with the debug key and keeps them seven days; see [Baseline Profile](baseline-profile.md). Real Tauon/device instrumentation remains a manual LAN test (`tools/device-proof.sh`); hosted runners cannot reach the user's desktop or Pixel, and CI never opens a tunnel to the LAN.

## Which APK to install

| Variant | Package / launcher name | Signing | Installation behavior |
| --- | --- | --- | --- |
| Debug | `dev.avery.muon.canary` / Muon β (the Canary channel) | Original milestone debug key | Installs alongside Stable (`dev.avery.muon`) with its own connection settings |
| Release | `dev.avery.muon` / Muon | Dedicated RSA 4096 release key on Stable tags; the debug key in every other CI artifact | Primary Stable package; installs alongside Canary with its own settings. A branch or Canary run's release APK is for verification only and cannot update a Stable install |

Release is non-debuggable, minified and resource-shrunk. Canary (the debug build type) is also non-debuggable, so phone QA reflects real performance (#125); it is not minified. `tools/verify-apks.py` rejects a debuggable APK of either variant, except the opt-in diagnostic app below. CI uses the workflow run number as Android versionCode, which alone decides updates. versionName comes from release-please's state (`tools/next_version.py`): a Stable tag builds as its own version and must match `version.txt`, so tag only after the release PR has merged. Every other build is named after the release it leads up to: `version.txt` while that release is untagged, else the open release PR's version, else the next patch. Canary appends `-canary.<run>`. Local builds use `version.txt`. Older artifacts can be rejected as downgrades; use a newer run. Local builds default to versionCode 1; set `MUON_VERSION_CODE` higher than the installed version if needed. Each app controls its own Android player; audio focus coordinates them.

CI debug signing is stable, but the debug variant is intended for development. Release uses a separate permanent identity; its alias is `muon-release`. Public certificate fingerprints are in [signing-certificates.txt](signing-certificates.txt). Verify APKs with SDK `apksigner verify --verbose --print-certs` and compare these fingerprints.

The packaged APK gate requires exactly one app signer and the pinned certificate in every applicable signature-scheme record from Build Tools 37.0.0. A source-stamp certificate cannot satisfy the app identity, and extra signers are refused even when the expected certificate is also present. No key rotation or signing identity change is enabled by this check.

### Diagnostic build (opt-in, never published)

For temporary device diagnosis that needs a debuggable app (a debugger, `run-as` or other debug-only tooling), run **Actions → Android APKs → Run workflow** on a branch other than `main` and tick **diagnostic_debug** (default off). Only that manual branch request makes a separate diagnostic APK debuggable. A request on `main` or a tag, or an unexpected value, fails the run before the SDK or signing keys are set up (`tools/diagnostic_mode.py`). The Gradle switch `MUON_DIAGNOSTIC_DEBUG` is read only for the debug build type and must be exactly `true` or `false`. The release APK, and the benchmark type built from it, are non-debuggable in every run.

A diagnostic run never publishes: its channel is `none`, the publish job separately requires a non-diagnostic build, and `tools/publish-release.py` refuses a diagnostic artifact or setting. No extra secrets, permissions or triggers are involved, and Canary/Stable identities are unchanged. The diagnostic app is `dev.avery.muon.diagnostic`, signed with the original debug key, with the run number as versionCode and its own settings, download indexes and external directories. To identify one:

- The job summary is headed **Diagnostic build: debugging enabled**, and the artifact is `app-diagnostic-<full SHA>`.
- `BUILD.txt` has a `-diagnostic` version suffix and a `Mode: diagnostic` line; the versionName is `<next release>-canary.<run>-diagnostic`.
- The launcher label is **Muon diag**, and Settings shows a red **Diagnostic build — debugging enabled** banner (read from the installed app's actual debuggable flag, so any debuggable build shows it).

For playback tracing, the player attaches Media3's standard `EventLogger` (logcat tag `MuonPlayer`) under the same debuggable-flag check, so Canary, Stable and Benchmark never do. Muon adds nothing to its output, which covers player state, loads, track formats, the playing song's tags (title, artist and the like) and errors with their exception text, which can include the Tauon LAN address. Read it with `adb logcat -s MuonPlayer`; it stays on the phone.

`tools/verify-apks.py` makes the same selection from the same event: a diagnostic run requires the diagnostic APK to be debuggable with its label and version; every other run requires both APKs to be non-debuggable; the release APK is always non-debuggable. Package, versionCode, certificate (debug, or release on a Stable tag) and label are verified for both.

It installs **beside** Canary and Stable and shares none of their indexes, files or settings. Connect it separately and use disposable audio for failure testing. A separate app does not isolate the physical SD card: keep regular Muon stopped during unmount tests and always remount afterward; never use existing user downloads as fault-injection fixtures. Performance is **not representative** with debugging enabled (#125). Return to ordinary Canary or Stable for listening; never uninstall them to leave diagnostic mode.

## Where the originals are

Local originals are kept in ignored `.local/` on this desktop, with private file permissions:

- `.local/debug.keystore`: original debug identity.
- `.local/signing/muon-release.p12`: release private key and certificate.
- `.local/signing/credentials.json`: aliases and passwords.
- `.local/signing-backup.zip`: verified recovery bundle containing both keys, credentials and recovery instructions.

**The backup ZIP is not itself encrypted and contains keys plus passwords.** Save it as a **1Password Document** in a private vault, or on an encrypted drive. Do not attach it to an issue, commit it, put it in ordinary cloud sharing, or upload it as a build artifact. Retain an independent second backup if desired. Both complete keystores were also backed up as concealed Base64 values in the **Muon Android** 1Password Environment, together with store/key passwords and aliases. MCP confirmed all eight variable names; a restore from that Environment has not yet been tested. Base64 is reversible encoding, not a checksum or encryption. The ZIP itself has not been uploaded as a Document.

The password-protected keystore plus the alias and passwords are the signing backup; the SHA256 certificate fingerprint alone is not sufficient. Keep the same key for future updates. Losing the original key means ordinary updates of existing installations cannot be signed with a newly generated replacement. See [Android app signing](https://developer.android.com/studio/publish/app-signing).

## Local build without GitHub signing services

With JDK 17 and the Android SDK configured as in [Building Muon](building.md):

```sh
python3 tools/build-signed.py
# Or, after securely extracting the recovery ZIP elsewhere:
python3 tools/build-signed.py --signing-directory /secure/path/to/extracted-backup
```

The helper reads passwords locally and passes them as environment variables, not process arguments. It does not print or upload them. Source, JDK/SDK, Gradle and dependencies are still needed; preserve a source backup as well as the signing backup.

## Restore GitHub Actions after repository migration

Create these secrets:

| Secret | Where | Value |
| --- | --- | --- |
| `MUON_DEBUG_KEYSTORE_BASE64` | Repository Actions secret | Base64 of the original debug.keystore |
| `MUON_RELEASE_KEYSTORE_BASE64` | `release` environment secret | Base64 of muon-release.p12 |
| `MUON_RELEASE_PASSWORD` | `release` environment secret | Release password in credentials.json (used for store and key) |

GitHub secrets cannot be retrieved as a recovery backup; keep the local/1Password originals. Restored key files exist only under runner temporary storage, are removed in an always-run cleanup step, and are excluded from caches and uploaded artifacts. Missing secrets fail the build rather than silently generating new identities. Only grant repository push access to people trusted with signing; a modified workflow on a pushed branch can access repository secrets (the debug key), while environment secrets reach only jobs the `release` environment admits. Fork PR workflows are not enabled.

## Restore repository settings

On GitHub Free, switching the repository between private and public removes branch protection and rulesets. Reapply them, after checking the plan with `--dry-run`:

```sh
tools/restore_github_settings.sh --dry-run    # reads only; prints every write
tools/restore_github_settings.sh              # default repository averylicious/muon
tools/restore_github_settings.sh OWNER/REPO
```

It uses the signed-in `gh` (admin access needed) and stores no token. Rerunning it is safe: it updates rulesets by name rather than duplicating them, keeps reviewers already set on the `release` environment, and removes deployment policies other than `v*` tags. It sets:

1. Actions: SHA pinning required, read-only default workflow token, Actions cannot approve pull requests.
2. Vulnerability alerts and Dependabot security updates.
3. The `release` environment, deployable only from `v*` tags.
4. Rulesets **Protect gen-4-progressive-blur** (pull request with no required approvals, **Build, test and sign** and **Branch direction** checks, no force pushes or deletion) and **Protect Stable v\* tags** (no deletion, moving or force-updating). Neither has bypass actors.
5. `main` branch protection: pull request with no required approvals, up-to-date **Build, test and sign** and **Branch direction** checks, no force pushes or deletion, admins not enforced.

Then finish in the GitHub web interface:

- [ ] **Settings → Secrets and variables → Actions:** move `MUON_RELEASE_KEYSTORE_BASE64` and `MUON_RELEASE_PASSWORD` from Repository secrets to the `release` environment's secrets (secrets cannot be read back, so re-enter them from 1Password), then delete the repository copies. Keep `MUON_DEBUG_KEYSTORE_BASE64` a repository secret.
- [ ] **Settings → Environments → release:** optionally add yourself as a required reviewer, so each Stable build waits for approval before it can read the release key.
- [ ] **Settings → Advanced Security:** confirm the Dependency graph is enabled.
- [ ] **Settings → General → Releases:** enable immutable releases.
- [ ] Push a branch and check **Build, test and sign** passes; at the next Stable tag, check `build-stable` ran in the `release` environment.

For workstream names versus APK versions, see [workstream names and release versions](release-naming.md).

## Packaged component access

The APK verifier checks both variants, including the diagnostic app, after manifest merging and release shrinking. Muon's playback/download services must be private; only the launcher and the permission-protected Media3 Bluetooth/profile-installer components may be exported. `tools/apk_manifest.py` records the policy and `tools/test_ci_manifest.py` exercises failures. Manifests are decoded with the SDK command-line tools, so a missing analyzer or unexpected manifest fails CI. This is a static check; notification/headset compatibility still needs user QA.

## Dependency updates and graph

- **Dependabot** (`.github/dependabot.yml`) checks the pinned GitHub Actions monthly and groups every bump into one PR, keeping the `@<commit SHA> # vX` style. Workflows on its branches get no Actions secrets: **Unit tests and lint** runs fully, while **Build and verify APKs** fails at debug-key restoration, failing **Build, test and sign**; that failure is expected. Review the new action commits like any workflow change.
- **Dependency graph** (`.github/workflows/dependency-graph.yml`) runs `gradle/actions/dependency-submission` on `main` pushes that change `*.gradle.kts`, `gradle/**` or the workflow itself, and on manual dispatch. It never runs for PRs, uses no secrets, and holds `contents: write` only to submit the resolved Gradle dependencies, which feed GitHub's dependency graph and Dependabot alerts. It verifies the wrapper first and disables Gradle caching, since the action restores and runs Gradle in one step that `isolate_gradle_distribution.py` cannot guard. Submission is inventory, not verification: it does not authenticate artifacts or enable Gradle dependency verification.

The earlier observation-only **Dependency inventory** workflow (checksum candidates, cold Robolectric runtime and SDK tool inventories) was retired; its reviews remain under [`docs/archive/audits/`](https://github.com/averylicious/muon/tree/docs-archive-2026-12/docs/archive/audits/) at the `docs-archive-2026-12` tag.
