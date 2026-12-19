#!/bin/bash
# CadViewer 手工构建流水线（无需 Gradle / Android Studio）
# aapt2 compile/link -> javac -> d8 -> 组装 APK(dex + assets + .so) -> zipalign -> apksigner
#
# 依赖：JDK 17、Android SDK（build-tools 34.x + platforms/android-34）、python3
# 可用环境变量覆盖：
#   ANDROID_HOME / ANDROID_SDK_ROOT  Android SDK 根目录（二选一）
#   BUILD_TOOLS_VERSION              默认 34.0.0（找不到时自动挑 34.* 最新）
#   ANDROID_JAR                      默认 $ANDROID_HOME/platforms/android-34/android.jar
#   KEYSTORE                         默认 $BUILD/debug.keystore（不存在时用 keytool 自动生成）
#   KS_PASS / KS_ALIAS               默认 android / androiddebugkey
#   OUT                              默认 $ROOT/CadViewer.apk
#   BUILD                            默认 $ROOT/build（中间产物目录）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/app/src/main"
BUILD="${BUILD:-$ROOT/build}"
OUT="${OUT:-$ROOT/CadViewer.apk}"
MIN_SDK="${MIN_SDK:-24}"
TARGET_SDK="${TARGET_SDK:-34}"

# ---- 定位 Android SDK ----
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    echo "错误：未找到 Android SDK，请设置 ANDROID_HOME 或 ANDROID_SDK_ROOT" >&2
    exit 1
fi
BT_VER="${BUILD_TOOLS_VERSION:-34.0.0}"
BT="$SDK/build-tools/$BT_VER"
if [ ! -x "$BT/aapt2" ]; then
    # 退而求其次：挑 build-tools 下 34.* 的最新版本
    BT="$(ls -d "$SDK"/build-tools/34.* 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -z "$BT" ] || [ ! -x "$BT/aapt2" ]; then
    echo "错误：未找到 build-tools 34.x，请安装后重试（sdkmanager 'build-tools;34.0.0'）" >&2
    exit 1
fi
JAR="${ANDROID_JAR:-$SDK/platforms/android-$TARGET_SDK/android.jar}"
if [ ! -f "$JAR" ]; then
    echo "错误：未找到 $JAR，请安装 platforms;android-$TARGET_SDK" >&2
    exit 1
fi

# ---- 签名配置：未提供 keystore 时自动生成一个本地 debug keystore（不随仓库分发） ----
KEYSTORE="${KEYSTORE:-$BUILD/debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KS_ALIAS="${KS_ALIAS:-androiddebugkey}"

mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"
if [ ! -f "$KEYSTORE" ]; then
    echo "[0/7] 生成临时 debug keystore: $KEYSTORE"
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -v -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CadViewer Debug, OU=Dev, O=CadViewer, C=CN" >/dev/null 2>&1
fi

cd "$ROOT"
rm -rf "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/base.apk" \
       "$BUILD/unsigned.apk" "$BUILD/aligned.apk" "$BUILD/res.zip"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "[1/7] aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$BUILD/res.zip"

echo "[2/7] aapt2 link (含 assets)"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$JAR" \
    --manifest "$SRC/AndroidManifest.xml" \
    -R "$BUILD/res.zip" \
    -A "$SRC/assets" \
    --java "$BUILD/gen" --auto-add-overlay \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK"

echo "[3/7] javac"
find "$BUILD/gen" "$SRC/java" -name "*.java" > "$BUILD/sources.txt"
javac -source 8 -target 8 -encoding UTF-8 -classpath "$JAR" \
    -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "[4/7] d8"
find "$BUILD/classes" -name "*.class" > "$BUILD/classes.txt"
"$BT/d8" --lib "$JAR" --release --output "$BUILD/dex" @"$BUILD/classes.txt"

echo "[5/7] 组装 APK（classes.dex + assets + lib/arm64-v8a/*.so）"
python3 - "$BUILD/base.apk" "$BUILD/unsigned.apk" "$BUILD/dex/classes.dex" \
        "$SRC/jniLibs/arm64-v8a" <<'PY'
import os, sys, zipfile
base, out, dex, sodir = sys.argv[1:5]
# v1.19.0：压缩级别 6→9（Python zlib 最高档），对 .so/assets 无损再压约 5%。
# 注意：保持压缩 + Manifest 的 extractNativeLibs="true" 一致；若改为 false，
#       需把 .so 以 ZIP_STORED 写入并 4K 对齐（见 README「已知优化项」）。
with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    zout.write(dex, "classes.dex")
    for f in sorted(os.listdir(sodir)):
        if f.endswith(".so"):
            zout.write(os.path.join(sodir, f), "lib/arm64-v8a/" + f)
print("  classes.dex + %d 个 .so 已加入" % len([f for f in os.listdir(sodir) if f.endswith(".so")]))
PY

echo "[6/7] zipalign"
"$BT/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[7/7] apksigner"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" \
    --ks-key-alias "$KS_ALIAS" \
    --out "$OUT" "$BUILD/aligned.apk"

echo ""
echo "构建完成: $OUT"
if [ -x "$BT/aapt" ]; then
    "$BT/aapt" dump badging "$OUT" | head -3
fi
