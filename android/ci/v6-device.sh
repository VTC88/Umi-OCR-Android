#!/usr/bin/env bash
# Invoked only by ci/device.sh on its disposable AOSP API 35 emulator.
set -euo pipefail
test "${CI:-}" = true
test "${ANDROID_SERIAL:-}" = emulator-5554
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
adb="${ANDROID_HOME}/platform-tools/adb"
lab='app.umi.qingmiao.lab'
apk='app/build/outputs/apk/release/app-release.apk'
fixture='app/src/v6AndroidTest/assets/v6-smoke.png'
test -s "$apk"
offline() {
  local airplane wifi data
  airplane=$("$adb" shell settings get global airplane_mode_on | tr -d '\r')
  wifi=$("$adb" shell settings get global wifi_on | tr -d '\r')
  data=$("$adb" shell settings get global mobile_data | tr -d '\r')
  printf 'airplane_mode_on=%s wifi_on=%s mobile_data=%s\n' "$airplane" "$wifi" "$data" | tee "proof/v6-radios-$1.log"
  test "$airplane" = 1
  test "$wifi" = 0
  test "$data" = 0
  "$adb" shell dumpsys connectivity > "proof/v6-connectivity-$1.log"
  grep -Fxq 'Active default network: none' "proof/v6-connectivity-$1.log"
  "$adb" shell pm list packages > "proof/v6-packages-$1.log"
  "$adb" shell ip -4 route show table all > "proof/v6-routes-ipv4-$1.log"
  "$adb" shell ip -6 route show table all > "proof/v6-routes-ipv6-$1.log"
  if grep -Eq '^package:(com.google.android.gms|com.android.vending)$' "proof/v6-packages-$1.log" ||
     grep -Eq '^default([[:space:]]|$)' "proof/v6-routes-ipv4-$1.log" "proof/v6-routes-ipv6-$1.log"; then
    echo "Lab has Play services or a default network route ($1)" >&2
    return 1
  fi
  printf '%s: airplane mode, radios off, no GMS/Play or IPv4/IPv6 default route\n' "$1"
}
"$tools/apksigner" verify --verbose --print-certs "$apk" > proof/v6-lab-signature.log
"$tools/aapt2" dump badging "$apk" > proof/v6-lab-badging.log
"$tools/aapt2" dump permissions "$apk" > proof/v6-lab-permissions.log
"$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml > proof/v6-lab-manifest.log
grep -F "package: name='$lab' versionCode='20100' versionName='2.1.0'" proof/v6-lab-badging.log
grep -Fx "native-code: 'x86_64'" proof/v6-lab-badging.log
if grep -Eq 'android:(debuggable|testOnly)|JourneyFixtureProvider|E: instrumentation' proof/v6-lab-manifest.log ||
   grep -Eq 'android\.permission\.(INTERNET|ACCESS_NETWORK_STATE)' proof/v6-lab-permissions.log; then
  echo "Unexpected permissions or test component in lab" >&2
  exit 1
fi
printf 'dee71eeee6d26d1965ccff1b8a3e5ac92e42c1c5bbed60a2869cf7caa69d2069  %s\n' "$fixture" | sha256sum -c -
offline before
if grep -Fxq "package:$lab" proof/v6-packages-before.log; then
  echo "Lab requires a fresh install" >&2
  exit 1
fi
"$adb" install "$apk" |& tee proof/v6-lab-install.log
grep -Fxq Success proof/v6-lab-install.log
"$adb" shell dumpsys package "$lab" > proof/v6-lab-installed.log
grep -F 'versionCode=20100' proof/v6-lab-installed.log
grep -F 'primaryCpuAbi=x86_64' proof/v6-lab-installed.log
apk_path=$("$adb" shell pm path "$lab" | tr -d '\r' | sed -n 's/^package:\(.*\/base\.apk\)$/\1/p')
test -n "$apk_path"
local_sha=$(sha256sum "$apk" | cut -d ' ' -f1)
device_sha=$("$adb" shell sha256sum "$apk_path" | cut -d ' ' -f1)
test "$local_sha" = "$device_sha"
printf 'Installed APK SHA256 %s\n' "$device_sha" | tee proof/v6-lab-digest.log
timeout 120 "$adb" shell am instrument -w \
  -e class app.umi.folio.V6ExternalSmokeTest \
  -e syntheticPng "$(base64 -w0 "$fixture")" \
  app.umi.folio.test/androidx.test.runner.AndroidJUnitRunner |& tee proof/v6-lab-smoke.log
grep -Eq '^OK \(1 test\)[[:space:]]*$' proof/v6-lab-smoke.log
"$adb" logcat -d -s FolioExternalV6:I > proof/v6-lab-result.log
grep -F "VISIBLE_RESULT 库存12.4万元 package=$lab" proof/v6-lab-result.log
"$adb" shell run-as app.umi.folio test -s cache/proof/qingmiao-v6-lab-result.png
offline after
