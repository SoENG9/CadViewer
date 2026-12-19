import com.workbuddy.cadviewer.CircleFit;
import com.workbuddy.cadviewer.DxfParser;
import com.workbuddy.cadviewer.FaceOutline;
import com.workbuddy.cadviewer.Measure2D;
import com.workbuddy.cadviewer.PickIndex;
import com.workbuddy.cadviewer.ProfileSlice;
import com.workbuddy.cadviewer.SolidMeasure;
import com.workbuddy.cadviewer.Tolerance;
import com.workbuddy.cadviewer.Units;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;

/**
 * v1.15.0 精简版核心回归探针：只验证「看图准确 + 测量准确」这条主线。
 *
 * <p>覆盖：① 单位换算与量纲（mm/in、面积平方、体积立方、px 不换算）；
 * ② 公差判定边界（含 / 超上差 / 超下差 / 适用范围 / 文本解析路径）；
 * ③ 2D 几何（距离、面积、周长、水平竖直、三点定圆弧、圆弧边界解析积分、比例尺换算）；
 * ④ DXF $INSUNITS 读取（mm / in / 未声明）；
 * ⑤ 拾取索引（分块上限、空间查询）；
 * ⑥ 3D 几何（三角形面积 / 法线、立方体体积与表面积、圆拟合、面轮廓周长）；
 * ⑦ 一圈周长与粘圈胶条展开长度（(外圈+内圈)/2）。
 *
 * <p>纯 JVM 运行，不依赖 Android 运行时；可在桌面直接跑回归。
 */
public class Probe28 {

