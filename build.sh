#!/bin/bash
# Build ZoRig manual tanpa Gradle (pola zomulti).
set -e
cd "$(dirname "$0")"
TOOLS=../zoplay-android/tools
export JAVA_HOME=$PWD/$TOOLS/jdk
export PATH=$JAVA_HOME/bin:$PATH
BT=$PWD/$TOOLS/sdk/build-tools/34.0.0
AJ=$PWD/$TOOLS/sdk/platforms/android-34/android.jar
mkdir -p build/gen build/dex
rm -f build/res.zip build/unsigned.apk build/aligned.apk
$BT/aapt2 compile --dir app/src/main/res -o build/res.zip
$BT/aapt2 link -o build/unsigned.apk --manifest app/src/main/AndroidManifest.xml \
  -I $AJ --java build/gen -A app/src/main/assets build/res.zip
$TOOLS/kotlinc/bin/kotlinc -classpath $AJ -d build/classes.jar \
  app/src/main/java/com/zoxua/zorig/Main.kt \
  app/src/main/java/com/zoxua/zorig/Updater.kt \
  build/gen/com/zoxua/zorig/R.java
rm -f build/dex/classes.dex
$BT/d8 --lib $AJ --output build/dex build/classes.jar $TOOLS/kotlinc/lib/kotlin-stdlib.jar 2>/dev/null
(cd build/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
if [ ! -f build/zorig.keystore ]; then
  keytool -genkeypair -keystore build/zorig.keystore -storepass android -keypass android \
    -alias zorig -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=ZoRig, O=Zoxua, C=ID" >/dev/null 2>&1
fi
mkdir -p ~/workspace/your_files
$BT/apksigner sign --ks build/zorig.keystore --ks-pass pass:android \
  --key-pass pass:android --out ~/workspace/your_files/ZoRig.apk build/aligned.apk
$BT/apksigner verify --verbose ~/workspace/your_files/ZoRig.apk | head -5
echo "--- badging ---"
$BT/aapt2 dump badging ~/workspace/your_files/ZoRig.apk | head -8
ls -la ~/workspace/your_files/ZoRig.apk
sha256sum ~/workspace/your_files/ZoRig.apk
