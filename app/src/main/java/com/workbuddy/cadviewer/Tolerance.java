package com.workbuddy.cadviewer;

import org.json.JSONObject;

import java.util.Locale;

/**
 * 尺寸公差判定（v1.9.0）：给当前测量结果输入名义值与上 / 下偏差，
 * 直接给出「合格 / 超差」，超差项在结果条与测量记录里标红。
 *
 * 纯 Java（org.json 除外），可 JVM 回归。
 */
public final class Tolerance {

    /** 适用范围。ALL=所有可解析数值；其余为量纲；模式关键字走 custom。 */
    public static final String ALL = "全部数值";
    public static final String LENGTH = "长度";
    public static final String AREA = "面积";
    public static final String VOLUME = "体积";
    public static final String ANGLE = "角度";
    public static final String DIAMETER = "孔径/直径";
    public static final String CUSTOM = "按测量模式";

    public static final String[] SCOPES = { ALL, LENGTH, DIAMETER, AREA, VOLUME, ANGLE, CUSTOM };

    public boolean enabled = false;
    public double nominal = 0.0;
    public double upper = 0.1;      // 上偏差（相对名义值）
    public double lower = -0.1;     // 下偏差（相对名义值）
    public String scope = LENGTH;
    public String customKeyword = "";   // scope=CUSTOM 时，模式名包含该关键字才判定

    public enum Verdict { NA, PASS, FAIL_HIGH, FAIL_LOW }

    public static final class Result {
        public Verdict verdict = Verdict.NA;
        public double deviation = Double.NaN;
        public String tag = "";
        public boolean applicable() { return verdict != Verdict.NA; }
        public boolean failed() {
            return verdict == Verdict.FAIL_HIGH || verdict == Verdict.FAIL_LOW;
        }
    }

    private Tolerance() {}

    public static Tolerance create() { return new Tolerance(); }

    /** 对称公差快捷构造。 */
    public static Tolerance symmetric(double nominal, double t) {
        Tolerance t2 = new Tolerance();
        t2.enabled = true;
        t2.nominal = nominal;
        t2.upper = Math.abs(t);
        t2.lower = -Math.abs(t);
        return t2;
    }

    /** 修正用户输入：上偏差不得小于下偏差，非法时交换。 */
    public void normalize() {
        if (lower > upper) { double t = lower; lower = upper; upper = t; }
        if (Double.isNaN(nominal)) nominal = 0;
        if (Double.isNaN(upper)) upper = 0;
        if (Double.isNaN(lower)) lower = 0;
    }

    /** 该结果是否落在公差适用范围。 */
    public boolean applies(Units.Dim dim, String mode) {
        if (!enabled) return false;
        if (ALL.equals(scope)) return dim != Units.Dim.UNKNOWN;
        if (LENGTH.equals(scope)) return dim == Units.Dim.LENGTH;
        if (AREA.equals(scope)) return dim == Units.Dim.AREA;
        if (VOLUME.equals(scope)) return dim == Units.Dim.VOLUME;
        if (ANGLE.equals(scope)) return dim == Units.Dim.ANGLE;
        if (DIAMETER.equals(scope)) {
            String m = mode == null ? "" : mode;
            return dim == Units.Dim.LENGTH
                    && (m.contains("孔径") || m.contains("直径") || m.contains("半径"));
        }
        if (CUSTOM.equals(scope)) {
            String m = mode == null ? "" : mode;
            return !customKeyword.isEmpty() && m.contains(customKeyword);
        }
        return false;
    }

    /** 判定一个数值（value 需与 nominal 同一单位同一量纲）。 */
    public Result check(double value, Units.Dim dim, String mode) {
        Result r = new Result();
        if (!applies(dim, mode) || Double.isNaN(value)) return r;
        double dev = value - nominal;
        r.deviation = dev;
        double eps = 1e-9;
        if (dev > upper + eps) r.verdict = Verdict.FAIL_HIGH;
        else if (dev < lower - eps) r.verdict = Verdict.FAIL_LOW;
        else r.verdict = Verdict.PASS;
        r.tag = tag(r);
        return r;
    }

    /** 直接从结果文本判定（解析主值 + 单位量纲）。 */
    public Result check(String mainText, String mode) {
        Units.Value v = Units.parse(mainText);
        if (Double.isNaN(v.number)) return new Result();
        return check(v.number, v.dim, mode);
    }

    private String tag(Result r) {
        if (r.verdict == Verdict.NA) return "";
        String dev = String.format(Locale.US, "%+.3f", r.deviation);
        if (r.verdict == Verdict.PASS) return "✓ 合格 " + dev;
        String limit = r.verdict == Verdict.FAIL_HIGH
                ? String.format(Locale.US, "%+.3f", upper)
                : String.format(Locale.US, "%+.3f", lower);
        return "✗ 超差 " + dev + "（限 " + limit + "）";
    }

    /** 设置摘要，显示在按钮 / 对话框标题上。 */
    public String summary() {
        if (!enabled) return "公差：未启用";
        return String.format(Locale.US, "公差：%.3f %+.3f/%+.3f · %s",
                nominal, lower, upper, scope);
    }

    public String toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("en", enabled);
            o.put("n", nominal);
            o.put("u", upper);
            o.put("l", lower);
            o.put("s", scope);
            o.put("k", customKeyword);
        } catch (Exception ignored) { }
        return o.toString();
    }

    public static Tolerance fromJson(String json) {
        Tolerance t = new Tolerance();
        try {
            JSONObject o = new JSONObject(json == null || json.isEmpty() ? "{}" : json);
            t.enabled = o.optBoolean("en", false);
            t.nominal = o.optDouble("n", 0);
            t.upper = o.optDouble("u", 0.1);
            t.lower = o.optDouble("l", -0.1);
            t.scope = o.optString("s", LENGTH);
            t.customKeyword = o.optString("k", "");
        } catch (Exception ignored) { }
        t.normalize();
        return t;
    }
}
