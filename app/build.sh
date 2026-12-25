#!/bin/sh
# Build the NU300 AirPlay 2 receiver app (net.root2.airplay, versionCode 2+).
# Usage: ./build.sh <versionCode> <versionName>
# Signing keys: $NU300_CERT_DIR (platform.pk8, platform.x509.pem); never in this repository.
# Needs ../build/jniLibs/armeabi-v7a/libshairport_sync.so (docker build --target jnilibs, see ../Dockerfile).
# No versionCode/versionName in the manifest: a fixed value there overrides aapt2 --version-code.
set -eu
VC=${1:?versionCode}
VN=${2:?versionName}
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(dirname "$HERE")
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
export PATH="$JAVA_HOME/bin:$PATH"
SDK=/opt/homebrew/share/android-commandlinetools
BT=$SDK/build-tools/34.0.0
ANDROID_JAR=$SDK/platforms/android-34/android.jar
CERT=${NU300_CERT_DIR:?set it to the directory with platform.pk8 and platform.x509.pem}
LIB=$ROOT/build/jniLibs/armeabi-v7a/libshairport_sync.so
OUT=$HERE/out
# Check every input before touching the output; APKs built earlier are kept.
for f in "$LIB" "$CERT/platform.pk8" "$CERT/platform.x509.pem" "$ANDROID_JAR" "$BT/apksigner" "$JAVA_HOME/bin/javac"; do
  test -f "$f" || { echo "missing: $f" >&2; exit 1; }
done
rm -rf "$OUT/classes" "$OUT/dex" "$OUT/stage" "$OUT/base.apk" "$OUT/aligned.apk"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/stage/lib/armeabi-v7a"

# Device rules (Android 7.0 / API 24, d8 8.2): no lambdas, method references or anonymous classes.
if grep -rnE --include='*.java' '[^-]->|::[a-zA-Z]|java\.util\.Base64' "$HERE/java"; then echo "LINT: lambda / method reference / Base64"; exit 1; fi
if grep -rnE --include='*.java' 'new[[:space:]]+[A-Za-z_.<>]+\([^;{]*\)[[:space:]]*\{[[:space:]]*$' "$HERE/java"; then echo "LINT: anonymous class"; exit 1; fi

javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$ANDROID_JAR" -d "$OUT/classes" \
  $(find "$HERE/java" -name '*.java' ! -name '._*')
test -f "$OUT/classes/net/root2/airplay/Engine.class"
# javac makes Outer$1 for a private nested class without an explicit constructor; d8 8.2 crashes on it.
if ls "$OUT/classes/net/root2/airplay/" | grep -E '\$[0-9]+\.class$'; then echo "LINT: give the private nested class an explicit constructor"; exit 1; fi
"$BT/d8" --release --min-api 24 --lib "$ANDROID_JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class' ! -name '._*')
test ! -f "$OUT/dex/classes2.dex"

"$BT/aapt2" link -o "$OUT/base.apk" --manifest "$HERE/AndroidManifest.xml" -I "$ANDROID_JAR" \
  --min-sdk-version 24 --target-sdk-version 24 --version-code "$VC" --version-name "$VN"
cp "$OUT/dex/classes.dex" "$OUT/stage/classes.dex"
cp "$LIB" "$OUT/stage/lib/armeabi-v7a/"
(cd "$OUT/stage" && zip -q "$OUT/base.apk" classes.dex lib/armeabi-v7a/libshairport_sync.so)
"$BT/zipalign" -p -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
APK=$OUT/nu300-airplay-v$VC-platform.apk
"$BT/apksigner" sign --key "$CERT/platform.pk8" --cert "$CERT/platform.x509.pem" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$APK" | grep -i 'SHA-256 digest'
"$BT/aapt2" dump badging "$APK" | grep -E '^(package|sdkVersion|native-code)'
unzip -l "$APK" | grep -E 'classes.dex|libshairport'
ls -la "$APK"; shasum -a 256 "$APK"
echo "OK $APK"
