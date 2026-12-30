#!/usr/bin/env bash
# 素笺 · 一键构建脚本（零 Gradle；唯一第三方运行时 = ONNX Runtime，仅手写识别本地推理用）
# 流程: aapt2 compile -> aapt2 link(含 assets) -> javac(-source 8 -target 8) -> D8(含 ORT) -> 打包+zipalign 等价 -> apksig(v3)
# 依赖: JBR(DevEco Studio 自带) + tools/dl/{android-all.jar,r8.jar,apksig.jar,ort-android.aar} + tools/bt/aapt2.exe + python
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/android/app/src"
BUILD="$ROOT/android/build"
TOOLS="$ROOT/tools"
JBR="${JBR:-/d/APP/DevEco Studio/jbr/bin}"
JAVA="$JBR/java.exe"
JAVAC="$JBR/javac.exe"
KEYTOOL="$JBR/keytool.exe"
ORT_AAR="$TOOLS/dl/ort-android.aar"
ORT_VERSION="1.18.0"
ORT_URL_CN="https://maven.aliyun.com/repository/public/com/microsoft/onnxruntime/onnxruntime-android/${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.aar"
ORT_URL="https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.aar"
AAPT2="$TOOLS/bt/aapt2.exe"
ANDROID_JAR="$TOOLS/dl/android-all.jar"
R8_JAR="$TOOLS/dl/r8.jar"
APKSIG_JAR="$TOOLS/dl/apksig.jar"
KS="$ROOT/android/keystore/sujian.p12"
KS_PASS="sujian2026"
KS_ALIAS="sujian"
NAME="sujian-1.9.1"
OUT="$BUILD/$NAME.apk"

echo "==> 0/6 清理并准备目录"
rm -rf "$BUILD"
mkdir -p "$BUILD/res" "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/signer" "$BUILD/ort" "$ROOT/android/keystore"

echo "==> 0/6 准备 ONNX Runtime (只取 classes.jar + arm64-v8a 的 .so)"
if [ ! -f "$ORT_AAR" ]; then
    echo "    未找到 $ORT_AAR，尝试下载 ONNX Runtime Android ${ORT_VERSION}（约 24MB）…"
    curl -fL --retry 2 -o "$ORT_AAR" "$ORT_URL_CN" || curl -fL --retry 2 -o "$ORT_AAR" "$ORT_URL"
fi
if [ ! -f "$ORT_AAR" ]; then
    echo "    下载失败：请手动把 onnxruntime-android-${ORT_VERSION}.aar 放到 tools/dl/ort-android.aar" >&2
    exit 1
fi
unzip -o -q "$ORT_AAR" classes.jar 'jni/arm64-v8a/*' -d "$BUILD/ort"
ORT_JAR="$BUILD/ort/classes.jar"
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) ORT_JAR_WIN="$(cygpath -m "$ORT_JAR")"; ANDROID_JAR_WIN="$(cygpath -m "$ANDROID_JAR")"; CPSEP=';' ;;
    *) ORT_JAR_WIN="$ORT_JAR"; ANDROID_JAR_WIN="$ANDROID_JAR"; CPSEP=':' ;;
esac

echo "==> 1/6 aapt2 compile"
"$AAPT2" compile --dir "$SRC/res" -o "$BUILD/res.zip"

echo "==> 2/6 aapt2 link（含 assets：OCR 模型与词典、手写楷体字体）"
"$AAPT2" link -o "$BUILD/base.apk" \
    -I "$ANDROID_JAR" \
    -A "$SRC/assets" \
    --manifest "$SRC/AndroidManifest.xml" \
    --java "$BUILD/gen" \
    "$BUILD/res.zip" \
    --min-sdk-version 29 --target-sdk-version 35 \
    --version-code 194 --version-name 1.9.4 \
    --auto-add-overlay

echo "==> 3/6 javac (source/target 8)"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -nowarn \
    -cp "${ANDROID_JAR_WIN}${CPSEP}${ORT_JAR_WIN}" -d "$BUILD/classes" \
    $(find "$SRC/com" "$BUILD/gen" -name '*.java')

echo "==> 4/6 D8 (--min-api 29，含 ONNX Runtime 类)"
"$JAVA" -cp "$R8_JAR" com.android.tools.r8.D8 \
    --min-api 29 --lib "$ANDROID_JAR" \
    --output "$BUILD/dex" \
    $(find "$BUILD/classes" -name '*.class') \
    "$ORT_JAR"

echo "==> 5/6 打包 classes.dex + 原生库 + 对齐"
(cd "$ROOT" && python tools/pack_apk.py "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/unsigned.apk" "$BUILD/ort/jni")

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
