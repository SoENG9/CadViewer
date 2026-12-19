package com.workbuddy.cadviewer;

/**
 * 专有 / 原生 CAD 格式的识别与转换指引。
 *
 * <p>这类文件（.prt / .sldprt / .ipt / .CATPart / .x_t / .jt ...）是厂商私有的
 * 参数化 B-rep 二进制格式，没有公开规范，解码依赖厂商几何内核（Granite / Parasolid）
 * 授权。开源生态均不提供读取能力：</p>
 * <ul>
 *   <li>OCCT 开源版（LGPL-2.1）只内置 STEP / IGES / BREP / STL / VRML / PLY / OBJ /
 *       glTF / XCAF；NX、CreoElements、CATIA、SolidWorks、Inventor、Parasolid、JT、
 *       ACIS 的读取属于 Open Cascade 的「商业数据交换组件」，需额外授权；</li>
 *   <li>FreeCAD 官方说明无法直接打开 Creo / SolidWorks / CATIA 原生文件，需先导出 STEP；</li>
 *   <li>Assimp 的 40+ 导入格式中不含任何 .prt；</li>
 *   <li>能读 PRT 的 CAD Exchanger SDK / HOOPS Exchange / Datakit / Creo View 均为
 *       商业产品，且不提供 Android arm64 运行时。</li>
 * </ul>
 *
 * <p>因此本 App 不「假装解析」，而是明确告知来源软件与可导出的中性格式。
 * 推荐导出的 STEP/STP、IGES/IGS、STL、OBJ、glTF/GLB、PDF、DXF/DWG、SVG
 * 全部是本 App 已支持的格式，导出后即可在手机上打开。</p>
 *
 * <p>纯 Java，不依赖 Android API，可在桌面 JVM 上跑回归。</p>
 */
public final class FormatGuide {

    /** 一条专有格式说明。 */
    public static final class Info {
        public final String ext;
        public final String source;
        public final String export;
        public final String note;

        Info(String ext, String source, String export, String note) {
            this.ext = ext;
            this.source = source;
            this.export = export;
            this.note = note;
        }

        /** 单条格式的完整引导文案。 */
        public String detail() {
            StringBuilder s = new StringBuilder();
            s.append("来源：").append(source).append('\n');
            s.append("推荐导出：").append(export).append('\n');
            if (note != null && note.length() > 0) s.append(note).append('\n');
            s.append('\n').append("导出后把文件传到手机，用本 App 打开即可 —— ")
                    .append("STEP/STP、IGES/IGS、STL、OBJ、glTF/GLB、PDF、DXF/DWG 均已支持。");
            return s.toString();
        }
    }

    /** 按「格式族」组织的对照表：{扩展名列表, 来源软件, 推荐导出}。 */
    private static final String[][] ROWS = {
            {".prt / .asm / .drw", "PTC Creo / Pro-ENGINEER（零件 / 装配 / 工程图）", "STEP (.step/.stp)、IGES、STL、OBJ；工程图导出 PDF 或 DXF"},
            {".prt", "Siemens NX / Unigraphics（与 Creo 的 .prt 同名但互不兼容）", "STEP AP242、IGES、STL、OBJ、Parasolid"},
            {".sldprt / .sldasm / .slddrw", "SolidWorks（零件 / 装配 / 工程图）", "STEP、IGES、STL；工程图导出 PDF 或 DXF"},
            {".ipt / .iam / .idw", "Autodesk Inventor（零件 / 装配 / 工程图）", "STEP、STL、OBJ；工程图导出 PDF 或 DXF"},
            {".CATPart / .CATProduct / .CATDrawing", "Dassault CATIA V5/V6", "STEP、IGES、STL；工程图导出 PDF 或 DXF"},
            {".cgr / .3dxml", "CATIA 轻量化 / 3DXML 可视化", "STEP、STL、OBJ"},
            {".par / .psm / .asm / .dft", "Solid Edge（零件 / 钣金 / 装配 / 工程图）", "STEP、IGES、STL；工程图导出 PDF 或 DXF"},
            {".x_t / .x_b / .xt / .xb", "Parasolid 文本 / 二进制内核格式", "STEP、IGES、STL、OBJ"},
            {".sat / .sab / .asat / .asab", "ACIS (Spatial) 内核格式", "STEP、IGES、STL"},
            {".jt", "Siemens JT (ISO 14306) 轻量化格式", "STEP、STL、OBJ"},
            {".3dm", "Rhino 3DM", "STEP、IGES、STL、OBJ、glTF"},
            {".f3d / .f3z", "Autodesk Fusion 360 云端文档", "STEP、IGES、STL、OBJ、glTF"},
            {".dwf / .dwfx", "Autodesk DWF 发布格式", "PDF 或 DXF（二维图纸）"},
            {".dgn", "Bentley MicroStation DGN", "DXF 或 PDF（二维图纸）"},
            {".rvt / .rfa / .nwd / .nwc", "Revit / Navisworks BIM 模型", "DXF 或 PDF（本 App 暂不支持 IFC）"},
            {".ifc", "IFC (BIM 开放标准，本 App 暂未实现)", "DXF 或 PDF（二维图纸）"},
            {".3ds / .blend / .fbx / .usd", "通用 3D 交换格式（本 App 暂未实现）", "OBJ、STL、glTF/GLB、STEP"},
    };

