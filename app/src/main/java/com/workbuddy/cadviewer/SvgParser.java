package com.workbuddy.cadviewer;

import android.graphics.Color;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SVG -> 2D 图元（复用 DxfParser.Result 结构）。
 * 支持 g/svg/transform、line/rect/circle/ellipse/polyline/polygon/path/text，
 * path 支持 M L H V C S Q T A Z（含相对坐标与隐式重复参数组）。
 */
public class SvgParser {

    private static final Pattern NUM =
            Pattern.compile("[+-]?(?:[0-9]*\\.[0-9]+|[0-9]+\\.?)(?:[eE][+-]?[0-9]+)?");
    private static final Pattern TRANSFORM =
            Pattern.compile("(\\w+)\\s*\\(([^)]*)\\)");

    private static final Map<String, Integer> NAMED = new HashMap<>();
    static {
        NAMED.put("black", 0xFF000000);
        NAMED.put("white", 0xFFFFFFFF);
        NAMED.put("red", 0xFFFF0000);
        NAMED.put("green", 0xFF00FF00);
        NAMED.put("lime", 0xFF00FF00);
        NAMED.put("blue", 0xFF0000FF);
        NAMED.put("yellow", 0xFFFFFF00);
        NAMED.put("cyan", 0xFF00FFFF);
        NAMED.put("magenta", 0xFFFF00FF);
        NAMED.put("gray", 0xFF808080);
        NAMED.put("grey", 0xFF808080);
        NAMED.put("silver", 0xFFC0C0C0);
        NAMED.put("orange", 0xFFFFA500);
        NAMED.put("purple", 0xFF800080);
        NAMED.put("none", 0);
    }

    private DxfParser.Result r;

