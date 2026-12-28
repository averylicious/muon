# UI microcopy

Rules for user-facing text in Muon: settings rows, options, dialogs, bottom sheets, notices, empty states and snackbars. Keep UI copy short enough to scan at a glance without losing safety or privacy clarity.

## Labels

- Use short, sentence-case noun or verb phrases: `Tab labels`, `Volume leveling`, `Pure black`, `Disconnect`.
- No trailing punctuation on labels, buttons or section headings.
- Action buttons name the action (`Disconnect`, `Remove`, `Delete`, `Got it`), not generic `OK` or `Yes`.

## Supporting text

- **None by default.** Never explain what a name, a picture or an animation already shows. Under a moving picture of the backdrop, `Ripples out with the beat` says nothing new.
- **One line, for one of four reasons:** what the choice costs (`Uses more battery`), what it sends and where, why it can't be used, or how things stand now (`2 GB of 5 GB`). In Settings, `Caption` has one function for each. If a line fits none of them, leave it out.
- **No filler openers.** Never start with *"This setting…"*, *"Allows you to…"*, *"Choose whether…"*, or *"Enable this to…"*.
- **Values show the value.** Display `90%` and `60 dp`, not *"90% of the screen's width"*.
- **Empty screens** use `EmptyScreen`: an icon in the cookie shape and a few words with no period (`Instrumental`, `End of queue`). A second line only says how to fill it.
- **Disabled and unavailable states.** Name the blocker in a few words (`Turn on Blur in Theme`, `Frosted needs Android 12+`, `No ReplayGain tags`) instead of repeating what other options do.

## Privacy, security and destructive actions

- Keep disclosures short, never absent:
  - Opt-in external lookups (such as synced lyrics via LRCLIB, #797) must state what metadata leaves the device and where it goes (for example `Sends title, artist, album, and length to LRCLIB (lrclib.net)`).
  - Trusted-LAN and unencrypted HTTP warnings in Connect and Settings must stay explicit (no login or encryption; never expose port 7814 to the Internet).
- Dialogs and notices get one short sentence — two at most when explaining both what changes and what stays safe (for example, deleting local copies while keeping the Tauon library untouched).

## Terminology and punctuation

- **No internal jargon.** Keep slice numbers, API levels, class names, and implementation terms out of user-facing copy. Temporary experimental or Canary toggles may say `Experimental` or `Canary`.
- **Consistent nouns.** Reuse the same words across screens: `songs`, `library`, `queue`, `SD card`, `Tauon`, and for what is kept on the phone: `Download` (the action, and the file the user asked for), `cache` and `cached` (songs kept while listening), and `offline songs` (both together). `Copy` is only for one cached file (`Delete cached copy?`).
- **Consistent verbs.** `Clear` empties a whole store (`Clear data?`, `Clear cache?`); `Delete` removes one copy (`Delete download?`, `Delete cached copy?`). Both ask first.
- **Periods.** Omit trailing periods on single-clause row subtitles and short status fragments. Use periods for full sentences in dialogs, sheets, notices, banners and footers.