    /** 扩展名 -> Info。索引键为小写扩展名（不含点）。 */
    private static final Info[] ENTRIES = build();

    private static Info[] build() {
        // ext -> {来源, 推荐导出, 备注}
        String[][] m = {
                {"prt", "PTC Creo / Pro-ENGINEER，或 Siemens NX（两者同名但互不兼容）",
                        "STEP AP242 (.step/.stp) ← 推荐；IGES、STL、OBJ、glTF",
                        "注意：同一个 .prt 至少对应 PTC Creo、Siemens NX、CADKEY 三种互不兼容的二进制格式，且无公开规范。Creo 每次保存还会生成 part.prt.1 / .2 修订文件，请取数字最大的那份。"},
                {"asm", "PTC Creo / Solid Edge 装配文件", "STEP (.step/.stp)、STL", ""},
                {"drw", "PTC Creo 二维工程图", "PDF 或 DXF", ""},
                {"sldprt", "SolidWorks 零件", "STEP、IGES、STL、OBJ", ""},
                {"sldasm", "SolidWorks 装配", "STEP、STL、OBJ", ""},
                {"slddrw", "SolidWorks 工程图", "PDF 或 DXF", ""},
                {"ipt", "Autodesk Inventor 零件", "STEP、IGES、STL、OBJ", ""},
                {"iam", "Autodesk Inventor 装配", "STEP、STL、OBJ", ""},
                {"idw", "Autodesk Inventor 工程图", "PDF 或 DXF", ""},
                {"catpart", "Dassault CATIA V5/V6 零件", "STEP、IGES、STL、OBJ", ""},
                {"catproduct", "Dassault CATIA V5/V6 装配", "STEP、STL", ""},
                {"catdrawing", "Dassault CATIA 工程图", "PDF 或 DXF", ""},
                {"cgr", "CATIA 轻量化可视化文件", "STEP、STL、OBJ", ""},
                {"3dxml", "Dassault 3DXML 可视化文件", "STEP、STL、OBJ", ""},
                {"par", "Solid Edge 零件", "STEP、IGES、STL", ""},
                {"psm", "Solid Edge 钣金零件", "STEP、STL", ""},
                {"dft", "Solid Edge 工程图", "PDF 或 DXF", ""},
                {"x_t", "Parasolid 文本内核格式", "STEP、IGES、STL、OBJ", ""},
                {"x_b", "Parasolid 二进制内核格式", "STEP、IGES、STL、OBJ", ""},
                {"xt", "Parasolid 文本内核格式（短扩展名）", "STEP、IGES、STL、OBJ", ""},
                {"xb", "Parasolid 二进制内核格式（短扩展名）", "STEP、IGES、STL、OBJ", ""},
                {"sat", "ACIS (Spatial) 文本内核格式", "STEP、IGES、STL", ""},
                {"sab", "ACIS (Spatial) 二进制内核格式", "STEP、IGES、STL", ""},
                {"asat", "ACIS 文本内核格式", "STEP、IGES、STL", ""},
                {"asab", "ACIS 二进制内核格式", "STEP、IGES、STL", ""},
                {"jt", "Siemens JT (ISO 14306) 轻量化格式", "STEP、STL、OBJ", ""},
                {"3dm", "Rhino 3DM", "STEP、IGES、STL、OBJ、glTF", ""},
                {"f3d", "Autodesk Fusion 360 云端文档", "STEP、IGES、STL、OBJ、glTF", ""},
                {"f3z", "Autodesk Fusion 360 归档文档", "STEP、IGES、STL、OBJ、glTF", ""},
                {"dwf", "Autodesk DWF 发布格式", "PDF 或 DXF", ""},
                {"dwfx", "Autodesk DWFx 发布格式", "PDF 或 DXF", ""},
                {"dgn", "Bentley MicroStation DGN", "DXF 或 PDF", ""},
                {"rvt", "Autodesk Revit 项目", "DXF 或 PDF（本 App 暂不支持 IFC）", ""},
                {"rfa", "Autodesk Revit 族文件", "DXF 或 PDF（本 App 暂不支持 IFC）", ""},
                {"nwd", "Navisworks 审阅模型", "DXF 或 PDF / STEP", ""},
                {"nwc", "Navisworks 缓存模型", "DXF 或 PDF / STEP", ""},
                {"ifc", "IFC（BIM 开放标准，本 App 暂未实现）", "DXF 或 PDF", ""},
                {"3ds", "3D Studio（本 App 暂未实现）", "OBJ、STL、glTF/GLB", ""},
                {"blend", "Blender（本 App 暂未实现）", "OBJ、STL、glTF/GLB", ""},
                {"fbx", "Autodesk FBX（本 App 暂未实现）", "OBJ、STL、glTF/GLB", ""},
                {"usd", "Pixar USD / USDZ（本 App 暂未实现）", "OBJ、STL、glTF/GLB", ""},
                {"usdz", "Pixar USDZ（本 App 暂未实现）", "OBJ、STL、glTF/GLB", ""},
        };
        Info[] out = new Info[m.length];
        for (int i = 0; i < m.length; i++) {
            out[i] = new Info(m[i][0], m[i][1], m[i][2], m[i][3]);
        }
        return out;
    }

