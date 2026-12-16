#!/usr/bin/env bash
# Execute from android/. Usage: bash ci/v6/replay.sh release /path/app.apk /path/ort.jar /path/out /path/images/*.png
set -euo pipefail
variant=$1
apk=$2
ort=$3
out=$4
shift 4
case "$variant" in debug|release) ;; *) echo 'Use debug or release' >&2; exit 2;; esac
echo "e0ab4a1af57d2da09097202f2dfd691e390c82e81183314788ccde4cf7c3cc38  $ort" | sha256sum -c -
python3 ci/v6/apk.py "$apk" "$out/assets"
gradle=${GRADLE_USER_HOME:-$HOME/.gradle}
kotlin=$(find "$gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.1.20" -name 'kotlin-stdlib-2.1.20.jar' -print -quit)
test -s "$kotlin"
classes=app/build/tmp/kotlin-classes/$variant
test -s "$classes/app/umi/folio/V6Core.class"
cp="$out:$ort:$kotlin:$ANDROID_HOME/platforms/android-35/android.jar:$classes"
javac -cp "$cp" -d "$out" ci/v6/Replay.java
java -Xmx192m -cp "$cp" app.umi.folio.Replay "$out/assets" "$@" > "$out/corpus.tsv"
