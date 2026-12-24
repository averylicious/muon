# Baseline Profile (#83)

A Baseline Profile lists the classes and methods Muon uses on its most common paths: startup, the
library lists, an album and an artist page, and Now Playing. Android compiles those ahead of time
when the app is installed, instead of interpreting them on first use, which makes launch and first
scrolls smoother. Muon ships it in `app/src/main/baseline-prof.txt`. AGP packages it into every
build, R8 rewrites it for the release build, and `androidx.profileinstaller` installs it on phones
updated outside Play, such as through Obtainium.

The current profile was recorded on 2026-12-24 on the Pixel 8 (Android 17) against the user's
959-song library, from `gen-5-living-surfaces` (Baseline Profile tools run 51593493860). It is about
38,900 rules, 8,400 of them Muon's own. It covers startup, the Library's four views, an album, an
artist and a playlist page, Search, Settings, the song and player menus, the mini player, Now
Playing, Up next, Lyrics, and Back held on pages and on Now Playing.

It holds three full rounds and part of a fourth, which was stopped because the phone got warm. It
was read straight from the phone (see step 3).

## Recording it

The profile is recorded on a real phone, against the user's real Tauon library, and re-recorded when
those paths change a lot. Recording never touches Canary or Stable.

1. Run the **Baseline Profile tools** workflow (Actions → Run workflow); it is manual-only, so
   pushes never start it. It uploads `baseline-profile-tools-<sha>` with two debug-signed APKs:
   - `app-benchmark.apk`: **Muon Benchmark** (`dev.avery.muon.benchmark`), Stable's code, unminified and profileable, in its own package;
   - `baselineprofile-benchmark.apk`: the generator (`dev.avery.muon.baselineprofile`), the journeys in `BaselineProfileGenerator.kt`.
2. On an Android 14+ phone with gesture navigation, on the same network as Tauon, with the user's go-ahead for device access.
   Install Muon Benchmark, open it once and connect it to Tauon, typing the address if the scan finds
   nothing (it didn't on 2026-09-27). Leave it on the Library's Songs view, where the recording starts.
   ```bash
   adb install -r app-benchmark.apk
   adb uninstall dev.avery.muon.baselineprofile   # if an older one is there: each build signs it anew
   adb install baselineprofile-benchmark.apk
   adb shell cmd media_session volume --stream 3 --set 0        # a song plays; note the volume first
   adb shell am instrument -w -e class dev.avery.muon.baselineprofile.BaselineProfileGenerator \
       dev.avery.muon.baselineprofile/androidx.test.runner.AndroidJUnitRunner
   ```
3. Pull the result, reported in the instrumentation output (under
   `/sdcard/Android/media/dev.avery.muon.baselineprofile/`). Save `…-startup-prof.txt` (or
   `…-baseline-prof.txt`) as it is, as `app/src/main/baseline-prof.txt`. It covers Compose and
   Media3 on these paths as well as Muon's own code.
   Three rounds take about nine minutes. If a run is stopped after its first round, the finished
   rounds are still on the phone: `adb shell pm dump-profiles --dump-classes-and-methods
   dev.avery.muon.benchmark` writes them to `/data/misc/profman/`. Drop the lines that start with `[`
   or contain `+`, and sort by class, then method.
4. Restore the volume, then uninstall both tools:
   `adb uninstall dev.avery.muon.benchmark` and `adb uninstall dev.avery.muon.baselineprofile`.
   These are the only packages ever uninstalled; Canary and Stable are never touched.
