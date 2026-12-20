# Changelog

## [0.4.0](https://github.com/averylicious/muon/compare/v0.3.1...v0.4.0) (2026-12-20)


### ⚠ Package & Signing Update

* **Stable package ID and signing identity ([#907](https://github.com/averylicious/muon/pull/907)):** Stable now uses `dev.avery.muon` signed with the updated release certificate, while Canary uses `dev.avery.muon.canary`, and GitHub Release APK filenames are `muon-{version}-universal-{debug,release}.apk`. Existing `v0.3.1` Stable installs using the previous package/certificate will need a clean install of `v0.4.0` (and Obtainium users should confirm their filter matches the updated filename).


### Features

* **Gen 4 - Progressive Blur ([#796](https://github.com/averylicious/muon/issues/796), [#937](https://github.com/averylicious/muon/pull/937)):** Android 17 QPR2 (`compileSdk 37.2`, `targetSdk 37`) and Compose BOM `2026.11.01`, progressive backdrop blur, floating navigation bar with scroll tuck-in, whole-library blur behind a moving player ([#932](https://github.com/averylicious/muon/pull/932)), and held predictive Back peek.
* **Lyrics in Focus & synced lyrics ([#797](https://github.com/averylicious/muon/issues/797), [#913](https://github.com/averylicious/muon/pull/913), [#925](https://github.com/averylicious/muon/pull/925), [#936](https://github.com/averylicious/muon/pull/936)):** opt-in LRCLIB synced lyrics with smooth timing interpolation, bounded LRU disk cache, offline saved-copy support, Tauon LRC parsing, explicit fallback attribution, and Instrumental handling.
* **Offline & saved-copy UX ([#891](https://github.com/averylicious/muon/issues/891), [#892](https://github.com/averylicious/muon/issues/892), [#893](https://github.com/averylicious/muon/issues/893), [#894](https://github.com/averylicious/muon/issues/894), [#918](https://github.com/averylicious/muon/pull/918)):** played-copy covers and saved lyrics, wavy retry progress, and streamlined storage ownership.
* **Playback error UX ([#927](https://github.com/averylicious/muon/issues/927), [#939](https://github.com/averylicious/muon/pull/939)):** `errorCode`-first error mapping, readable 4 s Now Playing error card with **Retry** / **Play saved copy** / **Details**, tonal **Back on Tauon** recovery card, Home snackbar, and boundary-only return to live streams.
* **Dedicated Reconnecting state ([#928](https://github.com/averylicious/muon/issues/928), [#938](https://github.com/averylicious/muon/pull/938), [#948](https://github.com/averylicious/muon/pull/948)):** cold start with a saved server shows **Reconnecting…** with always-enabled **Play saved copies** and **Use another server**, fails fast to saved copies when Tauon sleeps, and automatically returns online with a **Back on Tauon** snackbar.
* **Queue persistence & playback resumption ([#929](https://github.com/averylicious/muon/issues/929), [#940](https://github.com/averylicious/muon/pull/940)):** bounded atomic queue persistence across process death, Android 13+ `onPlaybackResumption`, and no mini-player fly-out flash on controller reconnect.


### Bug Fixes

* **Saved-copy playback after cold start ([#949](https://github.com/averylicious/muon/pull/949)):** fix tapping a saved row or **Play** in the saved-copy details sheet doing nothing when `MediaController` connected after first composition, and read the live player across playback recovery callbacks.
* **RTL swipe-to-queue ([#858](https://github.com/averylicious/muon/pull/858)):** mirror swipe-to-queue drag direction in RTL layouts.


### Performance

* **Play/Pause frame isolation ([#926](https://github.com/averylicious/muon/issues/926), [#942](https://github.com/averylicious/muon/pull/942)):** move morph shape progress into the draw phase and freeze covered mini-player and background lists behind Now Playing, cutting Pixel 8 Play/Pause CPU p99 from `44–48 ms` to `20–23 ms`.
* **Refreshed post-Gen-4 Baseline Profile ([#83](https://github.com/averylicious/muon/issues/83), [#950](https://github.com/averylicious/muon/pull/950)):** updated recorder journeys for Gen 4 and re-recorded `baseline-prof.txt` on Pixel 8 (`37,733` rules, `5,537` Muon-specific rules — 2.2× Muon coverage).


## [0.3.1](https://github.com/averylicious/muon/compare/v0.3.0...v0.3.1) (2026-11-30)


### ⚠ BREAKING CHANGES

* **Opted-in `PartitionV1` storage users:** The experimental opt-in `PartitionV1` backend (*Saved-song storage* setup) has been retired in favor of standard Media3 `SimpleCache` ([#836](https://github.com/averylicious/muon/issues/836), [#839](https://github.com/averylicious/muon/pull/839)). **If you previously opted into `PartitionV1`, clear app data for Muon in Android App info** after updating (standard default installs are unaffected and do not need to clear data).


### Changes

* retire `PartitionV1` storage backend, Settings *Saved-song storage* setup card, *Update storage format* action, and the `Review saved storage` launcher shortcut ([#836](https://github.com/averylicious/muon/issues/836), [#839](https://github.com/averylicious/muon/pull/839)) ([d832657](https://github.com/averylicious/muon/commit/d8326577a8cd76506edafef520eda8f2cd3cd8c6))
* name CI builds after the release they lead up to ([#829](https://github.com/averylicious/muon/issues/829), [#834](https://github.com/averylicious/muon/pull/834)) ([09c8feb](https://github.com/averylicious/muon/commit/09c8feb85252528f2d2ab241eced10a11898e0a8))


## [0.3.0](https://github.com/averylicious/muon/compare/v0.2.0...v0.3.0) (2026-11-28)


### Features

* integrate Wave 5 performance and reliability fixes ([#684](https://github.com/averylicious/muon/issues/684), [#682](https://github.com/averylicious/muon/issues/682), [#700](https://github.com/averylicious/muon/issues/700), [#707](https://github.com/averylicious/muon/issues/707), [#709](https://github.com/averylicious/muon/issues/709), [#710](https://github.com/averylicious/muon/issues/710), [#758](https://github.com/averylicious/muon/issues/758)) ([05949bc](https://github.com/averylicious/muon/commit/05949bc538ae8522903c8f47278fed6e418f2060))
* promote Gen 3 (Material 3 Expressive, M3 1.5.0 stable) to main for v0.3.0 ([89b933a](https://github.com/averylicious/muon/commit/89b933a7ac28089e5897cb31f28bf73bc1343864))


### Bug Fixes

* adapt expressive views to audited artwork and saved-copy contracts ([5c1be7a](https://github.com/averylicious/muon/commit/5c1be7a6627e5eb1494b5b1be306acaa88e07694))
* allow cancelling pending library connections ([b308aa9](https://github.com/averylicious/muon/commit/b308aa923fae33080b801592f1fa1ab85bff9971))
* attempt NSD cleanup when resolve throws after registration ([2180e66](https://github.com/averylicious/muon/commit/2180e6643476babc0e4df365ed3e93c791f8eecd))
* avoid claiming unconfirmed queue edits did not happen ([994e7f0](https://github.com/averylicious/muon/commit/994e7f0949b488fb0228b07a9a632ebd7a05920e))
* avoid retaining discovery UI through platform listeners ([fceb47c](https://github.com/averylicious/muon/commit/fceb47c2515b80baf1560eed27e30a52e0d0358e))
* bound notification artwork to active and newest waiting work ([613cf06](https://github.com/averylicious/muon/commit/613cf0667a10c7c131b813da90a648c9822c1e8f))
* check removal and restore against the guarded queue ([715ff01](https://github.com/averylicious/muon/commit/715ff01aa5bfe257d854a3cc2bf5b618b6d4941e))
* clean only known-closed saved-cover temporaries ([59ccdbb](https://github.com/averylicious/muon/commit/59ccdbb1ae70783f36becc1e0eb06fb9aaf7058a))
* coalesce queue notices without cancelling acknowledged Undo ([80549b3](https://github.com/averylicious/muon/commit/80549b3240cdfe64297f76d035ac84c8fba57d71))
* coalesce settled Move checks before storage-worker submission ([836acfe](https://github.com/averylicious/muon/commit/836acfe9ba0dbf6f5dc07c7bfdc8cc24785a3536))
* coalesce shared-host queue feedback while preserving chosen actions ([6e6ac17](https://github.com/averylicious/muon/commit/6e6ac17f99b52211271d21cea24f9fc75a40b4fe))
* confirm against the guarded native queue ([ffd3a8b](https://github.com/averylicious/muon/commit/ffd3a8b9fea9ed5ba6b27998bb0f5af0c98bce3f))
* confirm queue insertions on the playback service ([3a59d63](https://github.com/averylicious/muon/commit/3a59d63841fa91b498632098a8bb8ec40c417a36))
* constrain transitive Guava deserialization allocation patch ([3f1575b](https://github.com/averylicious/muon/commit/3f1575bea6c73e4b30dd1c0ff2375571d789290b))
* count move-offer copies off main without overlapping reads ([87889a8](https://github.com/averylicious/muon/commit/87889a8f8e388ff82751eac191f63f87019fc32e))
* distinguish reused-ID songs in bounded ReplayGain reminders ([f08b1b7](https://github.com/averylicious/muon/commit/f08b1b7f55888eb985e7fb7958d0502ccaefd4d9))
* distinguish unreadable saved indexes from ownership refusals ([f12c22b](https://github.com/averylicious/muon/commit/f12c22b695b481d9ae52f80488507da393693ed1))
* filter non-audio extractors, map unreadable file errors, and document parser scope ([#790](https://github.com/averylicious/muon/issues/790)) ([5932fb4](https://github.com/averylicious/muon/commit/5932fb4bbf013b70b6c18611f4d3464ec5ed67d4))
* give M3E back restoration one gesture owner ([d1dd059](https://github.com/averylicious/muon/commit/d1dd0591fd7137b92d955024202c19f132c489fb))
* highlight only the active track occurrence in duplicate lists ([#783](https://github.com/averylicious/muon/issues/783)) ([81c2755](https://github.com/averylicious/muon/commit/81c2755ed442f7f47f00bc7845b3559f341fc3f0))
* highlight only the active track occurrence in duplicate lists ([#783](https://github.com/averylicious/muon/issues/783)) ([ae7c7ca](https://github.com/averylicious/muon/commit/ae7c7cabc4f0b4615823e697f90493581b5dc9ce))
* honor system animation scale in the rolling seek wave ([980046d](https://github.com/averylicious/muon/commit/980046d03d9ff273b5d89952fa5aaeb060751d30))
* ignore non-finite stored ReplayGain hints without deleting history ([be896fa](https://github.com/averylicious/muon/commit/be896fa307338adae9ebee97fe49e72c293c3480))
* keep collect() in each Back handler's own lambda ([bdfbe3a](https://github.com/averylicious/muon/commit/bdfbe3a8d0dc888db53ff5c8fbc9005dbfbdc45e))
* keep finite remembered-gain median arithmetic finite ([13f5cce](https://github.com/averylicious/muon/commit/13f5cce8efbdb1398dc446c0cc4aae2eb9824e30))
* keep loudness volume helpers on the current audio policy ([7cec555](https://github.com/averylicious/muon/commit/7cec555def047c978a74f149b16200680f233c30))
* keep notification platform grants limited to transport and reads ([b8c0b4e](https://github.com/averylicious/muon/commit/b8c0b4e7b646938ed6772a812cbf59a1ad2b2105))
* keep the player steady on returning to the app; Previous restarts the song first ([6a642a9](https://github.com/averylicious/muon/commit/6a642a989edca6e6d7c2da2ac11ede549314aca6))
* omit raw track payloads from external transport grants ([e615163](https://github.com/averylicious/muon/commit/e6151630116ded1db0c44072cd9c9b11eb4b5713))
* predictive Back polish for button Back, the player's landing, vertical follow, cancel and Search ([47cda5d](https://github.com/averylicious/muon/commit/47cda5d2e99013d94db048878922ffddd7111e11))
* prepare played claims before exclusive partition removal ([d9edbb2](https://github.com/averylicious/muon/commit/d9edbb24d46751acb7834c69582f318a3a4585cd))
* preserve artwork identity across unusual tag boundaries ([6659712](https://github.com/averylicious/muon/commit/6659712772b756d78e78aaf1357b2a7864da6899))
* preserve normal-text contrast in light artwork themes ([f8c06c3](https://github.com/averylicious/muon/commit/f8c06c3a5a9fa71056caea7bb601cc42be3c08b0))
* preserve notification artwork revisions for malformed tags ([429084c](https://github.com/averylicious/muon/commit/429084cc934b76a4a0c9acba9bee15a13203d7e3))
* preserve queue Undo through the full-player host ([4036475](https://github.com/averylicious/muon/commit/403647525a94f65166784a15363f6b80fc15cd58))
* preserve uncertain completed-save cleanup ownership ([5f5e76f](https://github.com/averylicious/muon/commit/5f5e76fb739b414ce6a3122489669b4331dfc01b))
* read observable LocalLocale in MuonApp for Compose 1.12 lint ([565926f](https://github.com/averylicious/muon/commit/565926fbb3c1545bbecbf2ebd8b0cf386b31acdd))
* read rsgain ID3 tags and normalize comment keys ([ff0a767](https://github.com/averylicious/muon/commit/ff0a767a02243eee0e4d8a3500e56dac9c327716))
* read selected gain from current tracks across repeat transitions ([061d1b9](https://github.com/averylicious/muon/commit/061d1b9918e1007d0c0c8c91f5e96aeb220975fc))
* recognize standard M4A ReplayGain metadata ([795378b](https://github.com/averylicious/muon/commit/795378b92f82f344eaaa7f44a4531f23b18c4ce5))
* refresh lyrics for changed queued labels at the same live ID ([a3e2a00](https://github.com/averylicious/muon/commit/a3e2a00577bfacb18a956eae5b0f547f200c5652))
* reject linked paths in optional saved-cover operations ([ccbfa92](https://github.com/averylicious/muon/commit/ccbfa9202a45b04dc0d71157f5e43eab0c4b91cd))
* report unavailable played-copy checks without blocking retry ([f971dea](https://github.com/averylicious/muon/commit/f971dea26b2282b4a242cf58d60d4ebdebcfcb10))
* report unreadable shelves during bulk saved-copy removal ([38045e6](https://github.com/averylicious/muon/commit/38045e6147dd2c6f42ea1191daada8a0926b381f))
* request supported NSD cleanup on timeout and disposal ([583c66b](https://github.com/averylicious/muon/commit/583c66ba7953200c41d42173eb6b6b71fe2d9f6f))
* reserve removal preparation before queuing user commands ([8d1e41a](https://github.com/averylicious/muon/commit/8d1e41ae1d95d33cb381415327bcb5d2eda426a8))
* reset a superseded back commit before the next preview ([089576e](https://github.com/averylicious/muon/commit/089576e2a9ce4b58b33764b2779b8e1cf45940a6))
* retain route-specific deletion availability and restore KDoc ([d53a67c](https://github.com/averylicious/muon/commit/d53a67cad01afa6a30a50c884d1d423bbb7f1af6))
* retain selected network ownership throughout discovery ([d5887a1](https://github.com/averylicious/muon/commit/d5887a16c8419b0979b459b4831f48be1f6a6622))
* retry unavailable played claims on a new delete request ([6fda12f](https://github.com/averylicious/muon/commit/6fda12f2cd72ae7d9e5e81562bc695b8d7a25a17))
* revise notification artwork keys when Tauon reuses track IDs ([d517d37](https://github.com/averylicious/muon/commit/d517d37521a7a2c68794fe84e39aec5eda88d68b))
* share saved-queue admission across service callbacks ([857e11e](https://github.com/averylicious/muon/commit/857e11e1b95a04a3d7c72d8e3521a792c72f9d70))
* start repeated playlist songs at the clicked occurrence ([db401da](https://github.com/averylicious/muon/commit/db401da750aa8fd9356daedebe20f34d6b6c308e))
* steady player on returning to the app; Previous restarts the song first ([47ca080](https://github.com/averylicious/muon/commit/47ca080f03410dfd5deaa1421a2533caa1dddd13))
* stop row return animation when the next swipe takes ownership ([eec8e72](https://github.com/averylicious/muon/commit/eec8e72dd2c84d9a473cee631731f68e94d377c2))
* undo confirmed insertions on the authoritative queue ([da32210](https://github.com/averylicious/muon/commit/da32210d957e0478bd8f776e4c45374daf785abb))
* update stable Media3 audio-output lifecycle patch ([ec3543b](https://github.com/averylicious/muon/commit/ec3543ba1e1124f8622da50e5916b0072fadf342))
* use analytics event constants required by Media3 lint ([9b13b06](https://github.com/averylicious/muon/commit/9b13b066533ee1dacdb3fbfa6b9b3ceda93d9e66))
* use current audio gain instead of reusable live ID hints ([b828d85](https://github.com/averylicious/muon/commit/b828d85c8462a0b3fcb33ccfac1fca7850cc69c2))
* validate and discard unused strict tracklist JSON graphs ([020a051](https://github.com/averylicious/muon/commit/020a051a10396d65a7e7e8154c6e617ffddd6c9d))
* Wave 2 runtime fixes (queue ACK, Media3 1.11.1, contrast, lyrics, ReplayGain, Settings IO) ([4bc4590](https://github.com/averylicious/muon/commit/4bc4590458adc4c5d9cc81d84900e16b33506325))
* Wave 3 runtime, artwork, ReplayGain, discovery, and playback perf fixes ([773af09](https://github.com/averylicious/muon/commit/773af09136b0f72af95bba62fbaaf7e3b90c8db0))
* Wave 4 chores (Connect cancel, notification art queue, saved errors, Guava patch) ([dfcca9e](https://github.com/averylicious/muon/commit/dfcca9e24dad20749253c815dad5cb47d33e4d74))


### Performance

* avoid duplicate journal sweeps inside Move intent digests ([c525b4e](https://github.com/averylicious/muon/commit/c525b4e39e235cde795f7d9fb5dd97a984e01ec4))
* compute collection display projections on cancellable workers ([845d606](https://github.com/averylicious/muon/commit/845d606f118acd2dbc0b2286c93d58aba7f6947f))
* leave unused video and image decoders unselected ([9688fb6](https://github.com/averylicious/muon/commit/9688fb60310e66fdab7bfd136396e0734b86de62))
* propose skipping unused subtitle parsing and selection ([a68e4e8](https://github.com/averylicious/muon/commit/a68e4e80fa30a7f43f03479e15060bb8a39d9021))
