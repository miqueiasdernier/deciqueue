# Card text format: tests passed, release pending

Validated at 7dd4b42 on 2026-12-23. Not merged into `main` and not released yet.
Remove this file in the merge.

## Passed

- JVM: `:v1:test` and `:fake:test`, 67 of 67.
- `scripts/ui-matrix.sh`: the 7 configurations, 36 of 36 each. The first
  configuration after each emulator start failed for lack of a navigation bar
  (the system UI was not ready) and passed when repeated on the same APKs.
- Default screen: DeskStabilityTest 4, FormattingTest 8, FormattingShotsTest 8,
  ArtifactLinkTest 5, VoiceFieldTest 8.
- The three failures of 360x640 with font 1.3 are gone: the cover's footer keeps
  its room (a defect of the app, older than this branch); the tap outside the card
  and the spacing between items were wrong tests.

## Missing

- A final APK with the relay address, the same signing certificate as
  v0.1.0-test.12, installed over it with the connections kept. The earlier APK,
  built from 95294af, is outdated: do not install it.
- Merge into `main`, then the v0.1.0-test.13 pre-release.

Emulator note: about 55 minutes of tests in a row filled the 4 GB of its container
and the kernel killed it. Restart it between halves of the matrix.
