package com.workbuddy.cadviewer;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单位换算与「双单位并排」显示（v1.9.0）。
 *
 * 纯 Java，不依赖 Android API，可在桌面 JVM 上回归。
 * 约定：所有测量结果的第一个「数值 + 紧邻单位」视为主值；
 * 公制主值换算成英制，英制主值换算成公制，角度 / 像素不换算。
 */
public final class Units {

    private Units() {}

    public static final double MM_PER_INCH = 25.4;

    public enum Dim { LENGTH, AREA, VOLUME, ANGLE, UNKNOWN }

    /** 从结果文本里解析出的主值。 */
    public static final class Value {
        public double number = Double.NaN;
        public String unit = "";
        public Dim dim = Dim.UNKNOWN;

        public boolean valid() {
            return !Double.isNaN(number) && dim != Dim.UNKNOWN && dim != Dim.ANGLE;
        }
    }

    private static final Pattern NUMBER = Pattern.compile("[-+]?\\d+(?:\\.\\d+)?");
    // 单位本身可能含数字（mm2 / in2 / cm3），不能排除 \d；
    // 但「· , ; ( ) 空白」仍排除，保证「X 12.345 · Y 6.789 mm」这类并列坐标不被误判。
    private static final Pattern UNIT_TOKEN = Pattern.compile("^[^\\s,;·()]+");

    /**
     * 解析结果文本的主值。只认第一个数值后面紧邻的单位；
     * 像「X 12.345 · Y 6.789 mm」这种并列坐标（第一个数值后面不是单位）返回无效，
     * 避免把第二个坐标误当主值换算。
     */
    public static Value parse(String text) {
        Value v = new Value();
        if (text == null) return v;
        Matcher num = NUMBER.matcher(text);
        if (!num.find()) return v;
        int end = num.end();
        String tail = text.substring(end);
        int k = 0;
        while (k < tail.length() && Character.isWhitespace(tail.charAt(k))) k++;
        Matcher ut = UNIT_TOKEN.matcher(tail.substring(k));
        if (!ut.find()) return v;                  // 数值后没有紧邻单位
        String unit = normalize(ut.group());
        Dim dim = dimOf(unit);
        if (dim == Dim.UNKNOWN || dim == Dim.ANGLE) {
            // 角度也要能读出数值（公差判定用），但不做换算
            v.number = parseDouble(num.group());
            v.unit = unit;
            v.dim = dim;
            return v;
        }
        if (lengthFactor(unit) <= 0) return v;     // px / 未知单位：不换算
        v.number = parseDouble(num.group());
        v.unit = unit;
        v.dim = dim;
        return v;
    }

    private static double parseDouble(String s) {
        try { return Double.parseDouble(s); }
        catch (NumberFormatException e) { return Double.NaN; }
    }

    /** 统一上标与常见别名，返回可识别的小写单位串。 */
    private static String normalize(String s) {
        if (s == null) return "";
        String u = s.trim().toLowerCase(Locale.US);
        u = u.replace('²', '2').replace('³', '3');
        u = u.replace("µ", "u").replace("μ", "u");
        // 去掉尾随标点（如句号）
        while (u.endsWith(".") || u.endsWith("。")) u = u.substring(0, u.length() - 1);
        return u;
    }

    /** 量纲判定：先看待换算单位名的幂次，再判角度。 */
    public static Dim dimOf(String unit) {
        if (unit == null) return Dim.UNKNOWN;
        String u = normalize(unit);
        if (u.endsWith("3") || u.endsWith("cu") || u.contains("mm3") || u.contains("cm3")
                || u.contains("in3") || u.contains("ft3")) return Dim.VOLUME;
        if (u.endsWith("2") || u.contains("mm2") || u.contains("cm2")
                || u.contains("in2") || u.contains("ft2")) return Dim.AREA;
        if (u.equals("°") || u.equals("deg") || u.equals("degree")
                || u.equals("rad") || u.equals("grad")) return Dim.ANGLE;
        if (lengthFactor(u) > 0) return Dim.LENGTH;
        return Dim.UNKNOWN;
    }

    /** 1 个该长度单位等于多少 mm；不能识别返回 -1（px 等非真实单位也不换算）。 */
    private static double lengthFactor(String unit) {
        String u = normalize(unit);
        // 去掉面积 / 体积幂次后缀，得到基础长度单位
        String base = u;
        if (base.endsWith("2") || base.endsWith("3")) base = base.substring(0, base.length() - 1);
        if (base.equals("mm")) return 1.0;
        if (base.equals("cm")) return 10.0;
        if (base.equals("dm")) return 100.0;
        if (base.equals("m")) return 1000.0;
        if (base.equals("km")) return 1e6;
        if (base.equals("um")) return 0.001;
        if (base.equals("in") || base.equals("inch") || base.equals("\"") || base.equals("inches"))
            return MM_PER_INCH;
        if (base.equals("ft") || base.equals("'")) return 304.8;
        if (base.equals("yd")) return 914.4;
        if (base.equals("mil")) return 0.0254;
        return -1;   // px / 图纸单位 / 未知
    }

    private static boolean isImperial(String unit) {
        String u = normalize(unit);
        String base = u;
        if (base.endsWith("2") || base.endsWith("3")) base = base.substring(0, base.length() - 1);
        return base.equals("in") || base.equals("inch") || base.equals("\"")
                || base.equals("inches") || base.equals("ft") || base.equals("'")
                || base.equals("yd") || base.equals("mil");
    }

    /** 该单位在指定量纲下换算到「mm 的幂」的系数。 */
    private static double factor(String unit, Dim dim) {
        double f = lengthFactor(unit);
        if (f <= 0) return -1;
        if (dim == Dim.AREA) return f * f;
        if (dim == Dim.VOLUME) return f * f * f;
        return f;
    }

    /** 数值换算：v 个 from 单位 = ? 个 to 单位。失败返回 NaN。 */
    public static double convert(double v, String from, String to, Dim dim) {
        double a = factor(from, dim), b = factor(to, dim);
        if (a <= 0 || b <= 0) return Double.NaN;
        return v * a / b;
    }

    /** 目标单位：公制主值给英制，英制主值给公制。 */
    public static String counterpart(String unit, Dim dim) {
        String suffix = dim == Dim.AREA ? "²" : dim == Dim.VOLUME ? "³" : "";
        return isImperial(unit) ? "mm" + suffix : "in" + suffix;
    }

    /** 双单位换算文本，如「0.500 in²」；不适用时返回空串。 */
    public static String dual(String text) {
        return dual(parse(text));
    }

    public static String dual(Value v) {
        if (v == null || !v.valid()) return "";
        String to = counterpart(v.unit, v.dim);
        double x = convert(v.number, v.unit, to, v.dim);
        if (Double.isNaN(x)) return "";
        return fmt(x) + " " + to;
    }

    /** 自适应小数位：大数少位、小数多位，避免「0.0000」或长串。 */
    public static String fmt(double x) {
        double a = Math.abs(x);
        if (a >= 1000) return String.format(Locale.US, "%.1f", x);
        if (a >= 100) return String.format(Locale.US, "%.2f", x);
        if (a >= 1) return String.format(Locale.US, "%.3f", x);
        return String.format(Locale.US, "%.4f", x);
    }
}
