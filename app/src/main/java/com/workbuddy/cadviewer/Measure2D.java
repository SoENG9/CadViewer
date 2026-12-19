package com.workbuddy.cadviewer;

/**
 * 2D 测量数学：距离 / 折线总长 / 水平与竖直投影 / 三点夹角 / 三点定圆弧 /
 * 多边形面积与周长 / 比例尺换算。
 *
 * 纯 Java，不依赖 Android API，可在桌面 JVM 上直接跑回归。
 * 坐标统一用扁平 float[] 传入：[x0, y0, x1, y1, ...]（图纸坐标，未做视图变换）。
 */
public final class Measure2D {

    private Measure2D() {}

    /** 两点间距离。 */
    public static double distance(float[] xy, int i, int j) {
        double dx = xy[2 * j] - xy[2 * i];
        double dy = xy[2 * j + 1] - xy[2 * i + 1];
        return Math.sqrt(dx * dx + dy * dy);
    }

    /** 开放折线总长。 */
    public static double polylineLength(float[] xy) {
        int n = xy.length / 2;
        double s = 0;
        for (int i = 1; i < n; i++) s += distance(xy, i - 1, i);
        return s;
    }

    /** 闭合多边形周长（开放折线总长 + 末点回首点）。 */
    public static double perimeter(float[] xy) {
        int n = xy.length / 2;
        if (n < 3) return polylineLength(xy);
        return polylineLength(xy) + distance(xy, n - 1, 0);
    }

