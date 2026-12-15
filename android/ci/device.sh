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
  adb logcat -d -t 1200 > proof/logcat.log 2>&1 || true
  adb exec-out run-as app.umi.folio tar cf - -C cache proof > proof/screens.tar || true
  if [[ -s proof/screens.tar ]]; then
    tar xf proof/screens.tar || true
  fi
  adb emu kill || true
  wait "$emu" || true
}
trap cleanup EXIT
timeout 150 adb wait-for-device
for i in {1..120}; do
  [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] && break
  sleep 2
done
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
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
adb install -t app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am start -W -n app.umi.folio/.DeskActivity | tee proof/first-launch.log
sleep 2
adb exec-out screencap -p > proof/00-launch.png
run() {
  local name="$1" testclass="$2"
  adb shell am instrument -w -e class "app.umi.folio.$testclass" \
    app.umi.folio.test/androidx.test.runner.AndroidJUnitRunner | tee "proof/$name.log"
  grep -Eq 'OK \([1-9][0-9]* tests?\)' "proof/$name.log"
}
run offline 'JourneyTest#offline'
run barriers 'BarriersTest'
adb shell cmd uimode night yes
sleep 1
run night 'JourneyTest#night'
adb shell cmd uimode night no
adb shell wm size 720x1440
adb shell wm density 360
adb shell settings put system font_scale 1.25
sleep 2
run narrow 'JourneyTest#narrow'
for name in 01-home 03-selected 04-type 06-crop 10-recover 12-dark 15-narrow-reader; do
  adb shell "run-as app.umi.folio test -s cache/proof/$name.png"
done
