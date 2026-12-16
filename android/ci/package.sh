#!/usr/bin/env bash
# Run from android/. This examines the APK rather than trusting source permissions.
set -euo pipefail
mkdir -p proof
tools="$ANDROID_HOME/build-tools/35.0.0"
apk=app/build/outputs/apk/debug/app-debug.apk
test -s "$apk"
"$tools/apksigner" verify --verbose --print-certs "$apk" | tee proof/signature.log
"$tools/aapt2" dump badging "$apk" > proof/badging.log
"$tools/aapt2" dump permissions "$apk" | tee proof/permissions.log
"$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml > proof/manifest.log
grep -q "package: name='app.umi.folio'" proof/badging.log
grep -Eq "^(minSdkVersion|sdkVersion):'26'" proof/badging.log
grep -q "targetSdkVersion:'35'" proof/badging.log
if grep -Eq 'android.permission.(INTERNET|ACCESS_NETWORK_STATE)' proof/permissions.log; then
  echo 'Network permission in final manifest' >&2
  exit 1
fi
unzip -Z1 "$apk" > proof/files.log
grep -E '^lib/.+\.so$' proof/files.log | tee proof/abi.log
grep -q '^lib/arm64-v8a/' proof/abi.log
grep -q '^lib/x86_64/' proof/abi.log
grep -E '^assets/mlkit-google-ocr-models/' proof/files.log | tee proof/models.log
grep -q '/Hani_ctc/optical/conv_model.fb$' proof/models.log
grep -q '/Latn_ctc/optical/conv_model.fb$' proof/models.log
grep -q '/taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_engine.binarypb$' proof/models.log
grep -q '/taser_tflite_gocrlatin_mbv2_scriptid_aksara_layout_gcn_mobile_engine.binarypb$' proof/models.log
grep -F 'com.google.mlkit:text-recognition-chinese:16.0.1' proof/dependencies.log
grep -F 'com.google.mlkit:text-recognition:16.0.1' proof/dependencies.log
grep -F 'com.microsoft.onnxruntime:onnxruntime-android:1.23.2' proof/dependencies.log
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  grep -Fxq "lib/$abi/libonnxruntime.so" proof/abi.log
  grep -Fxq "lib/$abi/libonnxruntime4j_jni.so" proof/abi.log
done
python3 - "$apk" <<'PY' | tee proof/accuracy-assets.log
import hashlib, sys, zipfile
expected = {
    'rec-v4.onnx': '48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b',
    'labels.utf8': '28b2362ad4ab2dc38769aa72feb535e3a9ddb3fd2a7585a05920e6393b1dc7f7',
}
with zipfile.ZipFile(sys.argv[1]) as z:
    names = [p.removeprefix('assets/ocr/') for p in z.namelist() if p.startswith('assets/ocr/')]
    wanted = [*expected, 'NOTICE.md', 'Apache-2.0.license', 'ORT-LICENSE.license',
              'ORT-ThirdPartyNotices.license']
    if sorted(names) != sorted(wanted):
        raise SystemExit('Missing or unexpected proofreading asset')
    for name in names:
        data = z.read('assets/ocr/' + name)
        sha = hashlib.sha256(data).hexdigest()
        if not data or name in expected and sha != expected[name]:
            raise SystemExit('Invalid proofreading asset: ' + name)
        if name == 'labels.utf8' and len(data.decode('utf-8').split('\n')) != 6623:
            raise SystemExit('Unexpected alphabet size')
        print(name, len(data), sha)
PY
"$tools/zipalign" -c -P 16 -v 4 "$apk" > proof/alignment.log
python3 - "$apk" <<'PY' | tee proof/native.log
import io, struct, sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    for path in z.namelist():
        if not (path.startswith(('lib/arm64-v8a/', 'lib/x86_64/')) and path.endswith('.so')):
            continue
        buf = z.read(path)
        assert buf[:6] == b'\x7fELF\x02\x01', path
        pos = struct.unpack_from('<Q', buf, 32)[0]
        step, n = struct.unpack_from('<HH', buf, 54)
        align = [struct.unpack_from('<Q',buf,p+48)[0] for p in range(pos,pos+n*step,step)
                 if struct.unpack_from('<I',buf,p)[0] == 1]
        assert align, path
        print(path, 'LOAD alignment:', align)
        if min(align) < 16384:
            print('::warning::16 KiB ELF unsupported by ' + path + '; not store-ready')
PY
sha256sum "$apk" | tee proof/apk.sha256