    private static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        units();
        tolerance();
        measure2d();
        dxfUnits();
        pickIndex();
        solid();
        ringAndOutline();
        System.out.println("==== Probe28（v1.15.0 核心准确性回归）完成："
                + passed + " 通过，" + failed + " 失败");
        if (failed > 0) System.exit(1);
    }

    private static void ok(String name, boolean cond, String detail) {
        if (cond) {
            passed++;
            System.out.println("  [OK] " + name + (detail.isEmpty() ? "" : " · " + detail));
        } else {
            failed++;
            System.out.println("  [FAIL] " + name + (detail.isEmpty() ? "" : " · " + detail));
        }
    }

    private static boolean near(double a, double b, double tol) {
        return Math.abs(a - b) <= tol;
    }

    // ---------------- ① 单位与量纲 ----------------
    private static void units() {
        System.out.println("-- 单位换算 --");
        ok("1 in = 25.4 mm（常量）", near(Units.MM_PER_INCH, 25.4, 1e-12),
                "" + Units.MM_PER_INCH);
        ok("25.4 mm → 1 in", near(Units.convert(25.4, "mm", "in", Units.Dim.LENGTH), 1, 1e-9),
                "" + Units.convert(25.4, "mm", "in", Units.Dim.LENGTH));
        ok("1 in → 25.4 mm", near(Units.convert(1, "in", "mm", Units.Dim.LENGTH), 25.4, 1e-9),
                "" + Units.convert(1, "in", "mm", Units.Dim.LENGTH));
        ok("1 cm → 10 mm", near(Units.convert(1, "cm", "mm", Units.Dim.LENGTH), 10, 1e-9),
                "" + Units.convert(1, "cm", "mm", Units.Dim.LENGTH));
        ok("面积按平方换算 645.16 mm² → 1 in²",
                near(Units.convert(645.16, "mm2", "in2", Units.Dim.AREA), 1, 1e-6),
                "" + Units.convert(645.16, "mm2", "in2", Units.Dim.AREA));
        ok("体积按立方换算 1 in³ → 25.4³ mm³",
                near(Units.convert(1, "in3", "mm3", Units.Dim.VOLUME),
                        Math.pow(25.4, 3), 1e-6),
                "" + Units.convert(1, "in3", "mm3", Units.Dim.VOLUME));
        ok("量纲识别 mm / mm² / mm³",
                Units.dimOf("mm") == Units.Dim.LENGTH
                        && Units.dimOf("mm2") == Units.Dim.AREA
                        && Units.dimOf("mm3") == Units.Dim.VOLUME,
                Units.dimOf("mm") + "/" + Units.dimOf("mm2") + "/" + Units.dimOf("mm3"));
        Units.Value v = Units.parse("12.5 mm");
        ok("解析「12.5 mm」", v != null && v.valid() && near(v.number, 12.5, 1e-9)
                        && v.dim == Units.Dim.LENGTH,
                v == null ? "null" : v.number + " " + v.unit + " " + v.dim);
        ok("双单位 25.4 mm → 含 in 读数", Units.dual("25.4 mm").contains("in"),
                Units.dual("25.4 mm"));
        ok("px 等非真实单位不换算（NaN）",
                Double.isNaN(Units.convert(1, "px", "mm", Units.Dim.LENGTH)),
                "" + Units.convert(1, "px", "mm", Units.Dim.LENGTH));
    }

    // ---------------- ② 公差判定边界 ----------------
    private static void tolerance() {
        System.out.println("-- 公差判定 --");
        Tolerance t = Tolerance.create();
        t.enabled = true;
        t.nominal = 10;
        t.upper = 0.1;
        t.lower = -0.1;
        t.scope = Tolerance.LENGTH;
        ok("名义值 10 → 合格", t.check(10, Units.Dim.LENGTH, "距离").verdict
                == Tolerance.Verdict.PASS, "");
        ok("上边界 10.1 → 合格（含端点）", t.check(10.1, Units.Dim.LENGTH, "距离").verdict
                == Tolerance.Verdict.PASS, "");
        ok("10.11 → 超上差", t.check(10.11, Units.Dim.LENGTH, "距离").verdict
                == Tolerance.Verdict.FAIL_HIGH, "");
        ok("下边界 9.9 → 合格（含端点）", t.check(9.9, Units.Dim.LENGTH, "距离").verdict
                == Tolerance.Verdict.PASS, "");
        ok("9.89 → 超下差", t.check(9.89, Units.Dim.LENGTH, "距离").verdict
                == Tolerance.Verdict.FAIL_LOW, "");
        ok("长度公差不作用于面积量纲",
                !t.applies(Units.Dim.AREA, "面积"), "");
        ok("文本路径「10.05 mm」→ 合格", t.check("10.05 mm", "距离").verdict
                == Tolerance.Verdict.PASS, "");
    }

    // ---------------- ③ 2D 几何与圆弧解析积分 ----------------
    private static void measure2d() {
        System.out.println("-- 2D 测量 --");
        float[] sq = {0, 0, 10, 0, 10, 10, 0, 10};
        ok("两点距离 3-4-5 = 5",
                near(Measure2D.distance(new float[]{0, 0, 3, 4}, 0, 1), 5, 1e-9),
                "" + Measure2D.distance(new float[]{0, 0, 3, 4}, 0, 1));
        ok("正方形面积 = 100", near(Measure2D.polygonArea(sq), 100, 1e-9),
                "" + Measure2D.polygonArea(sq));
        ok("正方形周长 = 40", near(Measure2D.perimeter(sq), 40, 1e-9),
                "" + Measure2D.perimeter(sq));
        float[] hv = {0, 0, 7, 3};
        ok("水平距离 = 7", near(Measure2D.horizontal(hv), 7, 1e-9),
                "" + Measure2D.horizontal(hv));
        ok("竖直距离 = 3", near(Measure2D.vertical(hv), 3, 1e-9),
                "" + Measure2D.vertical(hv));

        // 三点定半圆：A(0,0) B(5,5) C(10,0) → 圆心 (5,0) r=5，弧长 πr
        float[] arcPts = {0, 0, 5, 5, 10, 0};
        Measure2D.Arc arc = Measure2D.arc(arcPts);
        ok("三点定圆半径 r=5", arc != null && near(arc.radius, 5, 1e-6),
                arc == null ? "null" : "" + arc.radius);
        ok("三点定圆弧长 = π×5", arc != null && near(arc.length, Math.PI * 5, 1e-4),
                arc == null ? "null" : "" + arc.length);
        ok("共线三点不产生圆弧", Measure2D.arc(new float[]{0, 0, 5, 0, 10, 0}) == null, "");

        // 混合边界：上弧 + 回程弦
        ArrayList<Measure2D.ArcSeg> segs = new ArrayList<>();
        if (arc != null) segs.add(new Measure2D.ArcSeg(0, arc));
        float[] two = {0, 0, 10, 0};
        ok("混合边界周长 = 弧长 + 弦长",
                near(Measure2D.boundaryPerimeter(two, segs), Math.PI * 5 + 10, 1e-3),
                "" + Measure2D.boundaryPerimeter(two, segs));
        ok("半圆面积 = πr²/2（解析积分）",
                near(Measure2D.boundaryArea(two, segs), Math.PI * 25 / 2, 1e-2),
                "" + Measure2D.boundaryArea(two, segs));
        ok("比例尺：长度按 1 次方", near(Measure2D.scaledLength(10, 2), 20, 1e-9), "");
        ok("比例尺：面积按平方", near(Measure2D.scaledArea(10, 2), 40, 1e-9), "");
    }

    // ---------------- ④ DXF 图纸单位 ----------------
    private static void dxfUnits() {
        System.out.println("-- DXF $INSUNITS --");
        ok("$INSUNITS=4 → mm", "mm".equals(parseUnits(4)), parseUnits(4));
        ok("$INSUNITS=1 → in", "in".equals(parseUnits(1)), parseUnits(1));
        ok("未声明 $INSUNITS → 空", "".equals(parseUnits(-1)), "'" + parseUnits(-1) + "'");
    }

    private static String parseUnits(int code) {
        String header = "0\nSECTION\n2\nHEADER\n";
        String var = code < 0 ? "" : "9\n$INSUNITS\n70\n" + code + "\n";
        String tail = "0\nENDSEC\n0\nEOF\n";
        String text = header + var + tail;
        try {
            DxfParser.Result r = new DxfParser().parse(
                    new ByteArrayInputStream(text.getBytes("UTF-8")));
            return r == null || r.units == null ? "" : r.units;
        } catch (Exception e) {
            return "EX:" + e.getMessage();
        }
    }

    // ---------------- ⑤ 拾取索引 ----------------
    private static void pickIndex() {
        System.out.println("-- 精确拾取索引 --");
        ok("分块上限常量（2D 96 / 3D 72 / 硬上限 24 万）",
                PickIndex.CELL_LIMIT_2D == 96 && PickIndex.CELL_LIMIT_3D == 72
                        && PickIndex.HARD_MAX == 240000, "");
        float[] tri = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        PickIndex idx = PickIndex.build3D(tri);
        ok("3D 空间索引可构建", idx != null && idx.features != null,
                idx == null ? "null" : idx.features.size() + " 特征");
        int[] q = idx == null ? null : idx.query(0.2f, 0.2f, 0f, 3f);
        ok("邻近查询返回候选（不崩）", q != null,
                q == null ? "null" : q.length + " 个");
    }

    // ---------------- ⑥ 3D 几何 ----------------
    private static void solid() {
        System.out.println("-- 3D 测量 --");
        float[] tri = {0, 0, 0, 1, 0, 0, 0, 1, 0};
        ok("三角形面积 = 0.5", near(SolidMeasure.triArea(tri, 0), 0.5, 1e-9),
                "" + SolidMeasure.triArea(tri, 0));
        float[] n = SolidMeasure.triNormal(tri, 0);
        ok("平面法线 = +Z", n != null && near(Math.abs(n[2]), 1, 1e-6),
                n == null ? "null" : "(" + n[0] + "," + n[1] + "," + n[2] + ")");

        float[] cube = box(0, 0, 0, 10, 10, 10);
        double[] va = SolidMeasure.volumeArea(cube);
        ok("体积/表面积返回两值", va != null && va.length >= 2,
                va == null ? "null" : "[" + va[0] + ", " + va[1] + "]");
        if (va != null && va.length >= 2) {
            ok("10³ 立方体体积 = 1000", near(va[0], 1000, 1e-3), "" + va[0]);
            ok("10³ 立方体表面积 = 600", near(va[1], 600, 1e-3), "" + va[1]);
        }

        // 圆拟合：单位圆半径 5，π×D 用于一圈周长
        int seg = 64;
        float[] circle = new float[seg * 2];
        for (int i = 0; i < seg; i++) {
            double a = 2 * Math.PI * i / seg;
            circle[i * 2] = (float) (5 * Math.cos(a));
            circle[i * 2 + 1] = (float) (5 * Math.sin(a));
        }
        CircleFit.Circle c = CircleFit.fromPolyline(circle, false);
        ok("整圆拟合 r=5", c != null && near(c.r, 5, 1e-3),
                c == null ? "null" : "" + c.r);
        ok("一圈周长 π×Ø = 10π", c != null && near(Math.PI * 2 * c.r, 10 * Math.PI, 1e-3),
                c == null ? "null" : "" + (Math.PI * 2 * c.r));

        // 面轮廓：立方体顶面 10×10 → 周长 40
        int seed = SolidMeasure.nearestTri(cube, 5, 5, 10);
        FaceOutline fo = FaceOutline.build(cube, seed, SolidMeasure.planeTol(cube), 20f);
        ok("面轮廓提取成功", fo != null && fo.ok(),
                fo == null ? "null" : fo.reason);
        ok("10×10 面周长 = 40", fo != null && near(fo.perimeter, 40, 1e-3),
                fo == null ? "null" : "" + fo.perimeter);
    }

    // ---------------- ⑦ 圈长 / 粘圈胶条展开长度 ----------------
    private static void ringAndOutline() {
        System.out.println("-- 圈长 / 胶条圈长 --");
        float[] torus = torus(15, 2.5, 64, 16);
        ProfileSlice.Result r = ProfileSlice.ring(torus, 17.5f, 0, 0, 30f);
        ok("胶条圈切出外/内双环", r != null && r.ok() && r.closedCount >= 2,
                r == null ? "null" : r.reason + " / " + r.closedCount + " 环");
        ok("胶条展开长度 = (外圈+内圈)/2 = 2π×15",
                r != null && near(r.perimeter, 2 * Math.PI * 15, 0.5),
                r == null ? "null" : "" + r.perimeter);

        // 截面截交：方盒垂直截面周长 = 40
        float[] cube = box(0, 0, 0, 10, 10, 10);
        ProfileSlice.Result s = ProfileSlice.build(cube, new float[]{1, 0, 0},
                5, 5, 5, 20f);
        ok("平面截交能出闭合环", s != null && s.ok(),
                s == null ? "null" : s.reason);
        ok("10×10 截面周长 = 40", s != null && near(s.perimeter, 40, 1e-3),
                s == null ? "null" : "" + s.perimeter);
    }

    // ---------------- 夹具 ----------------
    private static float[] box(float x, float y, float z, float sx, float sy, float sz) {
        float x1 = x + sx, y1 = y + sy, z1 = z + sz;
        float[] q = {
                // 底 z
                x, y, z, x1, y, z, x1, y1, z, x, y, z, x1, y1, z, x, y1, z,
                // 顶 z1
                x, y, z1, x, y1, z1, x1, y1, z1, x, y, z1, x1, y1, z1, x1, y, z1,
                // 前 y
                x, y, z, x, y, z1, x1, y, z1, x, y, z, x1, y, z1, x1, y, z,
                // 后 y1
                x, y1, z, x1, y1, z, x1, y1, z1, x, y1, z, x1, y1, z1, x, y1, z1,
                // 左 x
                x, y, z, x, y1, z, x, y1, z1, x, y, z, x, y1, z1, x, y, z1,
                // 右 x1
                x1, y, z, x1, y, z1, x1, y1, z1, x1, y, z, x1, y1, z1, x1, y1, z,
        };
        float[] out = new float[q.length];
        System.arraycopy(q, 0, out, 0, q.length);
        return out;
    }

    private static float[] torus(double R, double r, int seg, int ringSeg) {
        ArrayList<float[]> tl = new ArrayList<>();
        for (int i = 0; i < seg; i++) {
            double ta = 2 * Math.PI * i / seg, tb = 2 * Math.PI * (i + 1) / seg;
            for (int j = 0; j < ringSeg; j++) {
                double pa = 2 * Math.PI * j / ringSeg, pb = 2 * Math.PI * (j + 1) / ringSeg;
                float[] A = tp(R, r, ta, pa), B = tp(R, r, tb, pa);
                float[] C = tp(R, r, tb, pb), D = tp(R, r, ta, pb);
                quad(tl, A, B, C, D);
            }
        }
        float[] out = new float[tl.size() * 9];
        int o = 0;
        for (float[] t : tl) {
            System.arraycopy(t, 0, out, o, 9);
            o += 9;
        }
        return out;
    }

    private static float[] tp(double R, double r, double t, double p) {
        return new float[]{(float) ((R + r * Math.cos(p)) * Math.cos(t)),
                (float) ((R + r * Math.cos(p)) * Math.sin(t)),
                (float) (r * Math.sin(p))};
    }

    private static void quad(ArrayList<float[]> tl, float[] a, float[] b, float[] c, float[] d) {
        tl.add(new float[]{a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]});
        tl.add(new float[]{a[0], a[1], a[2], c[0], c[1], c[2], d[0], d[1], d[2]});
    }
}
