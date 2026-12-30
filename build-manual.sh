#!/bin/bash
# Manual APK build (Gradle daemon cannot run in this VM; normal machines: ./gradlew :app:assembleDebug)
set -e
cd "$(dirname "$0")"
export JAVA_HOME=$PWD/tools/jdk-17.0.21.1+2
export PATH=$JAVA_HOME/bin:$PATH
SDK=$PWD/tools/sdk; BT=$SDK/build-tools/34.0.0; AJ=$SDK/platforms/android-34/android.jar
OUT=$PWD/app/build/manual; rm -rf $OUT; mkdir -p $OUT/compiled $OUT/gen $OUT/classes
# compile resources (app + libraries)
i=0
for d in app/src/main/res tools/aar/*/res; do
  [ -d "$d" ] || continue
  i=$((i+1)); mkdir -p $OUT/compiled/$i
  $BT/aapt2 compile --dir "$d" -o $OUT/compiled/$i/
done
PKGS=$(grep -hoE 'package="[^"]+"' tools/aar/*/AndroidManifest.xml | sed 's/package="//;s/"//' | sort -u | paste -sd: -)
# RELEASE build by default: NOT debuggable, signed with the EVP release key
# (Play Protect blocks/fails debuggable debug APKs at install).
# DEBUG=1 restores the old debuggable debug-signed build for Revyl only.
if [ "${DEBUG:-0}" = "1" ]; then
  sed 's|<application |<application android:debuggable="true" |' app/src/main/AndroidManifest.xml > $OUT/AndroidManifest.xml
else
  cp app/src/main/AndroidManifest.xml $OUT/AndroidManifest.xml
  grep -q 'debuggable' $OUT/AndroidManifest.xml && { echo "ERROR: release manifest is debuggable"; exit 1; } || true
fi
$BT/aapt2 link -o $OUT/app-unsigned.apk -I $AJ --manifest $OUT/AndroidManifest.xml \
  --java $OUT/gen --extra-packages "$PKGS" --auto-add-overlay \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 7 --version-name 0.04.5 \
  $OUT/compiled/1/*.flat $(for f in $(find $OUT/compiled -mindepth 2 -name '*.flat' | grep -v '/compiled/1/'); do echo -R $f; done)
# classpath
CP=$AJ
for j in tools/aar/*/classes.jar tools/deps/*.jar; do
  case "$j" in *kotlin-stdlib-1.7.10*) continue;; esac
  CP="$CP:$PWD/$j"
done
# compile R.java + kotlin sources
find $OUT/gen -name "*.java" > $OUT/sources.txt
$JAVA_HOME/bin/javac -cp $AJ -d $OUT/classes @$OUT/sources.txt
tools/kotlinc/bin/kotlinc -cp "$CP:$OUT/classes" -d $OUT/classes app/src/main/java/com/evpmedia/android/*.kt
# dex
DEXIN=""
for j in tools/aar/*/classes.jar tools/deps/*.jar; do
  case "$j" in *kotlin-stdlib-1.7.10*|*kotlin-stdlib-jdk8*|*annotations-13.0*|*checker-qual*|*error_prone*|*jsr305*|*listenablefuture-1.0*|*failureaccess*) continue;; esac
  DEXIN="$DEXIN $PWD/$j"
done
(cd $OUT/classes && zip -qr $OUT/app-classes.jar .) && $BT/d8 --min-api 26 --lib $AJ --output $OUT $OUT/app-classes.jar $DEXIN
cd $OUT && zip -q app-unsigned.apk classes*.dex && cd - >/dev/null
# libVLC native libraries: arm64-v8a default; ABI=armeabi-v7a for 32-bit phones;
# ABI=arm64-v8a,armeabi-v7a for one universal APK; ABI=all adds x86 too.
ABI=${ABI:-arm64-v8a}
mkdir -p $OUT/native/lib
if [ "$ABI" = "all" ]; then
  cp -a tools/aar/libvlc-all-3.6.5/jni/. $OUT/native/lib/
else
  # ABI may be a comma list, e.g. ABI=arm64-v8a,armeabi-v7a (universal APK)
  for a in $(echo "$ABI" | tr ',' ' '); do
    mkdir -p $OUT/native/lib/$a
    cp -a tools/aar/libvlc-all-3.6.5/jni/$a/. $OUT/native/lib/$a/
  done
fi
cp -a tools/aar/libvlc-all-3.6.5/assets $OUT/native/assets
(cd $OUT/native && zip -qr $OUT/app-unsigned.apk lib assets)
$BT/zipalign -f 4 $OUT/app-unsigned.apk $OUT/app-aligned.apk
mkdir -p app/build/outputs/apk/debug
OUTAPK=${OUTAPK:-app/build/outputs/apk/debug/EVP-Media-Android-v0.04.5-arm64.apk}
mkdir -p "$(dirname "$OUTAPK")"
if [ "${DEBUG:-0}" = "1" ]; then
  if [ ! -f tools/debug.keystore ]; then
    $JAVA_HOME/bin/keytool -genkeypair -keystore tools/debug.keystore -storepass android -keypass android \
      -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=EVP Media Debug" >/dev/null 2>&1
  fi
  $BT/apksigner sign --ks tools/debug.keystore --ks-pass pass:android --key-pass pass:android \
    --out "$OUTAPK" $OUT/app-aligned.apk
else
  # Release key: created once, kept locally (tools/release.keystore +
  # tools/release-signing.properties). NEVER upload these to GitHub;
  # losing them means future updates cannot install over this build.
  if [ ! -f tools/release.keystore ]; then
    RP=$(head -c 24 /dev/urandom | base64 | tr -d '/+=')
    printf 'storePassword=%s\nkeyPassword=%s\nkeyAlias=evpmedia\n' "$RP" "$RP" > tools/release-signing.properties
    chmod 600 tools/release-signing.properties
    $JAVA_HOME/bin/keytool -genkeypair -keystore tools/release.keystore -storepass "$RP" -keypass "$RP" \
      -alias evpmedia -keyalg RSA -keysize 4096 -validity 10000 \
      -dname "CN=Mohammad Arafat, O=EVP Media" >/dev/null 2>&1
    chmod 600 tools/release.keystore
  fi
  RP=$(sed -n 's/^storePassword=//p' tools/release-signing.properties)
  $BT/apksigner sign --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --ks tools/release.keystore --ks-pass "pass:$RP" --key-pass "pass:$RP" \
    --ks-key-alias evpmedia --out "$OUTAPK" $OUT/app-aligned.apk
fi
$BT/apksigner verify --print-certs "$OUTAPK" | head -3
ls -lh "$OUTAPK"
ls -lh app/build/outputs/apk/debug/
