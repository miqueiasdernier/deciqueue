# Card text format: NOT fully validated

Work in progress. Do not merge into `main` or release before the list under
"Missing" is done and the 3 failures there are solved. Remove this file when it is.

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
- `scripts/ui-matrix.sh`: only the first of 7 configurations finished (360x640,
  gestures, font 1.3), with 40 of 43 passing and 3 FAILURES, cause not
  investigated:
  - SystemBarsTest.theFooterNeverGluesTheOriginToTheKind: the cover's footer has
    empty bounds (0 dp). Possible regression of this change: check the cover on a
    small screen with a large font first.
  - FormattingTest.aTapOnTheCardKeepsItOpenAndOneOutsideClosesIt: the tap outside
    did not close the card.
  - FormattingTest.aPlainCardHasSpaceIndentationAndNotes: "context-i3 is glued:
    -584 dp". Perhaps only the test, reading bounds of text below the fold.
  The other 6 configurations did not run.
- Installing the APK over v0.1.0-test.12 and checking that the connections stay.
- Merge into `main`, then the v0.1.0-test.13 pre-release.

## APK

Not published. DeciQueue-0.1.0-test13-95294af.apk, 32485780 bytes, only on the
build machine (the owner has the path), sha256
bed77b475d71df2434f1dea401c8907f65d18ea189b1b7c7f5542fef41c2d3c5
