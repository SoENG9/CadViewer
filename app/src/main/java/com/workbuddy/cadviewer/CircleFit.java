package com.workbuddy.cadviewer;

/**
 * 由折线采样点反解圆/圆弧（DXF 的 CIRCLE / ARC 解析后是均匀采样折线）。
 * 取三处间隔较远的点求外接圆，比「包围盒中心 + 半宽」稳健：
 * 圆弧的包围盒并不以圆心为中心，用包围盒会把 R 算错。
 *
 * 纯 Java，无 Android 依赖，便于 JVM 回归。
 */
public final class CircleFit {

    public static final class Circle {
        public final double cx, cy, r;

        Circle(double cx, double cy, double r) {
            this.cx = cx;
            this.cy = cy;
            this.r = r;
        }
    }

    private CircleFit() {}

    /**
     * @param pts 扁平坐标 [x0,y0,x1,y1,...]
     * @param arc true=圆弧（取首/中/末三点），false=整圆（取 0/3、2/3 处，避开首尾重合）
     */
    public static Circle fromPolyline(float[] pts, boolean arc) {
        if (pts == null) return null;
        int n = pts.length / 2;
        if (n < 3) return null;
        int i0, i1, i2;
        if (arc) {
            i0 = 0; i1 = n / 2; i2 = n - 1;
        } else {
            i0 = 0; i1 = n / 3; i2 = (2 * n) / 3;
        }
        return from3(pts[2 * i0], pts[2 * i0 + 1],
                pts[2 * i1], pts[2 * i1 + 1],
                pts[2 * i2], pts[2 * i2 + 1]);
    }

    /** 三点外接圆；共线或退化返回 null。 */
    public static Circle from3(double x1, double y1, double x2, double y2,
                               double x3, double y3) {
        if (!finite(x1) || !finite(y1) || !finite(x2) || !finite(y2)
                || !finite(x3) || !finite(y3)) return null;
        double d = 2 * (x1 * (y2 - y3) + x2 * (y3 - y1) + x3 * (y1 - y2));
        if (Math.abs(d) < 1e-12) return null;
        double s1 = x1 * x1 + y1 * y1;
        double s2 = x2 * x2 + y2 * y2;
        double s3 = x3 * x3 + y3 * y3;
        double ux = (s1 * (y2 - y3) + s2 * (y3 - y1) + s3 * (y1 - y2)) / d;
        double uy = (s1 * (x3 - x2) + s2 * (x1 - x3) + s3 * (x2 - x1)) / d;
        double r = Math.hypot(x1 - ux, y1 - uy);
        if (!finite(ux) || !finite(uy) || !finite(r) || r <= 0) return null;
        return new Circle(ux, uy, r);
    }

    private static boolean finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }
}
