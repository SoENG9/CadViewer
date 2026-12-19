package com.workbuddy.cadviewer;

/** 按文件扩展名分流到对应解析器。 */
public final class FileTypes {

    // 2D：CAD 矢量 / 页面位图 / PCB 光绘
    private static final String[] EXT_2D = {
            "dxf", "dwg", "svg", "svgz", "plt", "hpgl", "hpg", "hgl",
            "nc", "gcode", "tap", "ngc", "cnc", "gco", "gc",
            "pdf", "png", "jpg", "jpeg", "bmp", "webp", "gif",
            "gbr", "gtl", "gbl", "gko", "gbs", "gts", "gto", "gtp", "gml",
            "pho", "art", "drl", "xln", "drd"
    };
    // 3D：网格 / CAD 交换 / 科学可视化
    private static final String[] EXT_3D = {
            "stl", "obj", "ply", "off", "coff", "3mf", "gltf", "glb",
            "step", "stp", "p21", "iges", "igs", "amf",
            "wrl", "vrml", "x3d", "x3dv", "vtk", "dae"
    };
    private static final String[] EXT_PAGE = {"pdf", "png", "jpg", "jpeg", "bmp", "webp", "gif"};
    private static final String[] EXT_GERBER = {
            "gbr", "gtl", "gbl", "gko", "gbs", "gts", "gto", "gtp", "gml",
            "pho", "art", "drl", "xln", "drd"
    };
    /** 走 OCCT 原生库（STEP / IGES）的扩展名。 */
    private static final String[] EXT_STEP = {"step", "stp", "p21", "iges", "igs"};

    private FileTypes() {}

    /**
     * 取扩展名。额外处理 Creo / Pro-ENGINEER 的修订号文件：
     * 每次保存会生成 part.prt.1 / part.prt.2 ...，最后一段是数字，
     * 此时回退取前一段（prt / asm / drw）作为真实扩展名。
     */
    public static String extOf(String name) {
        if (name == null) return "";
        int last = name.lastIndexOf('.');
        if (last < 0) return "";
        String tail = name.substring(last + 1);
        if (isDigits(tail)) {
            int prev = name.lastIndexOf('.', last - 1);
            if (prev >= 0) {
                String mid = name.substring(prev + 1, last).toLowerCase();
                if (mid.equals("prt") || mid.equals("asm") || mid.equals("drw")) return mid;
            }
        }
        return tail.toLowerCase();
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static boolean in(String[] arr, String ext) {
        for (int i = 0; i < arr.length; i++) if (arr[i].equals(ext)) return true;
        return false;
    }

    public static boolean is2d(String ext) { return in(EXT_2D, ext); }
    public static boolean is3d(String ext) { return in(EXT_3D, ext); }
    /** PDF / 图片：渲染成位图页，不走矢量解析。 */
    public static boolean isPage(String ext) { return in(EXT_PAGE, ext); }
    /** Gerber RS-274X / Excellon 钻孔。 */
    public static boolean isGerber(String ext) { return in(EXT_GERBER, ext); }
    /** STEP / IGES：交给 OCCT 原生库。 */
    public static boolean isStep(String ext) { return in(EXT_STEP, ext); }
    /** 已支持的格式。 */
    public static boolean isSupported(String ext) { return is2d(ext) || is3d(ext); }
    /** 专有 / 原生 CAD 格式：本 App 不解析，给出转换指引。 */
    public static boolean isProprietary(String ext) { return FormatGuide.isProprietary(ext); }
}
