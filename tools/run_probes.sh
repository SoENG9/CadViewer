#!/bin/bash
# 桌面 JVM 回归探针：不依赖 Android 设备，直接在 JDK 上编译并运行
#   Probe21 (67) + Probe27 (15) + Probe28 (48) + ProbeZip (22) = 152 项
# 依赖：JDK 17、curl（或设置 JSON_JAR 指向本地 org.json jar）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/app/src/main/java/com/workbuddy/cadviewer"
OUT="$ROOT/build/probe-classes"
JSON_JAR="${JSON_JAR:-$ROOT/build/json.jar}"
JSON_URL="${JSON_URL:-https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar}"

# Windows（Git Bash / MSYS）下 java.exe 需要 Windows 路径与 ';' 分隔符；Linux / macOS 用 ':'
case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*)
        SEP=';'
        to_native() { cygpath -w "$1"; }
        ;;
    *)
        SEP=':'
        to_native() { printf '%s' "$1"; }
        ;;
esac

mkdir -p "$OUT"
if [ ! -f "$JSON_JAR" ]; then
    echo "[0/3] 下载 org.json -> $JSON_JAR"
    mkdir -p "$(dirname "$JSON_JAR")"
    curl -fsSL "$JSON_URL" -o "$JSON_JAR"
fi

# 参与回归的纯 Java 类（不依赖 Android API；Tolerance 用到 org.json）
FILES=(
    DxfParser CircleFit FaceOutline Measure2D MeasureMode
    PickIndex PickFeature PickConfig PickEngine PickBVH MeasureMath
    ProfileSlice SolidMeasure Tolerance Units ResultDecorator
    ZipOpen FileTypes FormatGuide
)

echo "[1/3] javac 编译核心类 + 探针"
SRCS=()
for f in "${FILES[@]}"; do SRCS+=("$SRC/$f.java"); done
javac -encoding UTF-8 -cp "$(to_native "$JSON_JAR")" -d "$OUT" \
    "${SRCS[@]}" \
    "$ROOT/tools/Probe21.java" "$ROOT/tools/Probe27.java" \
    "$ROOT/tools/Probe28.java" "$ROOT/tools/ProbeZip.java"

echo "[2/3] 运行探针"
CP="$(to_native "$OUT")$SEP$(to_native "$JSON_JAR")"
FAIL=0
for entry in "com.workbuddy.cadviewer.Probe21" "Probe27" "Probe28" "ProbeZip"; do
    echo "=== $entry"
    if ! java -cp "$CP" "$entry"; then
        FAIL=1
    fi
done

echo "[3/3] 完成"
if [ "$FAIL" -ne 0 ]; then
    echo "存在失败的探针，请检查上面的输出。" >&2
    exit 1
fi
echo "全部探针通过（期望 67 + 15 + 48 + 22 = 152 项）。"