    /** 鞋带公式，返回绝对面积（自交多边形为其代数和，工程测量按顶点顺序取绝对值）。 */
    public static double polygonArea(float[] xy) {
        int n = xy.length / 2;
        if (n < 3) return 0;
        double s = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            s += (double) xy[2 * i] * xy[2 * j + 1]
                    - (double) xy[2 * j] * xy[2 * i + 1];
        }
        return Math.abs(s) * 0.5;
    }

    /** 多边形顶点平均值，用于放置面积标签。 */
    public static float[] centroid(float[] xy) {
        int n = xy.length / 2;
        if (n == 0) return new float[]{0f, 0f};
        double sx = 0, sy = 0;
        for (int i = 0; i < n; i++) { sx += xy[2 * i]; sy += xy[2 * i + 1]; }
        return new float[]{(float) (sx / n), (float) (sy / n)};
    }

    /** 三点夹角（索引 1 为顶点），单位度，范围 [0,180]；退化返回 NaN。 */
    public static double angleAt(float[] xy) {
        if (xy.length < 6) return Double.NaN;
        double ax = xy[0] - xy[2], ay = xy[1] - xy[3];
        double bx = xy[4] - xy[2], by = xy[5] - xy[3];
        double la = Math.sqrt(ax * ax + ay * ay);
        double lb = Math.sqrt(bx * bx + by * by);
        if (la < 1e-12 || lb < 1e-12) return Double.NaN;
        double c = (ax * bx + ay * by) / (la * lb);
        if (c > 1.0) c = 1.0;
        if (c < -1.0) c = -1.0;
        return Math.toDegrees(Math.acos(c));
    }

    /** 方位角（度，图纸坐标逆时针为正，范围 (-180,180]）。 */
    public static double bearing(float[] xy, int from, int to) {
        return Math.toDegrees(Math.atan2(
                xy[2 * to + 1] - xy[2 * from + 1],
                xy[2 * to] - xy[2 * from]));
    }

    /** 水平投影长度（图纸坐标 |ΔX|）。 */
    public static double horizontal(float[] xy) {
        return Math.abs((double) xy[2] - xy[0]);
    }

    /** 竖直投影长度（图纸坐标 |ΔY|）。 */
    public static double vertical(float[] xy) {
        return Math.abs((double) xy[3] - xy[1]);
    }

    /** 三点定圆弧的结果。角度均为图纸坐标系下的弧度（逆时针为正）。 */
    public static final class Arc {
        public final double cx, cy;          // 圆心
        public final double radius;         // 半径
        public final double startAngle;     // 起点极角
        public final double sweep;          // 带方向扫角（正=逆时针，负=顺时针）
        public final double theta;          // |sweep|
        public final double length;         // 弧长 = radius * theta
        public final double chord;          // 起点到终点弦长

        Arc(double cx, double cy, double radius, double startAngle,
            double sweep, double length, double chord) {
            this.cx = cx; this.cy = cy; this.radius = radius;
            this.startAngle = startAngle;
            this.sweep = sweep;
            this.theta = Math.abs(sweep);
            this.length = length;
            this.chord = chord;
        }
    }

    /**
     * 三点定圆弧：起点 [0,1]、弧上一点 [2,3]、终点 [4,5]。
     *
     * 圆心由外接圆公式求得；再用「弧上点是否落在起点→终点的逆时针弧内」
     * 判断走劣弧还是优弧，从而得到带方向的扫角（支持 >180° 的优弧）。
     * 三点共线或退化返回 null，调用方应退化为折线长。
     */
    public static Arc arc(float[] xy) {
        if (xy.length < 6) return null;
        double ax = xy[0], ay = xy[1];
        // 相对起点计算，减少大坐标下的精度损失
        double bx = xy[2] - ax, by = xy[3] - ay;
        double cx = xy[4] - ax, cy = xy[5] - ay;
        double b2 = bx * bx + by * by;
        double c2 = cx * cx + cy * cy;
        double scale = b2 + c2;
        double d = 2.0 * (bx * cy - cx * by);      // 叉积 ×2
        if (!finite(d) || !finite(scale) || scale < 1e-20
                || Math.abs(d) < 1e-12 * scale) return null;
        double ux = (cy * b2 - by * c2) / d;
        double uy = (bx * c2 - cx * b2) / d;
        double ox = ax + ux, oy = ay + uy;
        double r = Math.sqrt(ux * ux + uy * uy);
        if (!finite(r) || r < 1e-12) return null;

        double a = Math.atan2(ay - oy, ax - ox);
        double b = Math.atan2(xy[3] - oy, xy[2] - ox);
        double c = Math.atan2(xy[5] - oy, xy[4] - ox);
        double ccwAC = mod2pi(c - a);                 // 逆时针 A→C 的角
        double sum = mod2pi(b - a) + mod2pi(c - b);  // 经过弧上点 B 的逆时针角
        double sweep;
        if (sum <= ccwAC + 1e-6) {
            sweep = ccwAC;                            // B 落在 A→C 的逆时针弧上
        } else {
            sweep = -(2.0 * Math.PI - ccwAC);        // B 在另一侧，走顺时针优弧
        }
        double theta = Math.abs(sweep);
        double chord = Math.sqrt((xy[4] - xy[0]) * (xy[4] - xy[0])
                + (xy[5] - xy[1]) * (xy[5] - xy[1]));
        return new Arc(ox, oy, r, a, sweep, r * theta, chord);
    }

    /** 按圆弧参数在图纸坐标上采样，返回扁平点数组（含首尾）。 */
    public static float[] sampleArc(Arc arc, int segments) {
        int n = Math.max(8, segments);
        float[] out = new float[(n + 1) * 2];
        for (int i = 0; i <= n; i++) {
            double a = arc.startAngle + arc.sweep * i / n;
            out[2 * i] = (float) (arc.cx + arc.radius * Math.cos(a));
            out[2 * i + 1] = (float) (arc.cy + arc.radius * Math.sin(a));
        }
        return out;
    }

    private static double mod2pi(double v) {
        double r = v % (2.0 * Math.PI);
        if (r < 0) r += 2.0 * Math.PI;
        return r;
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    /** 长度按比例换算。 */
    public static double scaledLength(double v, double s) { return v * s; }

    /** 面积按比例换算（比例尺要平方）。 */
    public static double scaledArea(double v, double s) { return v * s * s; }

    // ================================================================
    // v1.9.0：圆弧边界的精确面积 / 周长
    // ================================================================

    /** 带符号鞋带和（不取绝对值），圆弧修正依赖它的符号。 */
    public static double signedArea(float[] xy) {
        int n = xy.length / 2;
        if (n < 3) return 0;
        double s = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            s += (double) xy[2 * i] * xy[2 * j + 1]
                    - (double) xy[2 * j] * xy[2 * i + 1];
        }
        return s * 0.5;
    }

    /**
     * 一段圆弧边界：从边界点 a 到 (a+1)%n，用三点定出的圆弧替代直线弦。
     * arc.sweep 的方向必须与「a → a+1」的遍历方向一致。
     */
    public static final class ArcSeg {
        public final int a;
        public final Arc arc;

        public ArcSeg(int a, Arc arc) {
            this.a = a;
            this.arc = arc;
        }
    }

    /**
     * 混合边界（直线 + 圆弧）的精确面积。
     *
     * 推导：以圆心 O 参数化圆弧，圆弧段对有向面积 0.5∮(x dy − y dx) 的贡献为
     * 0.5[O×(b−a) + r²·sweep]，而直线弦 a→b 的贡献为
     * 0.5[O×(b−a) + r²·sin(sweep)]，故每段圆弧只需在鞋带和上叠加
     * 0.5·r²·(sweep − sin sweep)。sweep 自带符号，凸弧增面积、凹弧减面积，
     * 与多边形整体绕向无关；最后统一取绝对值，保持自交多边形的原语义。
     */
    public static double boundaryArea(float[] xy, java.util.List<ArcSeg> arcs) {
        int n = xy.length / 2;
        // 2 个点 + 1 段圆弧 + 1 段弦也能构成闭合曲线（如半圆、整圆），故门槛为 2
        if (n < 2) return 0;
        double s = signedArea(xy);
        if (arcs != null) {
            for (ArcSeg seg : arcs) {
                if (seg == null || seg.arc == null || seg.a < 0 || seg.a >= n) continue;
                double r = seg.arc.radius;
                double sweep = seg.arc.sweep;
                s += 0.5 * r * r * (sweep - Math.sin(sweep));
            }
        }
        return Math.abs(s);
    }

    /** 混合边界的精确周长：弧段用弧长，其余用弦长，末段自动闭合。 */
    public static double boundaryPerimeter(float[] xy, java.util.List<ArcSeg> arcs) {
        int n = xy.length / 2;
        if (n < 2) return 0;
        double total = 0;
        for (int i = 0; i < n; i++) {
            ArcSeg seg = arcAt(arcs, i, n);
            if (seg != null && seg.arc != null) total += seg.arc.length;
            else total += distance(xy, i, (i + 1) % n);
        }
        return total;
    }

    /** 取以索引 i 为起点的弧段（闭合段索引为 n−1），没有则 null。 */
    public static ArcSeg arcAt(java.util.List<ArcSeg> arcs, int i, int n) {
        if (arcs == null) return null;
        for (ArcSeg seg : arcs) {
            if (seg != null && seg.a == i) return seg;
        }
        return null;
    }
}
