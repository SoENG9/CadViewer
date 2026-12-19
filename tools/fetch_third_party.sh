#!/bin/bash
# 下载本项目依赖的第三方开源组件源码包（GPL / LGPL 合规用，不入库）
#   LibreDWG 0.14  (GPL-3.0)              -> app/src/main/jniLibs/arm64-v8a/libdwg.so
#   OCCT 7.8.1     (LGPL-2.1 + 例外条款)   -> app/src/main/jniLibs/arm64-v8a/libstep.so（静态链接）
#
# 用法：./tools/fetch_third_party.sh [目标目录，默认 <仓库根>/third_party]
# 下载后可按 README「重新编译原生库」的步骤自行编译/替换两个 .so。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${1:-$ROOT/third_party}"
mkdir -p "$DEST"

fetch() {
    local url="$1" out="$2"
    if [ -s "$DEST/$out" ]; then
        echo "已存在: $DEST/$out"
        return
    fi
    echo "下载: $url"
    curl -fL --retry 3 --connect-timeout 20 -o "$DEST/$out" "$url"
}

fetch "https://ftp.gnu.org/gnu/libredwg/libredwg-0.14.tar.gz" "libredwg-0.14.tar.gz"
fetch "https://github.com/Open-Cascade-SAS/OCCT/archive/refs/tags/V7_8_1.tar.gz" "occt-7.8.1.tar.gz"

echo ""
echo "源码包已下载到 $DEST："
ls -la "$DEST"
echo ""
echo "说明："
echo "  - LibreDWG 0.14 的修改版 dwg2dxf.c 与 JNI 封装见 app/src/main/jni/"
echo "  - OCCT 7.8.1 静态链接进 libstep.so，重链接所需的 JNI 封装与构建参数见 README「重新编译原生库」"
