# Muon codebase map

Orientation for agents working on this repository: where behaviour lives, what must not break, and where the unverified edges are. Keep it current when the shape of the app changes, not when individual lines do.

## Shape

A single-module Android app (`app/`, package `dev.avery.muon`, flat). One activity, one Compose tree, one media session. It has no DI framework, navigation library or repository layer, because AGENTS.md asks for a small architecture. Composables called from another file are `internal`. The rest stay `private`. `baselineprofile/` generates the Baseline Profile ([notes](baseline-profile.md)).

```
MainActivity ──binds──▶ PlaybackService (Media3 MediaSessionService)
      │                        │
      │ MediaController        │ ExoPlayer ── OfflineDataSource ──▶ saved copy, or OkHttp stream
      ▼                        ▼
   MuonApp ◀──state── LibraryModel (AndroidViewModel)
      │                        │
      │                        └──▶ TauonApi ──HTTP──▶ Tauon desktop (LAN)
      └──▶ tabs: Library │ Search │ Settings, or Connect when there is no server
             └──▶ overlays: Now Playing (grows from the mini player) │ Lyrics │ Queue
```

### App shell, playback and library

| Files | Hold |
|---|---|
| `MainActivity.kt`, `MuonApp.kt` | Activity lifecycle and `MediaController` binding; the shell: tabs, overlays, scaffold, queue start and Back targets |
| `PlaybackService.kt`, `PlaybackSessionCallback.kt` | The Media3 session and player; owns the queue and survives the UI. Trusted system controllers operate the existing queue only. Only a debuggable app (the [Diagnostic build](ci.md#diagnostic-build-opt-in-never-published)) attaches Media3's `EventLogger` |
| `PlaybackState.kt`, `PlaybackModes.kt`, `PlaybackModePreferences.kt`, `PlaybackProgress.kt` | `PlaybackUi`, the ticking position and listener; shuffle/repeat and their remembered choice |
| `LiveQueue.kt`, `QueueModel.kt`, `QueueInsertion.kt`, `QueueRemovalUndo.kt`, `QueueScreen.kt` | Building, inserting into and undoing changes to the queue; the Queue overlay |
| `ReplayGain.kt` | Volume normalization (#97) |
| `LibraryModel.kt`, `LibraryLoad*.kt`, `LibraryProjections.kt`, `LibraryGroups.kt`, `LibraryAlbums.kt`, `LibraryArtists.kt`, `LibrarySorting.kt`, `LibraryPreferences.kt`, `LibraryPages.kt` | Connection state, library loads, worker-made album/artist/song views, sort order and which page the Library tab shows |
| `TauonApi.kt`, `TauonTracklist.kt`, `TrackAlbumMetadata.kt` | HTTP calls, streaming tracklist parsing and response size limits ([album metadata](album-metadata.md)) |
| `ServerEndpoint.kt` | **Security boundary.** Parses and validates a server address |
| `ServerDiscovery.kt`, `DiscoveryState.kt`, `LanProbe*.kt`, `LocalNetwork.kt` | NSD discovery ([contract](discovery.md)), the /24 LAN probe and Android 17's local network permission |
| `Artwork.kt`, `ArtworkCache.kt`, `LiveArtwork.kt`, `NotificationArtwork.kt` | Cover fetch, decode at the drawn size, memory `LruCache` and disk cache, and session/notification artwork |
| `TrackIdentity.kt`, `TrackSearch.kt`, `TrackCredits.kt`, `TrackTitle.kt`, `MediaVolume.kt` | Pure helpers, unit-tested |

### Screens and shared UI

Each screen's controls, labels and drawing files are in the [verify feature map](../.claude/skills/verify/features/README.md), which is checked against the phone. This table covers the files shared across screens.

| Files | Hold |
|---|---|
| `LibraryScreen.kt`, `AlbumScreens.kt`, `AlbumPage.kt`, `ArtistPage.kt`, `PlaylistPage.kt`, `SearchScreen.kt`, `NowPlayingScreen.kt`, `LyricsScreen.kt`, `SettingsScreen.kt`, `ConnectScreen.kt`, `SavedScreen.kt` | One file per screen (`SavedScreen` holds the saved songs' rows, notices and menu; `OfflineLibrary.kt` is the Library over them) |
| `TrackList.kt`, `MiniPlayer.kt`, `PlayerPanel.kt` + `PanelPlaces.kt`, `Components.kt`, `SongActions.kt`, `SheetAction.kt` | The track list and row, the mini player, the landscape side panel, shared controls, and the song panel (long press or ⋮) |
| `PlayerMorph.kt`, `MiniPlayerDrag.kt`, `PlayerDismissDrag.kt`, `PlayerBack.kt`, `PlayerHold.kt` | Material's container transform from mini player to Now Playing, the drags that open and close it, and its predictive Back |
| `PageBackPeek.kt`, `PageFlight.kt`, `HeldCard.kt`, `PageToolbar.kt`, `SharedMotion.kt` | Predictive Back on Library pages (#658), to the tile a page was opened from where there is one, the floating Play/Shuffle toolbar on artist pages, and shared cover transitions |
| `FloatingNav.kt` | The floating navigation bar, its tabs and tuck while scrolling |
| `FrostedGlass.kt`, `BlurBehind.kt`, `CoverBackdrop.kt`, `ArtworkTheme.kt` | Frosted mini player and navigation bar, the library blurred behind the player, Now Playing on its blurred cover, and cover-derived colours |
| `JoinedGroup.kt`, `ExpressiveShapes.kt`, `WavySeek.kt`, `SwipeToQueue.kt`, `NowPlayingBars.kt` | Joined row groups with the current row as a pill, shape morphs, the wavy seek bar, swipe-to-queue, and the playing-bars indicator |
| `RecentSearches.kt` | Search's recent searches (at most eight) |
| `LibraryWords.kt`, `Arrival.kt` | The Library's views as words, and its rows sliding in after a change |
| `PulledList.kt`, `ScrollIndicator.kt`, `ArtworkSwipe.kt`, `MediaVolumeSlider.kt` | The list with a thumb to pull, the thumb itself, swipe-to-skip and the volume slider |
| `Appearance.kt`, `MuonTheme.kt`, `MuonTypography.kt`, `MuonIcons.kt` + `res/drawable/ic_*.xml`, `Motion.kt`, `WindowLayout.kt` | Palette, Pure black, navigation bar style and the **Blur** switch; colour schemes; type ([fonts](fonts.md)); icons ([generator](design/icons/README.md)); motion tokens; the sideways rail and two-pane layout |


### Offline storage

Saved copies (#112, #213): downloads, the played-song cache and SD card shelves. The SD card is a save-only target: **Store on SD card** picks where new downloads go, and existing copies are never moved between shelves.

- **Entry points:** `OfflineStore.kt` (shelves per volume, each with its own `SimpleCache`, download index and service), `OfflineDataSource.kt` / `OfflineRoute.kt` (play a request from the shelf it names, or stream), `MuonDownloadService.kt`, `PlayedCache.kt` / `PlayedCopy*.kt`, `CardAvailability.kt` and `OfflineUi.kt`.
- **Saved copies:** `Saved*.kt`. `SavedEntries.kt` defines `SavedSongKey` (track number and stored details, not the server's address) shared by saving, caching, retry and library deduplication; copies with unreadable details have no key and stay apart. `SavedLibrary.kt` keeps the saved library in memory as a `StateFlow` (read on a worker through each shelf's manager index, reloaded after copies change and settle): `savedLibraryReady` collapses duplicate copies into one listed entry (finished download, cached copy, running download, then unfinished; newest within a kind) while keeping total bytes across every copy and attaching hidden refs in `otherRefs` so Delete removes them all (`soleOwner` checked per copy). It also holds the pure filter and sort the saved songs use; presentation, saved queue order (always the rows shown, in screen order) and cover I/O. The Library and Search over them poll `OfflineStore.activeDownloadProgress()` (Media3's current downloads) about once a second while a copy may be saving, for each row's wavy ring.
- **Retry save:** `SavedRetry.kt` decides which copies can retry (interrupted, or failed) and matches each strictly to the live library via `SavedSongKey`: same track ID, same tags and length. `OfflineStore.retry` saves a match as a fresh copy (or skips saving when a finished or running download already exists) and removes the old rows by checked removal afterwards. It never clears a stop reason or re-adds an old ID: that would append to the old partial bytes under a key Tauon may have reassigned.
- **Save copies progress:** `SaveBatchState.kt` counts the request IDs really handed to the manager for one page's Save copies in this process (after skipping songs already saved, and never by live track ID) until each settles, from `watchShelf`'s download listener. `PlayAllButtons` shows it as a ring, which a tap stops (`OfflineStore.stopSaving`), and reports whether it is on screen; `MuonApp` shows the floating Saving pill (`OfflineUi.kt`) only while it isn't, and never over saved songs.
- **Covers and lyrics kept with copies:** each new save keeps its own cover (`DownloadArt.kt`, `filesDir/downloads-art/`) and, when Tauon has lyrics for the song, Tauon's plain lyrics (`SavedLyrics.kt`, `downloads-lyrics/`), fetched by `DownloadArtworkWork` once the song has finished downloading and deleted with the last row of its request ID. A played copy keeps the same pair (`PlayedExtras.kt`, `played-art/` and `played-lyrics/`), named by a hash of its played-copy key; the cover is taken from the artwork disk cache when it is there, otherwise from Tauon. Their bytes count towards the played-song limit: the evictor reads and drops in-memory counts under the cache's lock, and the files are deleted later on the storage worker. Startup preparation sweeps files no download row or played copy owns. Covers load through `muon-saved-art:` / `muon-played-art:` addresses that are only ever read from these files. Neither Save copies nor a played copy asks LRCLIB; a saved copy's Lyrics view shows cached LRCLIB timing, then the stored Tauon text (`savedLyricsView`).
- **Media3 storage helpers:** `DownloadArt.kt`, `DownloadArtworkWork.kt`, `RetainedDownloadIndex.kt`, `InitializedDownloadService.kt`. `OfflineStore` runs one lazily started process-wide startup job (`prepareLegacyStorage` off main, `bindPreparedStorage` on main) so each shelf opens one `SimpleCache` and `DownloadManager`; `RetainedDownloadIndex` stops retained unfinished rows once per process before the manager reads the index, and `InitializedDownloadService` stops cleanly without attaching if Android restarts it before storage is open. `OfflineStore` calls `DownloadManager` directly on the main thread and starts `MuonDownloadService` / `MuonCardDownloadService` with `DownloadService.start`. Downloads use Media3's stock `DefaultDownloaderFactory` over `WholeSongSource.kt`, which fails a song Tauon cut off; download totals, played-copy claims and ownership checks are in-memory scans of the download index. A card cache that cannot open leaves Muon with no card shelf rather than no storage. `RetiredStorageFiles.kt` deletes derived stores older versions kept in `noBackupFilesDir`. `SavedOrphanSweep.kt` runs once per shelf during startup preparation, before any manager exists, and removes cache keys no download row names (played copies on the phone are spared). (The opt-in `PartitionV1` backend from `#253` was retired in `#836`.)

These files carry ownership, journal and cancellation contracts in their doc comments; read them before editing, and check live GitHub issues for current storage work.

## State ownership

- **`LibraryModel`** survives configuration changes and owns the server and library. It is the only writer of the `connection` preferences, and `disconnect()` **clears that whole file**.
- **`AppearanceSettings`** deliberately uses a *separate* `appearance` preferences file for that reason. Do not merge them.
- **`PlaybackService`** owns the queue. The UI is a view onto it and may be rebuilt at any time. Play modes are remembered; the queue does not survive process death.
- **`PlaybackState`** splits event-driven state (`PlaybackUi`) from the moving position (`MutableLongState`) on purpose: putting the position back into `PlaybackUi` makes every tick recompose the tree (PR #4).
- Muon's preferences and saved data are excluded from backup and device transfer (checked in CI).

## Invariants

1. **`ServerEndpoint.parse` is the only way an address becomes a URL.** It rejects public, multicast and ambiguous addresses; discovery results pass through it too. Its tests are the contract.
2. **Tauon's API is unauthenticated and LAN-only.** Never expose it, tunnel it, or add a code path that reaches a non-private host.
3. **Package IDs and signing identities are fixed.** `dev.avery.muon` (Stable) and `dev.avery.muon.canary` (Canary) install side by side. Never change them, the keystores or the Obtainium update paths without explicit user authorization.
4. **State must not be signalled by colour alone.** Every toggle carries a shape cue *and* a `stateDescription`.
5. **Response bodies are size-capped** (16 MiB JSON, 4 MiB artwork). Keep the caps when touching `TauonApi` or `Artwork`.
6. **Unavailable tracks are never queued**, and a queue is built in full, never silently truncated.

## Performance notes

- **Position ticking** is isolated to the widgets that draw it; the mini player's progress reads it in the *draw* phase.
- **Search** is debounced and filtered on `Dispatchers.Default`, keyed on the library so results from a replaced library are dropped.
- **Artwork** is seeded from the memory cache during composition, so a returning row draws instantly; the cross-fade is skipped for cached bitmaps. List thumbnails are kept as their own small decodes on disk.
- **Track list keys** are track identity (`TrackIdentity.kt`), not list index.
- **Blur** costs a GPU pass per frame while the player or frosted bars are shown; the cover backdrop is blurred once per song.

## What tests cover

Unit tests are JVM JUnit under `app/src/test`; `ScreensTest` in `app/src/testDebug` opens every screen, and `DirectPlaybackTest` (instrumentation) does not run in CI.

- **Covered:** endpoint validation, discovery bookkeeping, library loads and projections, queue construction and undo, play modes, volume normalization, search, track identity, palette and theme gates, motion/blur helpers, artwork sizing and caches, and the offline storage journals and ownership contracts.
- **Covered at rest only:** the layout of every screen, upright, sideways, with large text, right to left, and around the system bars (`ScreensTest`).
- **Not covered:** animations, touch, blur, Compose effect lifetimes, and all playback on a real device.
- **Consequence:** CI proves the app compiles, its pure logic holds and its APKs are signed and identifiable. It proves nothing about how the app looks or feels. Say so in PR descriptions.

## Suggested order for a deeper audit

1. `ServerEndpoint.kt` and `TauonApi.kt`: the security boundary and the only untrusted input.
2. `PlaybackService.kt`, `LiveQueue.kt` and queue construction in `MuonApp`.
3. `LibraryModel.connect()`: cancellation, partial loads and failed refreshes after a good load.
4. `OfflineStore.kt` and the storage owners: the largest and most stateful subsystem.
5. The screen files, which are presentation and best judged on a device.
