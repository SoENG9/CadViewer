package com.workbuddy.cadviewer;

/**
 * 结果条统一装饰（v1.9.0）：双单位换算 + 公差判定。
 *
 * 2D / 3D 的十几种测量模式共用「主值 + 明细」回调，所有格式化差异都收敛在
 * {@link Units#parse(String)} 里，这里只做一次解析即可覆盖全部模式，
 * 不需要逐个改 notifyMeasure 分支。
 */
public final class ResultDecorator {

    private ResultDecorator() {}

    /** 合格绿 / 超差红（工程惯例，与股票涨跌无关）。未启用公差时为 null，保持原琥珀色。 */
    public static final int COLOR_PASS = 0xFF66BB6A;
    public static final int COLOR_FAIL = 0xFFFF5252;

    public static final class Out {
        public String main = "";
        public String detail = "";
        public Integer color = null;   // null = 使用默认强调色
        public String dual = "";
        public String verdict = "";
    }

    public static Out decorate(String main, String detail,
                               boolean dualEnabled, Tolerance tol, String mode) {
        Out o = new Out();
        o.main = main == null ? "" : main;
        o.detail = detail == null ? "" : detail;
        if (o.main.isEmpty() || tol == null) return o;

        Units.Value v = Units.parse(o.main);
        o.dual = dualEnabled ? Units.dual(v) : "";
        Tolerance.Result r = tol.check(o.main, mode);
        o.verdict = r.tag;

        StringBuilder sb = new StringBuilder(o.detail);
        if (!o.dual.isEmpty()) append(sb, o.dual);
        if (!o.verdict.isEmpty()) append(sb, o.verdict);
        o.detail = sb.toString();

        if (r.failed()) o.color = COLOR_FAIL;
        else if (r.verdict == Tolerance.Verdict.PASS) o.color = COLOR_PASS;
        return o;
    }

    /** 测量记录列表里每条的附加说明（换算 + 判定），不改原文本。 */
    public static String entrySuffix(String main, boolean dualEnabled, Tolerance tol, String mode) {
        if (main == null || main.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        if (dualEnabled) {
            String d = Units.dual(main);
            if (!d.isEmpty()) sb.append(" · ").append(d);
        }
        if (tol != null) {
            Tolerance.Result r = tol.check(main, mode);
            if (!r.tag.isEmpty()) sb.append(" · ").append(r.tag);
        }
        return sb.toString();
    }

    /** 记录条目的显示颜色：超差红、合格绿、其余 null。 */
    public static Integer entryColor(String main, Tolerance tol, String mode) {
        if (tol == null || main == null || main.isEmpty()) return null;
        Tolerance.Result r = tol.check(main, mode);
        if (r.failed()) return COLOR_FAIL;
        if (r.verdict == Tolerance.Verdict.PASS) return COLOR_PASS;
        return null;
    }

    private static void append(StringBuilder sb, String s) {
        if (s == null || s.isEmpty()) return;
        if (sb.length() > 0) sb.append(" · ");
        sb.append(s);
    }
}
