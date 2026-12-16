#!/usr/bin/env bash
# Fresh AOSP emulator only. Never run these commands against a personal device.
set -euo pipefail
mkdir -p proof
image='system-images;android-35;default;x86_64'
sdk="$(realpath "${ANDROID_HOME:?Android SDK root required}")"
cli="$sdk/cmdline-tools/folio-22.0/bin"
emu_bin="$sdk/emulator/emulator"
adb_bin="$sdk/platform-tools/adb"
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
export ANDROID_AVD_HOME="${RUNNER_TEMP:?CI runner temp required}/folio-avd"
mkdir -p "$ANDROID_AVD_HOME"
{
  printf 'sdk=%s\nsdkmanager=%s\navdmanager=%s\nemulator=%s\nadb=%s\n' \
    "$sdk" "$cli/sdkmanager" "$cli/avdmanager" "$emu_bin" "$adb_bin"
  df -h "$sdk" "$ANDROID_AVD_HOME"
} | tee proof/sdk-root.log
"$cli/sdkmanager" --sdk_root="$sdk" emulator "$image" |& tee proof/sdk-image-install.log
test -x "$emu_bin"
test -x "$adb_bin"
package="$sdk/${image//;/\/}/package.xml"
test -s "$package"
# Match the path in Android's actual installed package metadata.
grep -F "$image" "$package" > proof/aosp-sdk-package.log
printf 'no\n' | "$cli/avdmanager" create avd -n Folio -k "$image" --force --device pixel_4 |& tee proof/avd-create.log
grep -Eq '^image\.sysdir\.1=system-images/android-35/default/x86_64/?$' \
  "$ANDROID_AVD_HOME/Folio.avd/config.ini"
export ANDROID_SERIAL=emulator-5554
adb() { "$adb_bin" "$@"; }
"$emu_bin" -avd Folio -port 5554 -no-window -no-snapshot -no-audio -no-boot-anim -gpu swiftshader \
  -accel on > proof/emulator.log 2>&1 &
emu=$!
cleanup() {
  local status=$?
  trap - EXIT
  timeout 20 "$adb_bin" logcat -d -t 1200 > proof/logcat.log 2>&1 || true
  # A non-PTY shell uses adb's separate stdout/stderr streams. Never pass an
  # error message or partial capture to tar extraction.
  if timeout 30 "$adb_bin" shell -T run-as app.umi.folio tar cf - -C cache proof \
      > proof/screens.tar.tmp 2> proof/screens-capture.log &&
      tar -tf proof/screens.tar.tmp > proof/screens-files.log 2>> proof/screens-capture.log &&
      tar --no-same-owner -xf proof/screens.tar.tmp 2>> proof/screens-capture.log; then
    mv proof/screens.tar.tmp proof/screens.tar
  else
    rm -f proof/screens.tar.tmp
    echo 'Device screenshot archive could not be retrieved; see proof/screens-capture.log' >&2
    if (( status == 0 )); then status=1; fi
  fi
  timeout 10 "$adb_bin" emu kill || kill "$emu" 2>/dev/null || true
  wait "$emu" || true
  exit "$status"
}
trap cleanup EXIT
# timeout executes a binary, not the adb() Bash helper.
timeout 150 "$adb_bin" wait-for-device |& tee proof/adb-connect.log
adb get-state | tee -a proof/adb-connect.log
boot_complete=
for i in {1..120}; do
  if ! kill -0 "$emu" 2>/dev/null; then
    echo 'Emulator exited before Android boot completed; see proof/emulator.log' >&2
    exit 1
  fi
  if boot_complete="$(timeout 10 "$adb_bin" shell getprop sys.boot_completed | tr -d '\r')" &&
      [[ "$boot_complete" == 1 ]]; then
    break
  fi
  sleep 2
done
if [[ "$boot_complete" != 1 ]]; then
  echo 'Timed out waiting for Android boot; see proof/emulator.log' >&2
  exit 1
fi
adb shell input keyevent 82
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell cmd uimode night no
sleep 2
adb shell pm list packages > proof/packages.log
if grep -E '^package:(com.google.android.gms|com.android.vending)$' proof/packages.log; then
  echo 'Expected an AOSP emulator without Google Play services.' >&2
  exit 1
fi
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1
adb shell dumpsys connectivity > proof/connectivity.log
adb shell ip route > proof/routes.log
if grep -q '^default ' proof/routes.log; then echo 'Unexpected default route'; exit 1; fi
adb shell getprop ro.build.fingerprint | tee proof/aosp.log
echo "airplane_mode_on=1; no Play services; no IPv4 default route" | tee -a proof/aosp.log
adb install -t app/build/outputs/apk/debug/app-debug.apk |& tee proof/install-app.log
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk |& tee proof/install-tests.log
grep -Fxq 'Success' proof/install-app.log
grep -Fxq 'Success' proof/install-tests.log
adb shell am start -W -n app.umi.folio/.DeskActivity |& tee proof/first-launch.log
grep -Eq '^Status: ok[[:space:]]*$' proof/first-launch.log
sleep 2
adb exec-out screencap -p > proof/00-launch.png
run() {
  local name="$1" testclass="$2" expected="$3"
  adb shell am instrument -w -e class "app.umi.folio.$testclass" \
    app.umi.folio.test/androidx.test.runner.AndroidJUnitRunner |& tee "proof/$name.log" || return "$?"
  grep -Eq "^OK \\($expected tests?\\)[[:space:]]*$" "proof/$name.log"
}
failed=0
check_run() {
  if run "$@"; then
    printf '%s PASS\n' "$1" | tee -a proof/device-gates.log
  else
    local rc=$?
    printf '%s FAILED (exit %s)\n' "$1" "$rc" | tee -a proof/device-gates.log >&2
    failed=1
  fi
}
check_run home-delete 'HomeDeleteTest' 1
check_run single-delete 'HistoryDeleteTest' 1
check_run offline 'JourneyTest#offline' 1
check_run barriers 'BarriersTest' 3
check_run history-archive 'HistoryArchiveTest' 2
check_run accuracy 'AccuracyTest' 1
if bash ci/v6-device.sh; then
  printf 'v6-standalone PASS\n' | tee -a proof/device-gates.log
else
  rc=$?
  printf 'v6-standalone FAILED (exit %s)\n' "$rc" | tee -a proof/device-gates.log >&2
  failed=1
fi
if ! adb shell 'run-as app.umi.folio test -s cache/proof/accuracy.jsonl'; then
  echo 'missing synthetic OCR comparison' | tee -a proof/device-gates.log >&2
  failed=1
fi
adb shell cmd uimode night yes
sleep 1
check_run night 'JourneyTest#night' 1
adb shell cmd uimode night no
adb shell wm size 720x1440
adb shell wm density 360
adb shell settings put system font_scale 1.25
sleep 2
check_run narrow 'JourneyTest#narrow' 1
for name in 01-home 03-selected 03a-selected-preview 03b-system-copy 04-type 05-lines 06-crop \
    07a-tall-bottom 07b-tall-top 09a-swiped 09b-return 10-recover 10d-history-original \
    11-dark-home 12-dark 13-dark-type 14-narrow 15-narrow-reader; do
  if ! adb shell "run-as app.umi.folio test -s cache/proof/$name.png"; then
    printf 'required screen %s missing\n' "$name" | tee -a proof/device-gates.log >&2
    failed=1
  fi
done
exit "$failed"
