#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../../../.."
source scripts/android-env.sh
serial=${1:?select isolated emulator}
[[ "$serial" = emulator-* && "$("$ADB" -s "$serial" shell getprop ro.hardware | tr -d '\r')" = ranchu ]]
testdir=system/memory/tests/personal-decisions
output=system/memory/out/tests/personal-source
mkdir -p "$output/classes" "$output/dex"
"$JDK/bin/javac" --release 17 -cp "$ANDROID_JAR" -d "$output/classes" "$testdir/Post.java"
"$TOOLS/d8" --min-api 36 --lib "$ANDROID_JAR" --output "$output/dex" "$output/classes/com/example/takudecisions/Post.class"
"$TOOLS/aapt2" link --manifest "$testdir/AndroidManifest.xml" -I "$ANDROID_JAR" -o "$output/source.apk"
(cd "$output/dex" && zip -q ../source.apk classes.dex)
"$TOOLS/apksigner" sign --ks system/memory/out/tests/untrusted.jks --ks-pass pass:development-only \
    --out "$output/test.apk" "$output/source.apk"
"$ADB" -s "$serial" install --no-incremental -g -r "$output/test.apk"
