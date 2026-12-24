#!/usr/bin/env bash
# 素笺 · 一键构建脚本（零 Gradle，零第三方依赖）
# 流程: aapt2 compile -> aapt2 link -> javac(-source 8 -target 8) -> D8 -> 打包+zipalign 等价 -> apksig(v3)
# 依赖: JBR(DevEco Studio 自带) + tools/dl/{android-all.jar,r8.jar,apksig.jar} + tools/bt/aapt2.exe + python
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/android/app/src"
BUILD="$ROOT/android/build"
TOOLS="$ROOT/tools"
JBR="${JBR:-/d/APP/DevEco Studio/jbr/bin}"
JAVA="$JBR/java.exe"
JAVAC="$JBR/javac.exe"
KEYTOOL="$JBR/keytool.exe"
AAPT2="$TOOLS/bt/aapt2.exe"
ANDROID_JAR="$TOOLS/dl/android-all.jar"
R8_JAR="$TOOLS/dl/r8.jar"
APKSIG_JAR="$TOOLS/dl/apksig.jar"
KS="$ROOT/android/keystore/sujian.p12"
KS_PASS="sujian2026"
KS_ALIAS="sujian"
NAME="sujian-1.2.1"
OUT="$BUILD/$NAME.apk"

echo "==> 0/6 清理并准备目录"
rm -rf "$BUILD"
mkdir -p "$BUILD/res" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/signer" "$ROOT/android/keystore"

echo "==> 1/6 aapt2 compile"
"$AAPT2" compile --dir "$SRC/res" -o "$BUILD/res.zip"

echo "==> 2/6 aapt2 link"
"$AAPT2" link -o "$BUILD/base.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$SRC/AndroidManifest.xml" \
    --java "$BUILD/gen" \
    "$BUILD/res.zip" \
    --min-sdk-version 29 --target-sdk-version 35 \
    --version-code 121 --version-name 1.2.1 \
    --auto-add-overlay

echo "==> 3/6 javac (source/target 8)"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
    -cp "$ANDROID_JAR" -d "$BUILD/classes" \
    $(find "$SRC/com" "$BUILD/gen" -name '*.java')

echo "==> 4/6 D8 (--min-api 29)"
"$JAVA" -cp "$R8_JAR" com.android.tools.r8.D8 \
    --min-api 29 --lib "$ANDROID_JAR" \
    --output "$BUILD/dex" \
    $(find "$BUILD/classes" -name '*.class')

echo "==> 5/6 打包 classes.dex + 对齐"
(cd "$ROOT" && python tools/pack_apk.py "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/unsigned.apk")

echo "==> 6/6 签名 (apksig v2/v3)"
if [ ! -f "$KS" ]; then
    "$KEYTOOL" -genkeypair -keystore "$KS" -storetype PKCS12 -alias "$KS_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -dname "CN=Sujian, OU=Note, O=Sujian, L=Hangzhou, ST=Zhejiang, C=CN" >/dev/null 2>&1
fi
"$JAVAC" -encoding UTF-8 -nowarn -cp "$APKSIG_JAR" -d "$BUILD/signer" \
    "$TOOLS/SignApk.java" "$TOOLS/VerifyApk.java"
CP_SIGN="$(cygpath -m "$APKSIG_JAR");$(cygpath -m "$BUILD/signer")"
"$JAVA" -cp "$CP_SIGN" SignApk \
    "$BUILD/unsigned.apk" "$OUT" "$KS" "$KS_PASS" "$KS_ALIAS" "$KS_PASS" SUJIAN
"$JAVA" -cp "$CP_SIGN" VerifyApk "$OUT"

echo "==> 完成: $OUT"
ls -la "$OUT"
