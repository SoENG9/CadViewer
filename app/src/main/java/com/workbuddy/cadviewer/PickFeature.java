package com.workbuddy.cadviewer;

/**
 * 智能拾取的候选特征点。模型/图纸加载时一次性预处理，之后每次长按拾取只做投影与可见性判断。
 *
 * 坐标约定：
 *  - 2D：图纸坐标 (x, y, z=0)
 *  - 3D：模型局部坐标（顶点数组已居中，含 Z-up 修正前的原始局部系）
 *
 * 本类不依赖任何 Android API，便于桌面 JVM 回归测试。
 */
public final class PickFeature {

    /**
     * 候选优先级：数值越小越优先。v1.0.18 按用户反馈调整为
     * 交点 > 圆心/中心点 > 顶点 > 边中点 > 面中心——
     * 交点与中心是测量最常用的基准，即使与顶点屏幕距离相近也优先吸附。
     */
    public static final int VERTEX       = 0;
    public static final int INTERSECTION = 1;
    public static final int CENTER      = 2;
    public static final int MIDPOINT    = 3;
    public static final int FACE_CENTER = 4;

    /** 距离归一化后的额外代价：交点 0 < 圆心/中心 0.10 < 顶点 0.25 < 边中点 0.40 < 面中心 0.55。
     *  即同等屏幕距离下交点必胜；顶点只有明显更近（约 1/4 吸附半径的差距）才会反超。 */
    public static final float[] PRIORITY_WEIGHT =
            {0.25f, 0.00f, 0.10f, 0.40f, 0.55f};

    public static final String[] TYPE_NAME =
            {"顶点", "交点", "圆心", "边中点", "面中心"};

    /** 放大镜内候选标记颜色（ARGB）。 */
    public static final int[] TYPE_COLOR = {
            0xFFFFD54F, // 顶点   琥珀
            0xFF40C4FF, // 交点   青
            0xFFFF8A65, // 圆心   橙
            0xFFB0BEC5, // 边中点 浅蓝灰
            0xFFB39DDB  // 面中心 紫
    };

    public final float x, y, z;
    public final int type;
    /** 关联图元索引：2D 为实体序号，3D 为三角形序号；-1 表示无关联。 */
    public final int ref;
    /** 关联面外法线（3D 局部系）；2D 或顶点/边中点类特征恒为 0。 */
    public final float nx, ny, nz;

    // ---- 以下为每次拾取时填充的临时状态，仅单线程写入 ----
    public float sx, sy;        // 屏幕投影坐标
    public float depth;         // 3D: 相机到特征的局部距离；2D: 未使用
    public float screenDist;    // 与指尖的屏幕距离（px）
    public float score;         // 综合评分，越小越好
    public boolean visible;

    public PickFeature(float x, float y, float z, int type, int ref,
                       float nx, float ny, float nz) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.ref = ref;
        this.nx = nx;
        this.ny = ny;
        this.nz = nz;
    }

    public String typeName() { return TYPE_NAME[type]; }

    public int typeColor() { return TYPE_COLOR[type]; }

    /** 拾取结果。candidates 为已投影、通过可见性剔除且落在阈值内的候选（按 score 升序）。 */
    public static final class Result {
        public PickFeature best;
        public PickFeature[] candidates = new PickFeature[0];
        /** 参与遮挡验证的候选数量（用于性能观测）。 */
        public int tested = 0;
        /** 本次拾取耗时（纳秒）。 */
        public long costNanos = 0L;
        /** 无最佳特征时的回退点：2D 为图纸坐标，3D 为模型局部坐标；null 表示无。 */
        public float[] fallback;
    }
}
