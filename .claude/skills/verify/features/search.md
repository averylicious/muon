# Search

Search at rest shows the user's recent searches as chips, then top artists and recent albums. Typing searches titles, artists and albums across the whole library and groups matches into Artists, Albums and Songs. It is drawn by `SearchScreen.kt`, with `RecentSearches.kt` (the remembered list) and `TrackSearch.kt` (matching). `MuonApp.kt` decides when a search is remembered.

## Sub-features

- `search-rest`: `Recent searches` with `Clear`, chips described `Search again for <query>`, then `Artists` and `Albums` shelves.
- `search-shortcuts`: under the chips, `Surprise me` (shuffles everything), `With lyrics` (shuffles those songs), `Remixes` (searches `remix`) and `Offline songs` (opens them in the Library). The first two replace the queue.
- `search-best`: the closest artist, album or song leads the results as a card in its cover's colours, with `desc=Play <name>`. Tapping an artist or album card opens it; a song card plays it.
- `search-open-field`: the open, empty field shows the chips, then `From your library` with a few artists and albums.
- `search-field`: with floating bars, the Search tab itself is the field. Once Search is open, tap the `Search` tab again to type; the other tabs leave until `Back`. On Search the three tabs have descriptions rather than text, and the closed field shows the words it still holds. Otherwise it is a bar at the top of the page.
- `search-type`: the field (`Search songs, artists, albums`) with `Back` and `Clear search`. Results come under `Artists`, `Albums`, `Songs`. When only songs match, `Songs` has no heading.
- `search-offline` (`OfflineSearch.kt`): over saved songs, or with Tauon unreachable, the page says `<n> songs offline`, or `Offline · <n> songs` when Tauon is away, has no shortcuts, and the field reads `Search offline songs`. Results are copies, with the same best match. An artist or album opens its saved page, whose Back is `Back to search`.
- `search-none`: `Nothing matches “<query>”.`
- `search-again`: tapping a recent chip runs that query.
- `search-open`: an artist or album result opens its page, and Back returns to the results; a song result starts the queue through the whole library in Songs order.
- `search-clear-recent`: `Clear` forgets every recent search.

## How to get to it (user POV)

- Tap the `Search` tab.
- Tap the search field to type.
- Tap a recent chip to search again.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Media muted before opening a song result.

- **At rest.** Tap the tab. Run `untuck` then `tap Search --exact`. `Recent searches`, `desc=Clear recent searches`, chips such as `desc=Search again for demon`, then `Artists` and `Albums`.
- **Type a query.** Tap the field and type. Run `tap Search --exact` once more (with a docked bar, `tap "Search songs"`), then `type vicetone`. The field reads `vicetone  clickable focused`; results show `Artists` with `Vicetone`, `Albums` with that artist's albums, `Songs` rows.
- **No match.** Run `tap "Clear search"`, then `type zzqxv`. The screen reads `Nothing matches “zzqxv”.`
- **Clear the field.** Run `tap "Clear search"`. The field empties and stays focused.
- **Leave.** Run `back` twice. The first closes the keyboard, the second closes the field. Search is at rest again, and the recent chips are unchanged.
- **Proof.** `shot <run>/search-rest`, `shot <run>/search-results` after typing, `shot <run>/search-after` after leaving, and compare the recent chips in the first and last `.ui.txt`.

## Gotchas

- Leaving with text in the field keeps the text. Clear it first, or the user finds your query there.
- Typing alone doesn't add a recent search. Submitting with the keyboard's search key, opening an artist or album result, or playing a song result does, and moves it to the front. Opening an artist or album from the shelves also saves any text left in the field. Muon keeps eight, each at least two characters long. That changes the user's list. Avoid it unless the task needs it, and say so in the proof.
- `Clear` (`Clear recent searches`) wipes the user's history with no undo. Never tap it during verification.
- The field has two nodes: the editable text and a `desc=Search` container. Tap by the hint text or the typed text, not `Search`, which also matches the tab.
- `type` needs the field focused first. Text sent while nothing is focused is lost.
