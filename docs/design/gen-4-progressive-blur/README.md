# Gen 4 - Progressive Blur: mockups (proposal / target)

**These are proposals, not the current app, though most are now built (Status below).** What Muon draws today is in [`../current/`](../current/README.md) (Gen 3, M3 Expressive Refined, RC .1420). The mockups are drawn on that baseline. Plan and decisions: [#796](https://github.com/averylicious/muon/issues/796); milestone **Gen 4 - Progressive Blur**.

Open [`index.html`](index.html) in a browser (a copy of the [claude.ai mockup](https://claude.ai/code/artifact/aa418011-b3f2-47fb-95f6-31a6fe028303), version 8, with build status on every phone). It is one self-contained page: interactive phones you can scroll, tap and drag, with controls for device, navigation bar, floating style, bar surface, palette and theme. The fonts load from Google Fonts, with a system fallback. Its blur is the browser's approximation of Android's; costs need a Pixel trace. The songs and covers are fictional.

## What it proposes, and what is built

Status as of 2026-12-02. Device QA is tracked on each PR.

| Area | Proposal | Needs Android 17 QPR2 (37.2)? | Status |
| --- | --- | --- | --- |
| Navigation bar | **Edge to edge** (default) or **Floating** (opt-in glass capsules), stacked, or with **Tuck in while scrolling**. | No: Frost clips its blurred copy to capsules from Android 12 | Built: #805, #808, #809, #811. On 37.2 the floating capsules share one backdrop node, on by default (#854); edge to edge stays on Frost |
| Bar surface | **Frosted**, **Tinted**, **Solid**, for every bar, toolbar, search pill and snackbar. | Frosted only, for the 37.2 extras | Built: #805 |
| Settings › Appearance | Navigation bar, Bar width, Tab height, Tuck in while scrolling, Blur, Bar surface. | No | Built: #805, #811, #824, #854; wording per [`docs/microcopy.md`](../../microcopy.md) |
| Floating page toolbar | Tinted glass over album and artist pages. | Yes (fallback: solid toolbar) | Built: #816 |
| Queue and Lyrics top bars | Rows dissolve under a progressive top edge. | Yes | Replaced: Queue and Lyrics became views of the player (#818) |
| Search pill | Glass pill over a progressive edge. | Yes | Built: #817. #856 fades a uniform backdrop instead of a gradient blur, and tints the pill |
| Notices over Now Playing | Glass snackbar over the cover glow. | Yes | Built: #817, #820 |
| Now Playing, reworked | Lyrics and Up next as views inside the player, with Lyrics in Focus and the plain-lyrics hint. | No | Built: #818, #819 (LRCLIB only), motion #830 |
| A–Z bubble lens | Blur plus saturation while dragging. | Yes | Built: #817 |
| Lyrics and Up next sideways | Views of the sideways player, tinted by the cover. | No | Built: #832, #833 |
| Side player panel sideways | In the cover's colours; its icons open the player's views. | No | Built: #832 |
| Album and artist pages sideways | Cover (or artist picture) beside the title, details and Play, Shuffle, Save copies. | No | Built: landscape album and artist PR |

The page also lists where backdrop blur doesn't fit: sheets, dialogs and menus (separate windows), Now Playing's glow (already blurred once per song), the player's grow morph (its fade cuts a backdrop off) and landscape (the rail).

## Lifecycle

Per [`../README.md`](../README.md): when Gen 4 ships to a device, retake `../current/` from real hardware and delete this folder.

Made by Claude (Opus 5.5, Claude Code in T3 Code) with Avery's decisions, 2026-11-28; Now Playing rework and the as-built Settings added the same day; sideways screens added 2026-11-29; build status added 2026-12-02.
