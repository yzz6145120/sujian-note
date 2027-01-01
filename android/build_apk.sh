#!/usr/bin/env bash
# 素笺 · 一键构建脚本（零 Gradle；唯一第三方运行时 = ONNX Runtime，仅手写识别本地推理用）
# 流程: aapt2 compile -> aapt2 link(含 assets) -> javac(-source 8 -target 8) -> D8(含 ORT) -> 打包+zipalign 等价 -> apksig(v3)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/android/app/src"
BUILD="$ROOT/android/build"
TOOLS="$ROOT/tools"
UNAME_S="$(uname -s)"
case "$UNAME_S" in
    MINGW*|MSYS*|CYGWIN*) WIN=1 ;;
    *) WIN=0 ;;
esac
if [ "$WIN" = "1" ]; then EXE=".exe"; else EXE=""; fi

# JDK：优先 $JBR（可含 bin/ 或不含），否则找 PATH 上的 javac
if [ -n "${JBR:-}" ] && [ -x "$JBR/javac$EXE" ]; then JDK="$JBR"
elif [ -n "${JBR:-}" ] && [ -x "$JBR/bin/javac$EXE" ]; then JDK="$JBR/bin"
elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac$EXE" ]; then JDK="$JAVA_HOME/bin"
elif [ -x "/d/APP/DevEco Studio/jbr/bin/javac.exe" ]; then JDK="/d/APP/DevEco Studio/jbr/bin"
else JDK="$(dirname "$(command -v javac)")"; fi
JAVA="$JDK/java$EXE"
JAVAC="$JDK/javac$EXE"
KEYTOOL="$JDK/keytool$EXE"

ORT_AAR="$TOOLS/dl/ort-android.aar"
ORT_VERSION="1.18.0"
ORT_URL_CN="https://maven.aliyun.com/repository/public/com/microsoft/onnxruntime/onnxruntime-android/${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.aar"
ORT_URL="https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/${ORT_VERSION}/onnxruntime-android-${ORT_VERSION}.aar"
if [ -f "$TOOLS/bt/aapt2.exe" ]; then AAPT2="$TOOLS/bt/aapt2.exe"; else AAPT2="$TOOLS/bt/aapt2"; fi
if [ -f "$TOOLS/dl/android-all.jar" ]; then ANDROID_JAR="$TOOLS/dl/android-all.jar"; else ANDROID_JAR="$TOOLS/platform/android-35/android.jar"; fi
R8_JAR="$TOOLS/dl/r8.jar"
APKSIG_JAR="$TOOLS/dl/apksig.jar"
KS="$ROOT/android/keystore/sujian.p12"
KS_PASS="sujian2026"
KS_ALIAS="sujian"
VER_CODE="1110"
VER_NAME="1.11.0"
NAME="sujian-${VER_NAME}"
OUT="$BUILD/$NAME.apk"

mpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }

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
if [ "$WIN" = "1" ]; then CPSEP=';'; else CPSEP=':'; fi
ORT_JAR_WIN="$(mpath "$ORT_JAR")"; ANDROID_JAR_WIN="$(mpath "$ANDROID_JAR")"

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
    --version-code "$VER_CODE" --version-name "$VER_NAME" \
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
CP_SIGN="$(mpath "$APKSIG_JAR")${CPSEP}$(mpath "$BUILD/signer")"
"$JAVA" -cp "$CP_SIGN" SignApk \
    "$BUILD/unsigned.apk" "$OUT" "$KS" "$KS_PASS" "$KS_ALIAS" "$KS_PASS" SUJIAN
"$JAVA" -cp "$CP_SIGN" VerifyApk "$OUT"

echo "==> 完成: $OUT"
ls -la "$OUT"