    public DxfParser.Result parse(InputStream in) throws Exception {
        r = new DxfParser.Result();
        XmlPullParser p = Xml.newPullParser();
        p.setInput(in, null);

        ArrayDeque<float[]> stack = new ArrayDeque<>();
        stack.push(new float[]{1, 0, 0, 1, 0, 0});
        int gDepth = 0;

        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = p.getName().toLowerCase();
                if (tag.equals("g")) {
                    float[] cur = stack.peek();
                    stack.push(mul(cur, parseTransform(p.getAttributeValue(null, "transform"))));
                    gDepth++;
                } else if (tag.equals("line") || tag.equals("rect") || tag.equals("circle")
                        || tag.equals("ellipse") || tag.equals("polyline") || tag.equals("polygon")
                        || tag.equals("path") || tag.equals("text")) {
                    emit(p, tag, stack.peek());
                }
            } else if (ev == XmlPullParser.END_TAG) {
                if (p.getName().equalsIgnoreCase("g") && gDepth > 0) {
                    gDepth--;
                    if (stack.size() > 1) stack.pop();
                }
            }
            ev = p.next();
        }
        return r;
    }

    // ---------- 样式 ----------

    private static Map<String, String> styleMap(String style) {
        Map<String, String> m = new HashMap<>();
        if (style != null) {
            for (String item : style.split(";")) {
                int i = item.indexOf(':');
                if (i > 0) m.put(item.substring(0, i).trim().toLowerCase(),
                        item.substring(i + 1).trim());
            }
        }
        return m;
    }

    private static int parseColor(String s) {
        if (s == null) return -1;
        s = s.trim().toLowerCase();
        Integer named = NAMED.get(s);
        if (named != null) return named;
        if (s.startsWith("#")) {
            try { return Color.parseColor(s); } catch (Exception ignored) { return -1; }
        }
        Matcher m = NUM.matcher(s);
        List<Float> v = new ArrayList<>();
        while (m.find() && v.size() < 3) v.add(Float.parseFloat(m.group()));
        if (v.size() == 3) {
            return 0xFF000000 | (clamp255(v.get(0)) << 16)
                    | (clamp255(v.get(1)) << 8) | clamp255(v.get(2));
        }
        return -1;
    }

    private static int clamp255(float x) {
        return Math.max(0, Math.min(255, Math.round(x)));
    }

    private static float parseLen(String s) {
        if (s == null) return 0f;
        Matcher m = NUM.matcher(s);
        return m.find() ? Float.parseFloat(m.group()) : 0f;
    }

    // ---------- 变换 ----------

    /** 仿射矩阵 {a,b,c,d,e,f}：x' = a*x + c*y + e, y' = b*x + d*y + f */
    private static float[] parseTransform(String t) {
        float[] m = {1, 0, 0, 1, 0, 0};
        if (t == null || t.isEmpty()) return m;
        Matcher mt = TRANSFORM.matcher(t);
        while (mt.find()) {
            String cmd = mt.group(1).toLowerCase();
            Matcher mn = NUM.matcher(mt.group(2));
            List<Float> v = new ArrayList<>();
            while (mn.find()) v.add(Float.parseFloat(mn.group()));
            float[] n = {1, 0, 0, 1, 0, 0};
            if (cmd.equals("translate") && v.size() >= 1) {
                n[4] = v.get(0);
                n[5] = v.size() >= 2 ? v.get(1) : 0;
            } else if (cmd.equals("scale") && v.size() >= 1) {
                n[0] = v.get(0);
                n[3] = v.size() >= 2 ? v.get(1) : v.get(0);
            } else if (cmd.equals("rotate") && v.size() >= 1) {
                double a = Math.toRadians(v.get(0));
                n[0] = (float) Math.cos(a); n[1] = (float) Math.sin(a);
                n[2] = (float) -Math.sin(a); n[3] = (float) Math.cos(a);
                if (v.size() >= 3) { // rotate(a, cx, cy)
                    float cx = v.get(1), cy = v.get(2);
                    float[] rot = n.clone();
                    float[] t1 = {1, 0, 0, 1, cx, cy};
                    float[] t2 = {1, 0, 0, 1, -cx, -cy};
                    n = mul(mul(t1, rot), t2);
                }
            } else if (cmd.equals("matrix") && v.size() >= 6) {
                for (int k = 0; k < 6; k++) n[k] = v.get(k);
            }
            m = mul(m, n);
        }
        return m;
    }

    /** 组合：结果作用于点 = m(n(p)) */
    private static float[] mul(float[] m, float[] n) {
        return new float[]{
                m[0] * n[0] + m[2] * n[1],
                m[1] * n[0] + m[3] * n[1],
                m[0] * n[2] + m[2] * n[3],
                m[1] * n[2] + m[3] * n[3],
                m[0] * n[4] + m[2] * n[5] + m[4],
                m[1] * n[4] + m[3] * n[5] + m[5]
        };
    }

    private static float[] xf(float[] m, double x, double y) {
        return new float[]{(float) (m[0] * x + m[2] * y + m[4]),
                (float) (m[1] * x + m[3] * y + m[5])};
    }

    // ---------- 图元生成 ----------

    private void emit(XmlPullParser p, String tag, float[] base) throws Exception {
        Map<String, String> style = styleMap(p.getAttributeValue(null, "style"));
        String stroke = firstNonNull(p.getAttributeValue(null, "stroke"), style.get("stroke"));
        String fill = firstNonNull(p.getAttributeValue(null, "fill"), style.get("fill"));
        String sw = firstNonNull(p.getAttributeValue(null, "stroke-width"), style.get("stroke-width"));
        int color = parseColor(stroke);
        if (color <= 0) color = parseColor(fill);
        if (color <= 0) color = 0xFFFFFFFF;
        float width = parseLen(sw);

        float[] m = mul(base, parseTransform(p.getAttributeValue(null, "transform")));

        if (tag.equals("line")) {
            float x1 = parseLen(p.getAttributeValue(null, "x1"));
            float y1 = parseLen(p.getAttributeValue(null, "y1"));
            float x2 = parseLen(p.getAttributeValue(null, "x2"));
            float y2 = parseLen(p.getAttributeValue(null, "y2"));
            List<float[]> pts = new ArrayList<>();
            pts.add(xf(m, x1, y1)); pts.add(xf(m, x2, y2));
            addPoly(pts, false, color, width);
        } else if (tag.equals("rect")) {
            float x = parseLen(p.getAttributeValue(null, "x"));
            float y = parseLen(p.getAttributeValue(null, "y"));
            float w = parseLen(p.getAttributeValue(null, "width"));
            float h = parseLen(p.getAttributeValue(null, "height"));
            if (w > 0 && h > 0) {
                List<float[]> pts = new ArrayList<>();
                pts.add(xf(m, x, y)); pts.add(xf(m, x + w, y));
                pts.add(xf(m, x + w, y + h)); pts.add(xf(m, x, y + h));
                addPoly(pts, true, color, width);
            }
        } else if (tag.equals("circle")) {
            float cx = parseLen(p.getAttributeValue(null, "cx"));
            float cy = parseLen(p.getAttributeValue(null, "cy"));
            float rad = parseLen(p.getAttributeValue(null, "r"));
            addEllipse(m, cx, cy, rad, rad, 0, 2 * Math.PI, color, width, false);
        } else if (tag.equals("ellipse")) {
            float cx = parseLen(p.getAttributeValue(null, "cx"));
            float cy = parseLen(p.getAttributeValue(null, "cy"));
            float rx = parseLen(p.getAttributeValue(null, "rx"));
            float ry = parseLen(p.getAttributeValue(null, "ry"));
            addEllipse(m, cx, cy, rx, ry, 0, 2 * Math.PI, color, width, false);
        } else if (tag.equals("polyline") || tag.equals("polygon")) {
            List<Float> v = nums(p.getAttributeValue(null, "points"));
            List<float[]> pts = new ArrayList<>();
            for (int i = 0; i + 1 < v.size(); i += 2) pts.add(xf(m, v.get(i), v.get(i + 1)));
            addPoly(pts, tag.equals("polygon"), color, width);
        } else if (tag.equals("path")) {
            parsePath(p.getAttributeValue(null, "d"), m, color, width);
        } else if (tag.equals("text")) {
            float x = parseLen(p.getAttributeValue(null, "x"));
            float y = parseLen(p.getAttributeValue(null, "y"));
            float fs = parseLen(firstNonNull(p.getAttributeValue(null, "font-size"), style.get("font-size")));
            if (fs <= 0) fs = 12;
            String content = p.nextText();
            if (content != null && !content.trim().isEmpty()) {
                float[] q = xf(m, x, y);
                DxfParser.Entity en = new DxfParser.Entity();
                en.type = "TEXT"; en.isText = true;
                en.color = color; en.strokeWidth = width;
                en.tx = q[0]; en.ty = -q[1];
                en.theight = fs;
                en.text = content.trim();
                addBounds(q[0], -q[1]);
                r.entities.add(en);
            }
        }
    }

    private void addEllipse(float[] m, double cx, double cy, double rx, double ry,
                            double a0, double a1, int color, float width, boolean closed) {
        int n = Math.max(24, (int) (Math.abs(a1 - a0) * 16));
        List<float[]> pts = new ArrayList<>();
        for (int k = 0; k <= n; k++) {
            double t = a0 + (a1 - a0) * k / n;
            pts.add(xf(m, cx + rx * Math.cos(t), cy + ry * Math.sin(t)));
        }
        addPoly(pts, closed, color, width);
    }

    // ---------- path (d) 解析：先分词再顺序执行 ----------

    private static List<Object> tokenizePath(String d) {
        List<Object> out = new ArrayList<>();
        Matcher m = NUM.matcher(d);
        int pos = 0;
        while (pos < d.length()) {
            char c = d.charAt(pos);
            if (Character.isLetter(c)) {
                out.add(c);
                pos++;
            } else if (c == ',' || Character.isWhitespace(c)) {
                pos++;
            } else {
                m.region(pos, d.length());
                if (m.lookingAt()) {
                    out.add(Double.parseDouble(m.group()));
                    pos = m.end();
                } else {
                    pos++; // 跳过未知字符
                }
            }
        }
        return out;
    }

    private void parsePath(String d, float[] m, int color, float width) {
        if (d == null || d.isEmpty()) return;
        List<Object> tk = tokenizePath(d);

        double cx = 0, cy = 0, sx = 0, sy = 0;
        double lastCx2 = 0, lastCy2 = 0, lastQx = 0, lastQy = 0;
        boolean hasLastC = false, hasLastQ = false;
        char cmd = 0;
        List<float[]> sub = new ArrayList<>();

        int i = 0;
        while (i < tk.size()) {
            Object t = tk.get(i);
            if (t instanceof Character) {
                cmd = (Character) t;
                i++;
                if (Character.toUpperCase(cmd) == 'Z') {
                    if (sub.size() > 1) addPoly(sub, true, color, width);
                    sub = new ArrayList<>();
                    cx = sx; cy = sy;
                    hasLastC = hasLastQ = false;
                    continue;
                }
                if (Character.toUpperCase(cmd) == 'M') {
                    if (sub.size() > 1) addPoly(sub, false, color, width);
                    sub = new ArrayList<>();
                }
                continue;
            }
            if (cmd == 0) { i++; continue; }

            char up = Character.toUpperCase(cmd);
            boolean rel = Character.isLowerCase(cmd);
            int ac = argCount(up);
            if (ac == 0 || i + ac > tk.size()) break;

            double[] a = new double[ac];
            for (int k = 0; k < ac; k++) a[k] = ((Number) tk.get(i + k)).doubleValue();
            i += ac;

            switch (up) {
                case 'M': {
                    cx = rel ? cx + a[0] : a[0];
                    cy = rel ? cy + a[1] : a[1];
                    sx = cx; sy = cy;
                    sub.add(xf(m, cx, cy));
                    // M 后的隐式参数组按 L 处理
                    cmd = rel ? 'l' : 'L';
                    break;
                }
                case 'L': {
                    cx = rel ? cx + a[0] : a[0];
                    cy = rel ? cy + a[1] : a[1];
                    sub.add(xf(m, cx, cy));
                    break;
                }
                case 'H': {
                    cx = rel ? cx + a[0] : a[0];
                    sub.add(xf(m, cx, cy));
                    break;
                }
                case 'V': {
                    cy = rel ? cy + a[0] : a[0];
                    sub.add(xf(m, cx, cy));
                    break;
                }
                case 'C': {
                    double x1 = rel ? cx + a[0] : a[0];
                    double y1 = rel ? cy + a[1] : a[1];
                    double x2 = rel ? cx + a[2] : a[2];
                    double y2 = rel ? cy + a[3] : a[3];
                    double x3 = rel ? cx + a[4] : a[4];
                    double y3 = rel ? cy + a[5] : a[5];
                    sampleCubic(sub, m, cx, cy, x1, y1, x2, y2, x3, y3);
                    lastCx2 = x2; lastCy2 = y2; hasLastC = true;
                    cx = x3; cy = y3;
                    break;
                }
                case 'S': {
                    double x2 = rel ? cx + a[0] : a[0];
                    double y2 = rel ? cy + a[1] : a[1];
                    double x3 = rel ? cx + a[2] : a[2];
                    double y3 = rel ? cy + a[3] : a[3];
                    double x1 = hasLastC ? 2 * cx - lastCx2 : cx;
                    double y1 = hasLastC ? 2 * cy - lastCy2 : cy;
                    sampleCubic(sub, m, cx, cy, x1, y1, x2, y2, x3, y3);
                    lastCx2 = x2; lastCy2 = y2; hasLastC = true;
                    cx = x3; cy = y3;
                    break;
                }
                case 'Q': {
                    double x1 = rel ? cx + a[0] : a[0];
                    double y1 = rel ? cy + a[1] : a[1];
                    double x3 = rel ? cx + a[2] : a[2];
                    double y3 = rel ? cy + a[3] : a[3];
                    sampleQuad(sub, m, cx, cy, x1, y1, x3, y3);
                    lastQx = x1; lastQy = y1; hasLastQ = true;
                    cx = x3; cy = y3;
                    break;
                }
                case 'T': {
                    double x3 = rel ? cx + a[0] : a[0];
                    double y3 = rel ? cy + a[1] : a[1];
                    double x1 = hasLastQ ? 2 * cx - lastQx : cx;
                    double y1 = hasLastQ ? 2 * cy - lastQy : cy;
                    sampleQuad(sub, m, cx, cy, x1, y1, x3, y3);
                    lastQx = x1; lastQy = y1; hasLastQ = true;
                    cx = x3; cy = y3;
                    break;
                }
                case 'A': {
                    double rx = a[0], ry = a[1], phi = a[2];
                    int large = (int) a[3];
                    int sweep = (int) a[4];
                    double x2 = rel ? cx + a[5] : a[5];
                    double y2 = rel ? cy + a[6] : a[6];
                    sampleArc(sub, m, cx, cy, rx, ry, phi, large == 1, sweep == 1, x2, y2);
                    cx = x2; cy = y2;
                    break;
                }
            }
        }
        if (sub.size() > 1) addPoly(sub, false, color, width);
    }

    private static int argCount(char up) {
        switch (up) {
            case 'H': case 'V': return 1;
            case 'M': case 'L': case 'T': return 2;
            case 'S': case 'Q': return 4;
            case 'C': return 6;
            case 'A': return 7;
            default: return 0;
        }
    }

    private static void sampleCubic(List<float[]> sub, float[] m,
                                    double x0, double y0, double x1, double y1,
                                    double x2, double y2, double x3, double y3) {
        int n = 24;
        for (int k = 1; k <= n; k++) {
            double t = (double) k / n, u = 1 - t;
            double x = u * u * u * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3;
            double y = u * u * u * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3;
            sub.add(xf(m, x, y));
        }
    }

    private static void sampleQuad(List<float[]> sub, float[] m,
                                   double x0, double y0, double x1, double y1,
                                   double x2, double y2) {
        int n = 16;
        for (int k = 1; k <= n; k++) {
            double t = (double) k / n, u = 1 - t;
            double x = u * u * x0 + 2 * u * t * x1 + t * t * x2;
            double y = u * u * y0 + 2 * u * t * y1 + t * t * y2;
            sub.add(xf(m, x, y));
        }
    }

    /** SVG 椭圆弧端点参数化 -> 圆心参数化并采样（W3C 规范 F.6.5）。 */
    private static void sampleArc(List<float[]> sub, float[] m,
                                  double x1, double y1, double rx, double ry, double phiDeg,
                                  boolean largeArc, boolean sweep, double x2, double y2) {
        if (rx <= 0 || ry <= 0) { sub.add(xf(m, x2, y2)); return; }
        rx = Math.abs(rx); ry = Math.abs(ry);
        double phi = Math.toRadians(phiDeg);
        double cosP = Math.cos(phi), sinP = Math.sin(phi);
        double dx2 = (x1 - x2) / 2, dy2 = (y1 - y2) / 2;
        double X1 = cosP * dx2 + sinP * dy2;
        double Y1 = -sinP * dx2 + cosP * dy2;
        double lam = X1 * X1 / (rx * rx) + Y1 * Y1 / (ry * ry);
        if (lam > 1) {
            double s = Math.sqrt(lam);
            rx *= s; ry *= s;
        }
        double denom = rx * rx * Y1 * Y1 + ry * ry * X1 * X1;
        double co = Math.sqrt(Math.max(0, (rx * rx * ry * ry - denom) / denom));
        if (largeArc == sweep) co = -co;
        double Cxp = co * rx * Y1 / ry;
        double Cyp = -co * ry * X1 / rx;
        double Cx = cosP * Cxp - sinP * Cyp + (x1 + x2) / 2;
        double Cy = sinP * Cxp + cosP * Cyp + (y1 + y2) / 2;

        double th1 = angle(1, 0, (X1 - Cxp) / rx, (Y1 - Cyp) / ry);
        double dth = angle((X1 - Cxp) / rx, (Y1 - Cyp) / ry,
                (-X1 - Cxp) / rx, (-Y1 - Cyp) / ry);
        if (!sweep && dth > 0) dth -= 2 * Math.PI;
        if (sweep && dth < 0) dth += 2 * Math.PI;

        int n = Math.max(8, (int) (Math.abs(dth) / (Math.PI / 16)));
        for (int k = 1; k <= n; k++) {
            double t = th1 + dth * k / n;
            double x = Cx + cosP * rx * Math.cos(t) - sinP * ry * Math.sin(t);
            double y = Cy + sinP * rx * Math.cos(t) + cosP * ry * Math.sin(t);
            sub.add(xf(m, x, y));
        }
    }

    private static double angle(double ux, double uy, double vx, double vy) {
        double dot = ux * vx + uy * vy;
        double len = Math.sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy));
        double a = Math.acos(Math.max(-1, Math.min(1, dot / Math.max(len, 1e-12))));
        return (ux * vy - uy * vx) < 0 ? -a : a;
    }

    // ---------- 输出 ----------

    private void addPoly(List<float[]> pts, boolean closed, int color, float width) {
        if (pts.size() < 2) return;
        DxfParser.Entity en = new DxfParser.Entity();
        en.type = "SVG";
        en.color = color; en.strokeWidth = width; en.closed = closed;
        en.pts = new float[pts.size() * 2];
        int i = 0;
        for (float[] q : pts) {
            en.pts[i++] = q[0];
            en.pts[i++] = -q[1]; // SVG y 向下 -> 存为数学坐标（视图再翻转一次）
        }
        for (int k = 0; k < en.pts.length; k += 2) addBounds(en.pts[k], en.pts[k + 1]);
        r.entities.add(en);
    }

    private void addBounds(float x, float y) {
        if (!r.hasGeom) {
            r.minX = r.maxX = x; r.minY = r.maxY = y; r.hasGeom = true;
            return;
        }
        if (x < r.minX) r.minX = x;
        if (x > r.maxX) r.maxX = x;
        if (y < r.minY) r.minY = y;
        if (y > r.maxY) r.maxY = y;
    }

    private static List<Float> nums(String s) {
        List<Float> out = new ArrayList<>();
        if (s != null) {
            Matcher m = NUM.matcher(s);
            while (m.find()) out.add(Float.parseFloat(m.group()));
        }
        return out;
    }

    private static String firstNonNull(String a, String b) {
        return a != null ? a : b;
    }
}
