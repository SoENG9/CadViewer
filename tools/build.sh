#!/bin/bash
# CadViewer 手工构建流水线（无需 Gradle / Android Studio）
# aapt2 compile/link -> javac -> d8 -> 组装 APK(dex + assets + .so) -> zipalign -> apksigner
#
# 依赖：JDK 17、Android SDK（build-tools 34.x + platforms/android-34）、python3
# 可用环境变量覆盖：
#   ANDROID_HOME / ANDROID_SDK_ROOT  Android SDK 根目录（二选一）
#   BUILD_TOOLS_VERSION              默认 34.0.0（找不到时自动挑 34.* 最新）
#   ANDROID_JAR                      默认 $ANDROID_HOME/platforms/android-34/android.jar
#   APP_PACKAGE                      默认 com.workbuddy.cadviewer（注入临时清单）
#   KEYSTORE                         默认 $BUILD/debug.keystore（不存在时用 keytool 自动生成）
#   KS_PASS / KEY_PASS / KS_ALIAS    默认 android / android / androiddebugkey
#   OUT                              默认 $ROOT/CadViewer.apk
#   BUILD                            默认 $ROOT/build（中间产物目录）
set -euo pipefail

# Git Bash / MSYS 下把路径统一成 C:/... 形式，原生 javac/aapt2/python 才认；
# Linux / macOS 没有 cygpath，原样返回。
wpath() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }

ROOT="$(wpath "$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)")"
SRC="$ROOT/app/src/main"
BUILD="$(wpath "${BUILD:-$ROOT/build}")"
OUT="$(wpath "${OUT:-$ROOT/CadViewer.apk}")"
MIN_SDK="${MIN_SDK:-24}"
TARGET_SDK="${TARGET_SDK:-34}"
APP_PACKAGE="${APP_PACKAGE:-com.workbuddy.cadviewer}"

# ---- 定位 Android SDK ----
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
    echo "错误：未找到 Android SDK，请设置 ANDROID_HOME 或 ANDROID_SDK_ROOT" >&2
    exit 1
fi
SDK="$(wpath "$SDK")"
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
JAR="$(wpath "${ANDROID_JAR:-$SDK/platforms/android-$TARGET_SDK/android.jar}")"
if [ ! -f "$JAR" ]; then
    echo "错误：未找到 $JAR，请安装 platforms;android-$TARGET_SDK" >&2
    exit 1
fi

# ---- 签名配置：未提供 keystore 时自动生成一个本地 debug keystore（不随仓库分发） ----
# 发布构建请通过环境变量传入 release keystore：
#   KEYSTORE=/path/release.keystore KS_PASS=... KEY_PASS=... KS_ALIAS=... ./tools/build.sh
KEYSTORE="$(wpath "${KEYSTORE:-$BUILD/debug.keystore}")"
KS_PASS="${KS_PASS:-android}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
KS_ALIAS="${KS_ALIAS:-androiddebugkey}"

mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"
if [ ! -f "$KEYSTORE" ]; then
    echo "[0/7] 生成临时 debug keystore: $KEYSTORE"
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -v -keystore "$KEYSTORE" -storepass "$KS_PASS" -keypass "$KEY_PASS" \
        -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CadViewer Debug, OU=Dev, O=CadViewer, C=CN" >/dev/null 2>&1
fi

cd "$ROOT"
rm -rf "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$BUILD/base.apk" \
       "$BUILD/unsigned.apk" "$BUILD/aligned.apk" "$BUILD/res.zip"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

# 源码清单不带 package（Gradle 要求 namespace 写在 build.gradle.kts），
# aapt2 需要一个带 package 的清单，这里生成一份临时副本并注入 APP_PACKAGE。
python3 - "$SRC/AndroidManifest.xml" "$BUILD/AndroidManifest.xml" "$APP_PACKAGE" <<'PY'
import sys
src, dst, pkg = sys.argv[1:4]
t = open(src, encoding="utf-8").read()
assert "<manifest " in t
t = t.replace("<manifest ", '<manifest package="%s" ' % pkg, 1)
open(dst, "w", encoding="utf-8", newline="\n").write(t)
PY
MANIFEST="$BUILD/AndroidManifest.xml"

# 清单里 extractNativeLibs 决定 .so 的打包方式，二者必须一致：
#   false -> ZIP_STORED（不压缩，zipalign -p 4 按 4K 页对齐，安装时免解压直接 mmap）
#   true  -> ZIP_DEFLATED（压缩，安装时解压到 /data）
EXTRACT_NATIVE="$(grep -oE 'android:extractNativeLibs="[a-z]+"' "$MANIFEST" | head -1 | cut -d'"' -f2 || true)"
EXTRACT_NATIVE="${EXTRACT_NATIVE:-true}"
echo "  extractNativeLibs=$EXTRACT_NATIVE"

echo "[1/7] aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$BUILD/res.zip"

echo "[2/7] aapt2 link (含 assets)"
"$BT/aapt2" link -o "$BUILD/base.apk" -I "$JAR" \
    --manifest "$MANIFEST" \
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
# Windows 的 build-tools 里 d8 / apksigner 只有 .bat 包装脚本
D8="$BT/d8"; [ -f "$D8" ] || D8="$BT/d8.bat"
"$D8" --lib "$JAR" --release --output "$BUILD/dex" @"$BUILD/classes.txt"

echo "[5/7] 组装 APK（classes.dex + assets + lib/arm64-v8a/*.so）"
python3 - "$BUILD/base.apk" "$BUILD/unsigned.apk" "$BUILD/dex/classes.dex" \
        "$SRC/jniLibs/arm64-v8a" "$EXTRACT_NATIVE" <<'PY'
import os, sys, zipfile
base, out, dex, sodir, extract = sys.argv[1:6]
store_so = (extract == "false")
# assets / res 始终压缩（level 9）；.so 按 extractNativeLibs 决定：
#   false -> ZIP_STORED 不压缩，交给后面的 zipalign -p 4 按页对齐（安装时免解压，APK 会变大）
#   true  -> ZIP_DEFLATED 压缩，安装时由系统解压到 /data
with zipfile.ZipFile(base) as zin, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zout:
    for it in zin.infolist():
        zout.writestr(it, zin.read(it.filename))
    zout.write(dex, "classes.dex")
    n = 0
    for f in sorted(os.listdir(sodir)):
        if not f.endswith(".so"):
            continue
        path = os.path.join(sodir, f)
        arc = "lib/arm64-v8a/" + f
        if store_so:
            zi = zipfile.ZipInfo.from_file(path, arc)
            zi.compress_type = zipfile.ZIP_STORED
            with open(path, "rb") as fh:
                zout.writestr(zi, fh.read())
        else:
            zout.write(path, arc)
        n += 1
print("  classes.dex + %d 个 .so 已加入（%s）" % (n, "未压缩，4K 对齐" if store_so else "压缩"))
PY

echo "[6/7] zipalign"
# -p 4：未压缩的 .so 按 4K 页对齐（extractNativeLibs=false 时必需）
"$BT/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[7/7] apksigner"
SIGNER="$BT/apksigner"; [ -f "$SIGNER" ] || SIGNER="$BT/apksigner.bat"
"$SIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$KS_PASS" \
    --key-pass "pass:$KEY_PASS" --ks-key-alias "$KS_ALIAS" \
    --out "$OUT" "$BUILD/aligned.apk"

echo ""
echo "构建完成: $OUT ($(wc -c < "$OUT") 字节)"
if [ -x "$BT/aapt" ]; then
    "$BT/aapt" dump badging "$OUT" | head -3
fi
