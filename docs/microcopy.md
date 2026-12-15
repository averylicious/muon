# UI microcopy

Rules for user-facing text in Muon: settings rows, options, dialogs, bottom sheets, notices, empty states and snackbars. Keep UI copy short enough to scan at a glance without losing safety or privacy clarity.

## Labels

- Use short, sentence-case noun or verb phrases: `Bar width`, `Even out volume`, `Pure black`, `Disconnect`.
- No trailing punctuation on labels, buttons or section headings.
- Action buttons name the action (`Disconnect`, `Remove`, `Move`, `Delete`, `Got it`), not generic `OK` or `Yes`.

## Supporting text

- **Optional by default.** Omit supporting text when the label and its control already explain the setting (for example `Cache limit` with `1 GB / 2 GB / 5 GB / 10 GB`, or `Navigation bar` with `Edge to edge / Floating`).
- **One line when needed.** Add supporting text only when the label leaves a real question (trade-off, destination, privacy, or live status). Aim for one short line — never a multi-sentence paragraph inside a list row.
- **No filler openers.** Never start with *"This setting…"*, *"Allows you to…"*, *"Choose whether…"*, or *"Enable this to…"*.
- **Values show the value.** Display `90%` and `60 dp`, not *"90% of the screen's width"*.
- **Disabled and unavailable states.** Name the blocker in a few words (`Frosted needs Blur`, `Frosted needs Android 12+`, `No ReplayGain tags`) instead of repeating what other options do.

## Privacy, security and destructive actions

- Keep disclosures short, never absent:
  - Opt-in external lookups (such as synced lyrics via LRCLIB, #797) must state what metadata leaves the device and where it goes (for example `Sends title, artist, album, and length to LRCLIB (lrclib.net)`).
  - Trusted-LAN and unencrypted HTTP warnings in Connect and Settings must stay explicit (no login or encryption; never expose port 7814 to the Internet).
- Dialogs and notices get one short sentence — two at most when explaining both what changes and what stays safe (for example, deleting local copies while keeping the Tauon library untouched).

## Terminology and punctuation

- **No internal jargon.** Keep slice numbers, API levels, class names, and implementation terms out of user-facing copy. Temporary experimental or Canary toggles may say `Experimental` or `Canary`.
- **Consistent nouns.** Reuse the same words across screens: `songs` (or `copies` when referring to offline files), `downloads`, `played-song cache`, `SD card`, `Tauon`.
- **Consistent verbs.** `Clear` empties a whole store (`Clear all downloads?`, `Clear played-song cache?`); `Delete` removes one copy (`Delete download?`, `Delete cached copy?`). Both ask first.
- **Periods.** Omit trailing periods on single-clause row subtitles and short status fragments. Use periods for full sentences in dialogs, sheets, notices, banners and footers.
