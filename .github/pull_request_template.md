<!-- Aim for a one-minute read. Delete any section or line that has nothing to say. -->

## Why

<!-- The problem, and what the user asked for. -->

## What changed

<!-- Behaviour first. Mention a rejected alternative only if a reviewer would ask about it. -->

- Elsewhere: <!-- The other screens with the same kind of piece, and what each got or why it stays; sideways: what you saw there. Delete if nothing looks different. -->
- New guards: <!-- What went wrong without them, seen in an issue, a test, on a phone or in a library's source. Delete if the app gains none. -->

## Who did what

- Implementation: <!-- model; tool or client; effort if known -->
- Review: <!-- One line per review that happened, in one of these forms:
  Self-review by <model>: <what it read and what it found>
  Subagent review by <model>: <what it found and what you changed>
  Independent review by <the user, or another session's model>: <result> -->

## Verification

- Built commit: <!-- full SHA -->
- Checks: <!-- run links; say what failed or did not run -->
- On a device: <!-- what was driven and on which build, "Pending user testing", or "Not needed" and why -->
- Not verified: <!-- what could still be wrong -->

## Test build

<!-- Delete this section when CI built no APK. -->

- Canary: <!-- version, run link and app-debug-<full SHA> -->

## For you to check

<!-- Short steps with the expected result. Delete this section when the user has nothing to test. -->

## Integration

- Destination: <!-- main or gen-5-living-surfaces, and the destination commit this head includes -->
- Affects: <!-- settings or schema, storage, playback or API, build or CI. Delete if none. -->
- Sync: <!-- source PR or commit, and any sync still needed. Delete if none. -->
- Merge: <!-- when checks pass, or what it waits for -->
