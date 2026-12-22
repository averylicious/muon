# Search

Search at rest shows the user's recent searches as chips, then top artists and recent albums. Typing searches titles, artists and albums across the whole library and groups matches into Artists, Albums and Songs. It is drawn by `SearchScreen.kt`, with `RecentSearches.kt` (the remembered list) and `TrackSearch.kt` (matching). `MuonApp.kt` decides when a search is remembered.

## Sub-features

- `search-rest`: `Recent searches` with `Clear`, chips described `Search again for <query>`, then `Artists` and `Albums` shelves.
- `search-type`: the field (`Search songs, artists, albums`) with `Back` and `Clear search`; results under `Artists`, `Albums`, `Songs`.
- `search-again`: tapping a recent chip runs that query.
- `search-open`: an artist or album result opens its page; a song result starts the queue through the whole library in Songs order.
- `search-clear-recent`: `Clear` forgets every recent search.

## How to get to it (user POV)

- Tap the `Search` tab.
- Tap the search field to type.
- Tap a recent chip to search again.

## Driving it with phone.py

Preconditions:

- Baseline state (README). Media muted before opening a song result.

- **At rest.** Tap the tab. Run `untuck` then `tap Search --exact`. `Recent searches`, `desc=Clear recent searches`, chips such as `desc=Search again for demon`, then `Artists` and `Albums`.
- **Type a query.** Tap the field and type. Run `tap "Search songs"` then `type vicetone`. The field reads `vicetone  clickable focused`; results show `Artists` with `Vicetone`, `Albums` with that artist's albums, `Songs` rows.
- **Clear the field.** Run `tap "Clear search"`. The field empties and stays focused.
- **Leave.** Run `back` twice. Search is at rest again, and the recent chips are unchanged.
- **Proof.** `shot <run>/search-rest`, `shot <run>/search-results` after typing, `shot <run>/search-after` after leaving, and compare the recent chips in the first and last `.ui.txt`.

## Gotchas

- Typing alone doesn't add a recent search. Submitting with the keyboard's search key, opening an artist or album result, or playing a song result does, and moves it to the front. That changes the user's list. Avoid it unless the task needs it, and say so in the proof.
- `Clear` (`Clear recent searches`) wipes the user's history with no undo. Never tap it during verification.
- The field has two nodes: the editable text and a `desc=Search` container. Tap by the hint text or the typed text, not `Search`, which also matches the tab.
- `type` needs the field focused first. Text sent while nothing is focused is lost.
