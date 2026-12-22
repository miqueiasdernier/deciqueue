# Card text format: NOT fully validated

Work in progress. Do not merge into `main` or release before the list under
"Missing" is done. Remove this file when it is.

## Passed

- JVM: `:v1:test` and `:fake:test`, 67 tests (15 of them RichTextTest).
- Device (emulator, API 33, default screen): FormattingTest 7, ArtifactLinkTest 5,
  VoiceFieldTest 8, and the 8 screenshots of FormattingShotsTest.
- Final test APK built from 95294af: same signing certificate as v0.1.0-test.12
  and the same relay.

## Missing

- DeskStabilityTest: 3 of 4 passed. The fourth looked for the question on the
  whole card, which is no longer a single control for the screen reader; the test
  now looks at the question itself. It compiles, but has not run since.
- `scripts/ui-matrix.sh`: interrupted before any of the 7 configurations reported
  a result (CardLayoutTest, SettingsTest, DeckFilterTest, OriginTest, CardMenuTest,
  SystemBarsTest have not been confirmed with this change).
- Installing the APK over v0.1.0-test.12 and checking that the connections stay.
- Merge into `main`, then the v0.1.0-test.13 pre-release.

## APK

Not published. DeciQueue-0.1.0-test13-95294af.apk, 32485780 bytes, only on the
build machine (the owner has the path), sha256
bed77b475d71df2434f1dea401c8907f65d18ea189b1b7c7f5542fef41c2d3c5
