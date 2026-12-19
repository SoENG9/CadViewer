# 第三方组件与许可证声明 (NOTICE)

CadViewer 本身以 **GPL-3.0** 发布（见 [LICENSE](LICENSE)）。应用内不包含任何第三方 Java / Kotlin 依赖，
仅通过两个原生动态库使用下列开源组件：

## 1. LibreDWG 0.14

- **许可证**：GPL-3.0（GNU General Public License v3.0）
- **用途**：DWG → DXF 转换，编译为 `app/src/main/jniLibs/arm64-v8a/libdwg.so`
- **源码**：<https://ftp.gnu.org/gnu/libredwg/libredwg-0.14.tar.gz>（可用 `tools/fetch_third_party.sh` 下载）
- **本项目改动**：
  - `app/src/main/jni/dwg2dxf.c`：`dwg_free` 改为无条件释放，避免转换结束时的崩溃 / 泄漏
  - `app/src/main/jni/dwg_jni.c`：JNI 封装（`DwgParser` 通过 `System.loadLibrary("dwg")` 调用）
- **对应源码**：上游 0.14 完整源码 + 本仓库 `app/src/main/jni/` 下的改动文件，按 README「重新编译原生库」可复现 `libdwg.so`。

## 2. Open CASCADE Technology (OCCT) 7.8.1

- **许可证**：LGPL-2.1（含 OCCT 例外条款）
- **用途**：STEP / IGES 解析与面颜色读取，**静态链接**进 `app/src/main/jniLibs/arm64-v8a/libstep.so`
- **源码**：<https://github.com/Open-Cascade-SAS/OCCT/archive/refs/tags/V7_8_1.tar.gz>（可用 `tools/fetch_third_party.sh` 下载）
- **本项目改动**：`app/src/main/jni/step_jni.cpp` 为 JNI 封装（`StepParser` 通过 `System.loadLibrary("step")` 调用），未修改 OCCT 自身源码。
- **LGPL 重链接说明**：`libstep.so` 是应用与 OCCT 之间的独立动态库，应用本体（`classes.dex`）通过 JNI 调用它。
  需要替换 / 重链接 OCCT 时，按 README「重新编译原生库」中的 CMake 参数重新构建 OCCT 静态库，与 `step_jni.cpp`
  重新链接生成新的 `libstep.so`，替换 `app/src/main/jniLibs/arm64-v8a/libstep.so` 后重新打包即可
  （`tools/build.sh` 与 Gradle 均直接使用该目录下的 `.so`，无需改动应用代码）。

## 3. 其他

- 应用仅使用 Android 系统 API（`android.*`、`org.json` 为系统内置），未引入 AndroidX 或其他第三方库。
- 示例文件 `samples/`、`app/src/main/assets/` 均由 `tools/gen_*.py` 生成或为手工编写的 XML，可随项目一同分发。
