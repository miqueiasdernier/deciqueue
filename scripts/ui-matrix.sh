#!/usr/bin/env bash
# Runs the device UI tests (app/src/androidTest: CardLayoutTest, SettingsTest, DeckFilterTest, OriginTest, CardMenuTest, SystemBarsTest, FormattingTest and WritingTest) across screen
# sizes, navigation modes and font scales, on one device or emulator, and
# pulls a screenshot of every case.
#
#   scripts/ui-matrix.sh <app.apk> <androidTest.apk> [out-dir]
#
# MATRIX_ONLY=<regex> runs only the configurations whose name matches, e.g. one
# at a time on a machine that needs to cool down in between.
#
# ADB_SERIAL picks the device (default: the only one). The device's size,
# density, font scale and navigation mode are put back at the end.
#
# The device must show a navigation bar: the tests fail otherwise. An
# emulator started without one (qemu.hw.mainkeys=1) gets it with
#   adb root; adb shell setprop qemu.hw.mainkeys 0; adb shell stop; adb shell start
# Leave the size and density as they are while an instrumentation runs: some
# emulators drop the connection when both are reset at once.
set -euo pipefail
app_apk=$1; test_apk=$2; out=${3:-ui-matrix-out}
adb=(adb ${ADB_SERIAL:+-s "$ADB_SERIAL"})
pkg=io.github.miqueiasdernier.deciqueue.debug
runner=$pkg.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p "$out"

# name  size(px)   density  font  navigation
configs=(
  "360x640-gestos-fonte130    720x1280   320  1.3  gestural"
  "360x640-3botoes-fonte130   720x1280   320  1.3  threebutton"
  "393x873-gestos-fonte130    1080x2400  440  1.3  gestural"
  "393x873-3botoes-fonte130   1080x2400  440  1.3  threebutton"
  "412x915-gestos-fonte130    1080x2400  420  1.3  gestural"
  "412x915-3botoes-fonte130   1080x2400  420  1.3  threebutton"
  "360x640-3botoes-fonte100   720x1280   320  1.0  threebutton"
)

font_before=$("${adb[@]}" shell settings get system font_scale | tr -d '\r')
[ "$font_before" = null ] && font_before=1.0
nav_before=$("${adb[@]}" shell cmd overlay list | tr -d '\r' | sed -n 's/^\[x\] \(com.android.internal.systemui.navbar\.[a-z]*\)$/\1/p' | head -1)
restore() {
  "${adb[@]}" shell wm size reset || true
  "${adb[@]}" shell wm density reset || true
  "${adb[@]}" shell settings put system font_scale "${font_before:-1.0}" || true
  [ -n "$nav_before" ] && "${adb[@]}" shell cmd overlay enable-exclusive --category "$nav_before" || true
}
trap restore EXIT

"${adb[@]}" install -r -t -g "$app_apk" >/dev/null
"${adb[@]}" install -r -t -g "$test_apk" >/dev/null

failed=0
for line in "${configs[@]}"; do
  read -r name size density font nav <<<"$line"
  [[ $name =~ ${MATRIX_ONLY:-.} ]] || continue
  "${adb[@]}" shell wm size "$size"
  "${adb[@]}" shell wm density "$density"
  "${adb[@]}" shell settings put system font_scale "$font"
  "${adb[@]}" shell cmd overlay enable-exclusive --category "com.android.internal.systemui.navbar.$nav"
  sleep 4
  result=$("${adb[@]}" shell am instrument -w -e config "$name" -e nav "$nav" -e class deciqueue.app.CardLayoutTest,deciqueue.app.SettingsTest,deciqueue.app.DeckFilterTest,deciqueue.app.OriginTest,deciqueue.app.CardMenuTest,deciqueue.app.SystemBarsTest,deciqueue.app.FormattingTest,deciqueue.app.WritingTest "$runner" | tr -d '\r')
  echo "$result" > "$out/$name.txt"
  if grep -q '^OK (' <<<"$result"; then
    echo "PASS  $name  $(grep '^OK (' <<<"$result")"
  else
    failed=1
    echo "FAIL  $name"
    grep -E '^(There w|[0-9]+\) |java.lang.AssertionError|Tests run)' <<<"$result" | sed 's/^/      /' | head -20
  fi
done
"${adb[@]}" pull "/sdcard/Android/data/$pkg/files/ui-shots" "$out/" >/dev/null 2>&1 || true
exit $failed
