# Muon updates with Obtainium

Muon publishes two independent apps from the same repository:

| Channel | Launcher | Package ID | Release title | APK filename |
| --- | --- | --- | --- | --- |
| Canary | Muon β (diamond with a large C) | `dev.avery.muon.canary` | `Muon Canary …` | `muon-…-universal-debug.apk` |
| Stable | Muon (circle with three bars) | `dev.avery.muon` | `Muon Stable …` | `muon-…-universal-release.apk` |

Canary and Stable install side-by-side with separate server settings and app data. Stable owns the primary package ID (`dev.avery.muon`) signed with the permanent `muon-release` key; Canary (`dev.avery.muon.canary`) is built from the debug build type but is not debuggable, so it performs like stable (#125); stable is also minified. Canary's launcher label is "Muon β" (#29); release titles and APK names still say Muon Canary, so the filter below is unchanged.

## 1. Access token (only if the repository goes private)

Muon is public, so Obtainium needs no token to read its releases. If the repository is ever switched back to private, give Obtainium a GitHub **fine-grained personal access token** for owner **averylicious**, scoped to **Only select repositories → muon** with **Contents → Read-only** (plus the automatic **Metadata → Read-only**) and nothing else. Put it in Obtainium's GitHub token field, never in the repository URL, an exported app configuration or Muon itself, and leave any GitHub proxy prefix blank. It can read the source too, not just APKs. CI never uses it. See [GitHub's release-asset permissions](https://docs.github.com/en/rest/releases/assets#get-a-release-asset). Actions artifacts are not the Obtainium feed and always need a GitHub login.

## 2. Add Canary

Use **Add App** manually (not bulk URL import) and enter:

```text
https://github.com/averylicious/muon
```

Before completing Add, set the GitHub app-specific options. Labels may vary slightly with Obtainium version:

| Option | Value |
| --- | --- |
| Include prereleases | On |
| Filter release titles by regular expression | `^Muon Canary ` |
| Filter APKs by regular expression | `^muon-.*-universal-debug\.apk$` |
| Fallback to older releases | On |
| Sort method | Release date / Date |
| Verify latest tag | Off (GitHub's “Latest” is the stable channel) |
| Try inferring app ID from source code | Off |
| Use release title as version string | Off |
| Track-only | Off |

**ObtainX** needs two more under **Version & detection**, or it reads every Canary of one version as the same build and offers no update. They compare Muon's build number with the version code Android reports:

| Option | Value |
| --- | --- |
| Trim version string with RegEx | `[0-9]+$` |
| Installed version detection | App versionCode |

**Skip this version** hides a Canary from the other track until a newer one is released.

Let Obtainium inspect/download the filtered APK to identify the package. Confirm **`dev.avery.muon.canary`**. If the UI offers an explicit **App ID**, use that exact value. Complete Add, and install/update only when you are ready.

## 3. Add Stable as a second entry

Use **Add App** again with the **same URL** and these settings:

| Option | Value |
| --- | --- |
| Include prereleases | Off |
| Filter release titles by regular expression | `^Muon Stable ` |
| Filter APKs by regular expression | `^muon-.*-universal-release\.apk$` |
| Fallback to older releases | On |
| Sort method | Release date / Date |
| Verify latest tag | On |
| Try inferring app ID from source code | Off |
| Use release title as version string | Off |
| Track-only | Off |

Confirm the APK's package is **`dev.avery.muon`**. This is a second app, not a switch that overwrites Canary. A published stable release must exist before this entry can be added.

Disable source-code ID inference for both: this Gradle project derives the Canary ID with an application ID suffix, and a source parser can incorrectly pick the base Stable ID. The APK manifest is authoritative.

## Troubleshooting

- **App already added:** confirm you used manual Add App and selected the correct channel filter/package. Bulk URL import de-duplicates by URL; manual Add App de-duplicates by package ID. Do not invent a different ID to bypass a duplicate error.
- **404 / repository not found:** check selected repository, token expiry and Contents read permission. Private resources may return 404 when authorization is missing.
- **No matching releases/APKs:** the desired channel needs a published release with its APK attached. Drafts and Actions artifact ZIPs are not the feed. Check both regexes and enable fallback.
- **Wrong package:** stop and correct the filters / disable source-code inference. Do not uninstall the existing app to work around this.
- **Signature mismatch:** use the original signed channel APK; builds made with a different local key cannot replace it.
- **Downgrade rejected:** use a newer published build. Android versionCode must increase; changing a version label alone cannot make an older APK updateable.
- **Only old releases appear:** Canaries are released on request, so the newest can be days old. If one you expect is missing, increase Obtainium's releases-to-fetch option if available; stable's Verify latest tag option follows the designated stable release.
- Expired Actions artifacts do not expire GitHub Release assets. Published releases stay available unless deliberately deleted.

## How releases happen

- **Canary:** only when the user asks. Run **Actions → Android APKs → Run workflow** on `main` or `gen-5-living-surfaces` with **publish_canary** ticked, or `gh workflow run android.yml -R averylicious/muon --ref <branch> -f publish_canary=true`. It builds that branch's newest commit again and publishes a prerelease such as `0.3.1-canary.1840` (matching the APK version; the leading version is the next release, see [CI](ci.md)). The title ends in **(main)** or **(Gen 5)**. Both update the same app, so the newest one released is the one Obtainium offers.
- Every other build is a test artifact in Actions: it needs a GitHub login and expires after 14 days.
- A pushed tag **`vMAJOR.MINOR.PATCH`**, such as `v0.1.0`, deliberately publishes a stable release and marks it Latest after checks pass. Keep stable tags on reviewed commits from `main`. Do not move or reuse published tags.
- Both use the existing Android workflow's increasing run number for versionCode. Preserve the workflow identity/run sequence when changing CI; never reset the counter below installed builds. A rerun of the same run is the same version, not a new update.
- Publication first uploads the verified APK and SHA256SUMS to a draft, then publishes it. Completed releases are never overwritten on reruns. A failed draft can be retried; Obtainium ignores drafts.
- Use GitHub's automatic token with Contents write permission in the publication job only. Signing remains in the build job with Contents read permission. The Obtainium PAT is not used by CI.

For maintainers, after validating the desired commit on `main`, publish a new stable version with `git tag vMAJOR.MINOR.PATCH <commit>` followed by `git push origin vMAJOR.MINOR.PATCH` (replace the placeholders). The tag push triggers the build; a tag alone without a successful publication is not an Obtainium update.

## Verification status

The setup follows [Obtainium's source/filter documentation](https://wiki.obtainium.imranr.dev/sources/) and its manual Add App behavior. CI verifies package IDs, labels, version codes and certificate fingerprints before publication. An actual download and subsequent update on the user's Obtainium installation remain a device acceptance test; publication success alone does not prove those phone steps.