    private FormatGuide() {}

    private static String norm(String ext) {
        if (ext == null) return "";
        String s = ext.trim().toLowerCase();
        while (s.startsWith(".")) s = s.substring(1);
        return s;
    }

    /** 查询某个扩展名是否有专有格式说明。 */
    public static Info find(String ext) {
        String e = norm(ext);
        if (e.isEmpty()) return null;
        for (int i = 0; i < ENTRIES.length; i++) {
            if (ENTRIES[i].ext.equals(e)) return ENTRIES[i];
        }
        return null;
    }

    public static boolean isProprietary(String ext) { return find(ext) != null; }

    public static Info[] all() { return ENTRIES.clone(); }

    /** 面向「打开失败」场景的单条引导；未收录的扩展名给通用建议。 */
    public static String hint(String ext) {
        Info i = find(ext);
        if (i != null) return i.detail();
        String e = norm(ext);
        return "未识别的文件类型" + (e.isEmpty() ? "" : " ." + e) + "。\n"
                + "若这是 CAD 原生格式，请在桌面端导出为 STEP (.step/.stp)、IGES、"
                + "STL、OBJ、glTF 或 PDF / DXF 后再打开；以上格式本 App 均已支持。";
    }

    /** 为什么不能直接打开原生 CAD 格式。 */
    public static String whyText() {
        return "为什么不能直接打开 .prt / .sldprt / .ipt / .CATPart？\n\n"
                + "这类「原生 CAD 格式」是厂商私有的参数化 B-rep 二进制文件：\n"
                + "• 无公开格式规范（undocumented binary，连 magic bytes 都未公布）；\n"
                + "• 一个 .prt 至少对应 PTC Creo、Siemens NX、CADKEY 三种互不兼容的格式；\n"
                + "• 解码需要厂商几何内核（Granite / Parasolid）授权；\n"
                + "• 开源内核只覆盖中性格式：OCCT 开源版含 STEP / IGES / BREP / STL / "
                + "VRML / PLY / OBJ / glTF；NX、Creo、CATIA、SolidWorks、Inventor、"
                + "Parasolid、JT、ACIS 的读取属于 Open Cascade 的商业扩展组件；\n"
                + "• 能读 PRT 的 CAD Exchanger / HOOPS / Datakit SDK 均为商业授权，"
                + "且不提供 Android arm64 运行时。\n\n"
                + "连 FreeCAD 也无法原生打开 Creo / SolidWorks / CATIA 文件，"
                + "其官方做法同样是「先导出 STEP」。所以本 App 不做无效尝试，"
                + "而是直接给出可落地的导出路径。";
    }

    /** 首页展示的完整对照表文本。 */
    public static String tableText() {
        StringBuilder s = new StringBuilder("原生 CAD 格式 → 推荐导出（导出后本 App 可直接打开）\n\n");
        for (int i = 0; i < ROWS.length; i++) {
            s.append("• ").append(ROWS[i][0]).append('\n')
                    .append("   ").append(ROWS[i][1]).append('\n')
                    .append("   → ").append(ROWS[i][2]).append('\n');
            if (i < ROWS.length - 1) s.append('\n');
        }
        return s.toString();
    }

    /** 本 App 已支持的格式清单（供指引页展示）。 */
    public static String supportedText() {
        return "本 App 已支持（导出时优先选这些）\n\n"
                + "2D：DXF、DWG、SVG、SVGZ、PDF、PNG/JPG/BMP/WebP/GIF、"
                + "HPGL (PLT)、G-code (NC)、Gerber RS-274X、Excellon 钻孔\n"
                + "3D：STL、OBJ、PLY、OFF、3MF、AMF、glTF/GLB、STEP/STP、IGES/IGS、"
                + "VRML/WRL、X3D（经典编码 + XML 编码）、VTK、Collada DAE\n\n"
                + "工程图（二维）导出 PDF 或 DXF 观感最好；三维模型导出 STEP AP242 "
                + "可保留精确几何与装配颜色，导出 STL / OBJ / glTF 体积更小。";
    }

    /** 首页指引分组的完整正文。 */
    public static String homeText() {
        return whyText() + "\n\n────────────────────\n\n"
                + tableText() + "\n────────────────────\n\n" + supportedText();
    }
}
