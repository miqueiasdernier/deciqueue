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
- `scripts/ui-matrix.sh`: the first of 7 configurations (360x640, gestures, font
  1.3) had 3 failures out of 43, the other 6 did not run. Causes found by reading
  the code and the Compose 1.7.5 sources; fixes written, NOT compiled and NOT run:
  - SystemBarsTest.theFooterNeverGluesTheOriginToTheKind: a real defect of the
    app, not a regression of this branch. The footer was laid out last, and a
    three-line question at font 1.3 (about 176 dp of the 114 dp left) took all of
    the cover. The layout has the same heights in v0.1.0-test.12, where this test
    only ran on the default screen. Now the footer gets its height first and the
    cover grows with the font. New test: aCrampedCoverKeepsItsFooterWhole.
  - FormattingTest.aTapOnTheCardKeepsItOpenAndOneOutsideClosesIt: wrong test. It
    tapped 2 px inside the padded area, which on a small screen is the card. It
    now taps the margin of the screen.
  - FormattingTest.aPlainCardHasSpaceIndentationAndNotes: wrong test. Bounds
    clipped to the screen are 0 for what is below the fold (0 - 584 = -584). It
    now reads the unclipped ones.
- Installing the APK over v0.1.0-test.12 and checking that the connections stay.
- Merge into `main`, then the v0.1.0-test.13 pre-release.

## APK

OUTDATED and not approved: it does not have the footer fix. Build a new one after
the tests pass. Not published. DeciQueue-0.1.0-test13-95294af.apk, 32485780 bytes, only on the
build machine (the owner has the path), sha256
bed77b475d71df2434f1dea401c8907f65d18ea189b1b7c7f5542fef41c2d3c5
