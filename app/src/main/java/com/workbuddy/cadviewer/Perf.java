package com.workbuddy.cadviewer;

/**
 * 性能 / 内存水位策略（v1.11.0）。
 *
 * <p>手机上打开一个 200 万面的装配体，光是顶点 + 法线 + 居中副本就接近 100MB；
 * 平滑法线、特征边、拾取索引、BVH 还要再翻一倍。硬顶会让低内存机直接 OOM，
 * 所以先按「估算常驻内存 / 可用堆」定一个水位，再决定要不要开增强效果：
 *
 * <ul>
 *   <li>FULL：全部开启（平滑法线、边描、全量特征）；</li>
 *   <li>REDUCED：跳过平滑与特征边，特征密度降一档，几何与测量不受影响；</li>
 *   <li>MINIMAL：只保几何与拾取（保留硬边、无描边、特征密度最低），并限制 PDF 页缓存。</li>
 * </ul>
 *
 * <p>纯 Java、无 Android 依赖：水位判定可在桌面 JVM 上单测。
 */
public final class Perf {

    public static final int FULL = 0;
    public static final int REDUCED = 1;
    public static final int MINIMAL = 2;

    /** 网格常驻内存经验系数：positions 之外还有法线、居中副本、VBO、BVH、特征索引。 */
    private static final float MESH_FACTOR = 5.0f;

    private Perf() {}

    /**
     * 估算顶点数组的常驻内存（字节）。
     * 传入的是 positions 的 float 个数（3 的倍数）。
     */
    public static long estimateMeshBytes(int posFloats) {
        if (posFloats <= 0) return 0;
        return (long) (posFloats * 4L * MESH_FACTOR);
    }

    /**
     * 水位判定。
     *
     * @param heapMax     进程可用堆上限（字节），Runtime.maxMemory()
     * @param heapUsed    当前已用堆（字节）
     * @param meshBytes   本次网格估算常驻内存（{@link #estimateMeshBytes}）
     * @return FULL / REDUCED / MINIMAL
     */
    public static int level(long heapMax, long heapUsed, long meshBytes) {
        if (heapMax <= 0) return FULL;
        long free = Math.max(0, heapMax - heapUsed);
        if (meshBytes <= 0) return free < heapMax / 8 ? REDUCED : FULL;
        // 先判更严的一档，否则 MINIMAL 永远不会命中
        if (meshBytes > heapMax * 0.50f || free < meshBytes * 1.1f) return MINIMAL;
        if (meshBytes > heapMax * 0.30f || free < meshBytes * 1.6f) return REDUCED;
        return FULL;
    }

    /** 是否做平滑法线（最费时的一步；关掉后圆柱面会回到逐面色带）。 */
    public static boolean smoothNormals(int level) { return level == FULL; }

    /** 是否提取特征边做描边（手机上辨识轮廓靠它，尽量保留）。 */
    public static boolean featureEdges(int level) { return level != MINIMAL; }

    /** 是否构建完整 3D 特征索引；false 时只建三角形 BVH（保留表面取点，不吸附特征）。 */
    public static boolean pickIndex(int level) { return level != MINIMAL; }

    /** 拾取特征每块上限（越小越省内存与构建时间）。 */
    public static int pickCellLimit(int level) {
        switch (level) {
            case MINIMAL: return 24;
            case REDUCED: return 40;
            default: return PickIndex.CELL_LIMIT_3D;
        }
    }

    /** PDF 页缓存最多保留几张（当前页 + 相邻页）。 */
    public static int pdfPageCap(int level) {
        switch (level) {
            case MINIMAL: return 1;
            case REDUCED: return 2;
            default: return 3;
        }
    }

    /** PDF 渲染分辨率系数：低水位降到 0.7 倍长边，省一半内存。 */
    public static float pdfScale(int level) {
        switch (level) {
            case MINIMAL: return 0.65f;
            case REDUCED: return 0.8f;
            default: return 1f;
        }
    }

    /** 是否需要提示用户已降级。 */
    public static String notice(int level) {
        if (level == REDUCED) return "内存偏紧：已关闭表面平滑与描边，几何与测量不受影响";
        if (level == MINIMAL) return "内存紧张：已进入省内存模式（简化显示、限制页缓存）";
        return "";
    }

    public static String levelName(int level) {
        switch (level) {
            case REDUCED: return "精简";
            case MINIMAL: return "省内存";
            default: return "完整";
        }
    }
}
