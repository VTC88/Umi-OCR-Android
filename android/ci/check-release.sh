#!/usr/bin/env bash
# Run in android/. Checks the exact distributable configuration, not a lab APK.
set -euo pipefail
apk="${1:-app/build/outputs/apk/release/app-release-unsigned.apk}"
test -s "$apk"
tools="${ANDROID_HOME:?SDK path required}/build-tools/35.0.0"
out=$(mktemp -d)
trap 'rm -rf -- "$out"' EXIT
"$tools/aapt2" dump badging "$apk" > "$out/badging"
"$tools/aapt2" dump permissions "$apk" > "$out/permissions"
"$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml > "$out/manifest"
grep -F "package: name='app.umi.qingmiao' versionCode='20100' versionName='2.1.0'" "$out/badging"
grep -E "^(minSdkVersion|sdkVersion):'26'" "$out/badging"
grep -F "targetSdkVersion:'35'" "$out/badging"
grep -F "application-label:'轻描'" "$out/badging"
grep -F "launchable-activity: name='app.umi.folio.DeskActivity'" "$out/badging"
grep -F 'app.umi.qingmiao.captures' "$out/manifest"
if grep -E 'android:(debuggable|testOnly)|JourneyFixtureProvider|app\.umi\.folio\.qingmiao\.' "$out/manifest" ||
   grep -E 'android\.permission\.(INTERNET|ACCESS_NETWORK_STATE|CAMERA|MANAGE_EXTERNAL_STORAGE)' "$out/permissions"; then
  echo "Unexpected test flag, authority or permission in release" >&2
  exit 1
fi
"$tools/zipalign" -c -P 16 4 "$apk"
unset PYTHONOPTIMIZE
python3 ci/v6/apk.py "$apk" "$out/assets"
python3 - "$apk" <<'PY'
import struct, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    entries = z.namelist()
    assert len(entries) == len(set(entries))
    libs = sorted(n for n in entries if n.startswith('lib/') and n.endswith('.so'))
    assert libs == ['lib/arm64-v8a/' + name for name in (
        'libmlkit_google_ocr_pipeline.so', 'libonnxruntime.so', 'libonnxruntime4j_jni.so')], libs
    for name in libs:
        assert z.getinfo(name).compress_type == zipfile.ZIP_DEFLATED, name
        data = z.read(name)
        assert data[:6] == b'\x7fELF\x02\x01' and struct.unpack_from('<H', data, 18)[0] == 183
        pos = struct.unpack_from('<Q', data, 32)[0]
        step, count = struct.unpack_from('<HH', data, 54)
        alignment = [struct.unpack_from('<Q', data, p + 48)[0]
                     for p in range(pos, pos + count * step, step)
                     if struct.unpack_from('<I', data, p)[0] == 1]
        assert alignment and min(alignment) >= 16384, (name, alignment)
        print(name, 'LOAD alignment:', alignment)
    for script in ('Latn', 'Hani'):
        assert any(n.startswith('assets/mlkit-google-ocr-models/') and
                   n.endswith('/' + script + '_ctc/optical/conv_model.fb') for n in entries)
PY
sha256sum "$apk"
