package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** v1.9.0 回归：单位换算 / 公差判定 / 结果装饰 / 圆弧边界精确面积。纯 JVM。 */
public class Probe21 {

    private static int pass = 0, fail = 0;

    private static void ok(String name, boolean cond, String extra) {
        if (cond) { pass++; System.out.println("  PASS  " + name); }
        else { fail++; System.out.println("  FAIL  " + name + (extra == null ? "" : "  → " + extra)); }
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-6; }
    private static boolean near(double a, double b, double eps) { return Math.abs(a - b) < eps; }

    public static void main(String[] args) {
        System.out.println("=== v1.9.0 回归 Probe21 ===");

        // ---------- 1. Units：主值解析 ----------
        System.out.println("\n[1] Units 主值解析");
        ok("长度 12.70 mm → 12.7/LENGTH", p("长度 12.70 mm", 12.7, Units.Dim.LENGTH), s(Units.parse("长度 12.70 mm")));
        ok("面积 mm² → AREA", Units.parse("面积 645.16 mm²").dim == Units.Dim.AREA, s(Units.parse("面积 645.16 mm²")));
        ok("体积 mm³ → VOLUME", Units.parse("体积 16387.064 mm³").dim == Units.Dim.VOLUME, s(Units.parse("体积 16387.064 mm³")));
        ok("夹角 ° → ANGLE 且不做换算", Units.parse("夹角 45.00°").dim == Units.Dim.ANGLE
                && !Units.parse("夹角 45.00°").valid(), s(Units.parse("夹角 45.00°")));
        ok("R 前缀不干扰", p("R 12.34 mm · 直径 Ø 24.68 mm", 12.34, Units.Dim.LENGTH), s(Units.parse("R 12.34 mm · 直径 Ø 24.68 mm")));
        ok("Ø 前缀不干扰", p("Ø 20.00 mm", 20.0, Units.Dim.LENGTH), s(Units.parse("Ø 20.00 mm")));
        ok("并列坐标不误把第二个数当主值", !Units.parse("X 12.345 · Y 6.789 mm").valid(), s(Units.parse("X 12.345 · Y 6.789 mm")));
        ok("px 不参与换算", !Units.parse("长度 100 px").valid(), s(Units.parse("长度 100 px")));
        ok("多值结果取第一个带单位的数值", p("弧长 31.42 mm · 半径 10.00 mm", 31.42, Units.Dim.LENGTH), s(Units.parse("弧长 31.42 mm · 半径 10.00 mm")));
        ok("上标 2/3 别名", Units.parse("面积 1.00 in2").dim == Units.Dim.AREA
                && Units.parse("体积 1.00 cm3").dim == Units.Dim.VOLUME, "");

        // ---------- 2. Units：换算 ----------
        System.out.println("\n[2] Units 换算");
        ok("1 in = 25.4 mm", near(Units.convert(1, "in", "mm", Units.Dim.LENGTH), 25.4), "");
        ok("1 in² = 645.16 mm²", near(Units.convert(1, "in2", "mm2", Units.Dim.AREA), 645.16), "");
        ok("1 in³ = 16387.064 mm³", near(Units.convert(1, "in3", "mm3", Units.Dim.VOLUME), 16387.064, 1e-3), "");
        ok("25.40 mm → 1.000 in", Units.dual("长度 25.40 mm").contains("1.000 in"), Units.dual("长度 25.40 mm"));
        ok("1.000 in → 25.400 mm", Units.dual("长度 1.000 in").contains("25.400 mm"), Units.dual("长度 1.000 in"));
        ok("645.16 mm² → 1.000 in²", Units.dual("面积 645.16 mm²").contains("1.000 in²"), Units.dual("面积 645.16 mm²"));
        ok("16387.064 mm³ → 1.000 in³", Units.dual("体积 16387.064 mm³").contains("1.000 in³"), Units.dual("体积 16387.064 mm³"));
        ok("角度不换算", Units.dual("夹角 45.00°").isEmpty(), Units.dual("夹角 45.00°"));
        ok("px 不换算", Units.dual("长度 100 px").isEmpty(), Units.dual("长度 100 px"));
        ok("cm 主值给 inch", Units.dual("长度 2.54 cm").contains("1.000 in"), Units.dual("长度 2.54 cm"));

        // ---------- 3. Tolerance ----------
        System.out.println("\n[3] Tolerance 判定");
        Tolerance t = Tolerance.symmetric(10.0, 0.1);
        t.scope = Tolerance.ALL;
        ok("10.05 合格", t.check(10.05, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.PASS, "");
        ok("10.2 超上限", t.check(10.2, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.FAIL_HIGH, "");
        ok("9.8 超下限", t.check(9.8, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.FAIL_LOW, "");
        ok("边界 10.1 合格", t.check(10.1, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.PASS, "");
        ok("边界 9.9 合格", t.check(9.9, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.PASS, "");
        ok("超差文案含「超差」", t.check(10.2, Units.Dim.LENGTH, "").tag.contains("超差"), t.check(10.2, Units.Dim.LENGTH, "").tag);
        ok("合格文案含「合格」", t.check(10.05, Units.Dim.LENGTH, "").tag.contains("合格"), t.check(10.05, Units.Dim.LENGTH, "").tag);
        ok("偏差 = +0.200", near(t.check(10.2, Units.Dim.LENGTH, "").deviation, 0.2), "");
        Tolerance off = Tolerance.symmetric(10, 0.1); off.enabled = false;
        ok("未启用 → NA", off.check(10.5, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.NA, "");
        Tolerance len = Tolerance.symmetric(10, 0.1); len.scope = Tolerance.LENGTH;
        ok("长度作用域下不判面积", len.check(10.5, Units.Dim.AREA, "").verdict == Tolerance.Verdict.NA, "");
        ok("长度作用域下判长度", len.check(10.5, Units.Dim.LENGTH, "").failed(), "");
        Tolerance dia = Tolerance.symmetric(20, 0.05); dia.scope = Tolerance.DIAMETER;
        ok("孔径作用域命中孔径模式", dia.check(20.1, Units.Dim.LENGTH, "孔径").failed(), "");
        ok("孔径作用域不命中自由长度", dia.check(20.1, Units.Dim.LENGTH, "自由长度").verdict == Tolerance.Verdict.NA, "");
        Tolerance cus = Tolerance.symmetric(20, 0.05); cus.scope = Tolerance.CUSTOM; cus.customKeyword = "壁厚";
        ok("自定义模式关键字命中", cus.check(20.1, Units.Dim.LENGTH, "壁厚").failed(), "");
        ok("自定义模式关键字不命中", cus.check(20.1, Units.Dim.LENGTH, "孔径").verdict == Tolerance.Verdict.NA, "");
        Tolerance ang = Tolerance.symmetric(45, 1); ang.scope = Tolerance.ANGLE;
        ok("角度作用域可判角度", ang.check(47, Units.Dim.ANGLE, "夹角").failed(), "");
        Tolerance swap = Tolerance.create(); swap.enabled = true; swap.upper = -0.5; swap.lower = 0.5; swap.normalize();
        ok("上下偏差倒置自动交换", swap.upper == 0.5 && swap.lower == -0.5, "");
        Tolerance rt = Tolerance.fromJson(t.toJson());
        ok("JSON 往返保持数值", rt.enabled == t.enabled && near(rt.nominal, t.nominal)
                && near(rt.upper, t.upper) && near(rt.lower, t.lower), rt.toJson());
        ok("从结果文本直接判定", t.check("长度 10.20 mm", "自由长度").failed(), "");
        ok("非对称公差", asymCheck(), "");

        // ---------- 4. ResultDecorator ----------
        System.out.println("\n[4] ResultDecorator");
        ResultDecorator.Out o1 = ResultDecorator.decorate("长度 25.40 mm", "自由长度 · 已取 2 点", true, Tolerance.create(), "自由长度");
        ok("双单位追加到明细", o1.detail.contains("1.000 in"), o1.detail);
        ok("未启用公差不改主值颜色", o1.color == null && o1.main.equals("长度 25.40 mm"), "");
        Tolerance tf = Tolerance.symmetric(25.4, 0.1); tf.scope = Tolerance.ALL;
        ResultDecorator.Out o2 = ResultDecorator.decorate("长度 25.80 mm", "自由长度", false, tf, "自由长度");
        ok("超差标红", o2.color != null && o2.color == ResultDecorator.COLOR_FAIL, "");
        ok("超差文案进明细", o2.detail.contains("超差"), o2.detail);
        ResultDecorator.Out o3 = ResultDecorator.decorate("长度 25.40 mm", "自由长度", false, tf, "自由长度");
        ok("合格标绿", o3.color != null && o3.color == ResultDecorator.COLOR_PASS, "");
        ResultDecorator.Out o4 = ResultDecorator.decorate("", "请继续取点", true, tf, "自由长度");
        ok("空主值不装饰", o4.detail.equals("请继续取点") && o4.color == null, "");
        ok("记录条目后缀含判定", ResultDecorator.entrySuffix("长度 25.80 mm", false, tf, "自由长度").contains("超差"), "");
        ok("记录条目颜色", ResultDecorator.entryColor("长度 25.80 mm", tf, "自由长度") != null, "");

        // ---------- 5. Measure2D 圆弧边界面积 ----------
        System.out.println("\n[5] 圆弧边界精确面积");
        float[] square = {0,0, 1,0, 1,1, 0,1};
        ok("正方形鞋带 = 1", near(Measure2D.polygonArea(square), 1.0), "");
        ok("带符号面积逆时针为正", near(Measure2D.signedArea(square), 1.0), "");
        float[] cw = {0,0, 0,1, 1,1, 1,0};
        ok("带符号面积顺时针为负", near(Measure2D.signedArea(cw), -1.0), "");
        ok("无弧段时 boundaryArea == polygonArea", near(Measure2D.boundaryArea(square, null), 1.0), "");
        ok("无弧段时 boundaryPerimeter == perimeter", near(Measure2D.boundaryPerimeter(square, null), Measure2D.perimeter(square)), "");

        // 半圆：点 (1,0) → (-1,0) 走上半圆（逆时针），再沿直径闭合
        float[] half = {1,0, -1,0};
        Measure2D.Arc upper = Measure2D.arc(new float[]{1,0, 0,1, -1,0});
        ok("上半圆三点定弧 sweep=+π", upper != null && near(upper.sweep, Math.PI, 1e-9), upper == null ? "null" : "sw=" + upper.sweep);
        List<Measure2D.ArcSeg> halfSegs = new ArrayList<>();
        halfSegs.add(new Measure2D.ArcSeg(0, upper));
        ok("半圆面积 = π/2", near(Measure2D.boundaryArea(half, halfSegs), Math.PI / 2, 1e-9),
                String.valueOf(Measure2D.boundaryArea(half, halfSegs)));
        ok("半圆周长 = π + 2", near(Measure2D.boundaryPerimeter(half, halfSegs), Math.PI + 2, 1e-9),
                String.valueOf(Measure2D.boundaryPerimeter(half, halfSegs)));

        // 整圆：两个半圆弧
        Measure2D.Arc lower = Measure2D.arc(new float[]{-1,0, 0,-1, 1,0});
        List<Measure2D.ArcSeg> circleSegs = new ArrayList<>();
        circleSegs.add(new Measure2D.ArcSeg(0, upper));
        circleSegs.add(new Measure2D.ArcSeg(1, lower));
        ok("整圆面积 = π", near(Measure2D.boundaryArea(half, circleSegs), Math.PI, 1e-9),
                String.valueOf(Measure2D.boundaryArea(half, circleSegs)));
        ok("整圆周长 = 2π", near(Measure2D.boundaryPerimeter(half, circleSegs), 2 * Math.PI, 1e-9),
                String.valueOf(Measure2D.boundaryPerimeter(half, circleSegs)));

        // 正方形底边改成外凸半圆（r=0.5，向下凸，sweep=+π）→ 1 + π/8
        Measure2D.Arc bulge = Measure2D.arc(new float[]{0,0, 0.5f,-0.5f, 1,0});
        ok("外凸弧 sweep=+π / r=0.5", bulge != null && near(bulge.sweep, Math.PI, 1e-9) && near(bulge.radius, 0.5, 1e-9),
                bulge == null ? "null" : "sw=" + bulge.sweep + " r=" + bulge.radius);
        List<Measure2D.ArcSeg> bulgeSegs = new ArrayList<>();
        bulgeSegs.add(new Measure2D.ArcSeg(0, bulge));
        double expectBulge = 1.0 + Math.PI / 8;
        ok("外凸半圆增加面积 1+π/8", near(Measure2D.boundaryArea(square, bulgeSegs), expectBulge, 1e-9),
                String.valueOf(Measure2D.boundaryArea(square, bulgeSegs)) + " expect " + expectBulge);

        // 内凹半圆（sweep=-π）→ 1 - π/8
        Measure2D.Arc notch = Measure2D.arc(new float[]{0,0, 0.5f,0.5f, 1,0});
        ok("内凹弧 sweep=-π", notch != null && near(notch.sweep, -Math.PI, 1e-9),
                notch == null ? "null" : "sw=" + notch.sweep);
        List<Measure2D.ArcSeg> notchSegs = new ArrayList<>();
        notchSegs.add(new Measure2D.ArcSeg(0, notch));
        double expectNotch = 1.0 - Math.PI / 8;
        ok("内凹半圆减少面积 1-π/8", near(Measure2D.boundaryArea(square, notchSegs), expectNotch, 1e-9),
                String.valueOf(Measure2D.boundaryArea(square, notchSegs)) + " expect " + expectNotch);

        // 圆弧 + 直线混合：直角三角形 (0,0),(2,0),(0,2)，底边外凸半圆 r=1 → 2 + π/2
        float[] tri = {0,0, 2,0, 0,2};
        Measure2D.Arc triArc = Measure2D.arc(new float[]{0,0, 1,-1, 2,0});
        List<Measure2D.ArcSeg> triSegs = new ArrayList<>();
        triSegs.add(new Measure2D.ArcSeg(0, triArc));
        ok("弧+直线混合面积 = 2+π/2", near(Measure2D.boundaryArea(tri, triSegs), 2 + Math.PI / 2, 1e-9),
                String.valueOf(Measure2D.boundaryArea(tri, triSegs)));

        // 弧段索引越界安全回退
        List<Measure2D.ArcSeg> bad = new ArrayList<>();
        bad.add(new Measure2D.ArcSeg(99, bulge));
        ok("越界弧段被忽略", near(Measure2D.boundaryArea(square, bad), 1.0), "");
        ok("null 弧段被忽略", near(Measure2D.boundaryArea(square, java.util.Arrays.asList((Measure2D.ArcSeg) null)), 1.0), "");

        // 顺时针取点 + 弧段：底边 (1,0)→(0,0) 向下凸，sweep=-π，符号应与鞋带同为负
        float[] sqCw = {0,0, 0,1, 1,1, 1,0};
        Measure2D.Arc bulgeCw = Measure2D.arc(new float[]{1,0, 0.5f,-0.5f, 0,0});
        ok("顺时针外凸弧 sweep=-π", bulgeCw != null && near(bulgeCw.sweep, -Math.PI, 1e-9),
                bulgeCw == null ? "null" : "sw=" + bulgeCw.sweep);
        List<Measure2D.ArcSeg> cwSegs = new ArrayList<>();
        cwSegs.add(new Measure2D.ArcSeg(3, bulgeCw));   // 索引 3 的边 (1,0)→(0,0)
        ok("顺时针取点弧段不误符号", near(Measure2D.boundaryArea(sqCw, cwSegs), 1.0 + Math.PI / 8, 1e-9),
                String.valueOf(Measure2D.boundaryArea(sqCw, cwSegs)));

        System.out.println("\n结果：PASS=" + pass + "  FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    private static boolean asymCheck() {
        Tolerance t = Tolerance.create();
        t.enabled = true; t.nominal = 10; t.upper = 0.3; t.lower = -0.1; t.scope = Tolerance.ALL;
        return t.check(10.2, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.PASS
                && t.check(10.4, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.FAIL_HIGH
                && t.check(9.8, Units.Dim.LENGTH, "").verdict == Tolerance.Verdict.FAIL_LOW;
    }

    private static boolean p(String text, double num, Units.Dim dim) {
        Units.Value v = Units.parse(text);
        return near(v.number, num) && v.dim == dim && v.valid();
    }

    private static String s(Units.Value v) {
        return String.format(Locale.US, "num=%s unit=%s dim=%s valid=%s",
                v.number, v.unit, v.dim, v.valid());
    }
}
