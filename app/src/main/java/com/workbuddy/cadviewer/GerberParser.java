package com.workbuddy.cadviewer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * PCB 光绘与钻孔文件解析器：Gerber RS-274X 与 Excellon（两者自动识别），输出
 * 与 DXF 相同的 DxfParser.Result，可直接复用 2D 视图、测量与拾取。
 *
 * 支持：FS 坐标格式 / MO 单位 / AD 光圈（C 圆、R 矩形、O 椭圆、P 多边形）/
 * D01 走线、D02 抬笔、D03 曝光、G36-G37 填充区域、LP 极性；
 * Excellon 的 M48 头、工具直径、钻孔坐标。
 * 圆弧插补（G02/G03）按弦近似；光圈宏 AM 与步进重复 SR 暂不展开。
 * 纯 Java，不依赖 Android API，可在桌面 JVM 上回归。
 */
public class GerberParser {

    private static final int COPPER = 0xFF64D8FF;
    private static final int FILL = 0xFF3FA9D8;
    private static final int DRILL = 0xFFFFB74D;

    private static final class Aperture {
        char shape;
        double a, b;
        Aperture(char s, double a, double b) { shape = s; this.a = a; this.b = b; }
    }

    private final Map<Integer, Aperture> apertures = new HashMap<>();
    private final DxfParser.Result r = new DxfParser.Result();
    private int intDigits = 2, decDigits = 4;
    private double unitMM = 1.0;
    private Aperture current;
    private double curX = 0, curY = 0;
    private int lastD = 2;
    private boolean inRegion = false, clearPolarity = false;
    private final ArrayList<Double> regionPts = new ArrayList<>();
    private double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
    private double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;

    public DxfParser.Result parse(InputStream in) throws IOException {
        String text = new String(readAll(in), Charset.forName("UTF-8"));
        if (looksExcellon(text)) parseExcellon(text);
        else parseGerber(text);
        r.hasGeom = !r.entities.isEmpty();
        r.units = "mm";
        if (r.hasGeom) {
            r.minX = (float) minX; r.minY = (float) minY;
            r.maxX = (float) maxX; r.maxY = (float) maxY;
        }
        return r;
    }

    // ================================================================
    // Gerber RS-274X
    // ================================================================

    private void parseGerber(String text) {
        for (String cmd : tokenize(text)) {
            if (cmd.startsWith("%")) {
                extended(cmd.substring(1, cmd.length() - 1));
                continue;
            }
            if (cmd.startsWith("G04")) continue;              // 注释
            String upper = cmd.toUpperCase();
            if (upper.equals("G36")) {                        // 区域填充开始
                inRegion = true; regionPts.clear();
                continue;
            }
            if (upper.equals("G37")) {                        // 区域填充结束
                flushRegion(); inRegion = false;
                continue;
            }
            if (upper.startsWith("G")) continue;              // G01/G02/G03/G70/G71/G75/G90/G91 等模态
            if (upper.equals("M02") || upper.equals("M00") || upper.equals("M01")) break;
            if (upper.startsWith("D") && upper.length() <= 4 && !hasCoord(upper)) {
                int code = parseInt(upper.substring(1), -1);
                if (code >= 10) current = apertures.get(code);
                else if (code >= 1 && code <= 3) lastD = code;
                continue;
            }
            handleGerberCommand(upper);
        }
    }

    private void handleGerberCommand(String cmd) {
        double nx = curX, ny = curY;
        boolean hasX = false, hasY = false;
        int i = 0;
        while (i < cmd.length()) {
            char c = cmd.charAt(i);
            if (c == 'X' || c == 'Y' || c == 'I' || c == 'J' || c == 'D') {
                int j = i + 1;
                while (j < cmd.length() && isNumChar(cmd.charAt(j))) j++;
                String num = cmd.substring(i + 1, j);
                if (num.isEmpty()) { i++; continue; }
                if (c == 'X') { nx = coord(num) * unitMM; hasX = true; }
                else if (c == 'Y') { ny = coord(num) * unitMM; hasY = true; }
                else if (c == 'D') {
                    int code = parseInt(num, -1);
                    if (code >= 10) current = apertures.get(code);
                    else if (code >= 1 && code <= 3) lastD = code;
                }
                i = j;
            } else i++;
        }
        if (!hasX && !hasY) return;
        if (inRegion) {
            regionPts.add(nx); regionPts.add(ny);
            curX = nx; curY = ny;
            return;
        }
        if (clearPolarity) { curX = nx; curY = ny; return; }   // LPC 清除极性：跳过
        double w = current == null ? 0.1 : apertureWidth(current);
        if (lastD == 1) addLine(curX, curY, nx, ny, w, COPPER);
        else if (lastD == 3) flash(nx, ny, current, FILL);
        curX = nx; curY = ny;
    }

    private void flushRegion() {
        int n = regionPts.size() / 2;
        if (n < 3) { regionPts.clear(); return; }
        float[] pts = new float[n * 2];
        for (int i = 0; i < n; i++) {
            pts[2 * i] = regionPts.get(2 * i).floatValue();
            pts[2 * i + 1] = regionPts.get(2 * i + 1).floatValue();
            track(pts[2 * i], pts[2 * i + 1]);
        }
        DxfParser.Entity e = new DxfParser.Entity();
        e.type = "REGION"; e.pts = pts; e.closed = true; e.isFilled = true;
        e.color = FILL;
        r.entities.add(e);
        regionPts.clear();
    }

    private void extended(String body) {
        String s = body.toUpperCase();
        if (s.startsWith("FS")) {
            // FSLAX24Y24：X 后两位分别代表整数位、小数位
            int xi = s.indexOf('X'), yi = s.indexOf('Y');
            if (xi >= 0 && xi + 2 < s.length()) {
                intDigits = digit(s.charAt(xi + 1), 2);
                decDigits = digit(s.charAt(xi + 2), 4);
            }
            if (yi >= 0 && yi + 2 < s.length()) {
                // Y 与 X 格式通常一致；不同时以 X 为准
                int id = digit(s.charAt(yi + 1), intDigits);
                int dd = digit(s.charAt(yi + 2), decDigits);
                if (id != intDigits || dd != decDigits) { /* 简化：统一按 X */ }
            }
        } else if (s.startsWith("MOMM")) unitMM = 1.0;
        else if (s.startsWith("MOIN")) unitMM = 25.4;
        else if (s.startsWith("LPD")) clearPolarity = false;
        else if (s.startsWith("LPC")) clearPolarity = true;
        else if (s.startsWith("ADD")) parseAperture(s);
    }

    /** %ADD10C,0.5*% / %ADD11R,1.0X0.5*% / %ADD12O,1.0X0.6*% / %ADD13P,1.0X6*% */
    private void parseAperture(String s) {
        int i = 3;
        while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
        if (i == 3) return;
        int code = parseInt(s.substring(3, i), -1);
        if (code < 10 || i >= s.length()) return;
        char shape = s.charAt(i);
        String args = (i + 1 < s.length() && s.charAt(i + 1) == ',')
                ? s.substring(i + 2) : "";
        String[] parts = args.split("X");
        double a = parseDouble(parts.length > 0 ? parts[0] : "0.1", 0.1) * unitMM;
        double b = parseDouble(parts.length > 1 ? parts[1] : parts[0], 0.1) * unitMM;
        apertures.put(code, new Aperture(shape, a, b));
    }

    private double apertureWidth(Aperture a) {
        if (a == null) return 0.1;
        switch (a.shape) {
            case 'R': case 'O': return Math.max(a.a, a.b);
            default: return a.a;
        }
    }

    private void flash(double x, double y, Aperture a, int color) {
        if (a == null) { addCircle(x, y, 0.2, true, color); return; }
        if (a.shape == 'R') {
            double hw = a.a / 2, hh = a.b / 2;
            addPoly(new double[]{x-hw,y-hh, x+hw,y-hh, x+hw,y+hh, x-hw,y+hh}, true, color);
        } else if (a.shape == 'O') {
            addEllipse(x, y, a.a / 2, a.b / 2, true, color);
        } else if (a.shape == 'P') {
            int sides = Math.max(3, Math.min(16, (int) a.b));
            double[] p = new double[sides * 2];
            for (int i = 0; i < sides; i++) {
                double ang = 2 * Math.PI * i / sides;
                p[2*i] = x + a.a/2 * Math.cos(ang);
                p[2*i+1] = y + a.a/2 * Math.sin(ang);
            }
            addPoly(p, true, color);
        } else {
            addCircle(x, y, a.a, true, color);
        }
    }

    // ================================================================
    // Excellon 钻孔
    // ================================================================

    private void parseExcellon(String text) {
        Map<Integer, Double> tools = new HashMap<>();
        double toolDia = 0.8;
        int eInt = 2, eDec = 4;
        boolean metric = true;
        for (String raw : text.split("[\\r\\n]+")) {
            String s = raw.trim().toUpperCase();
            if (s.isEmpty() || s.startsWith(";")) {
                if (s.startsWith(";FILE_FORMAT=")) {
                    String[] f = s.substring(13).trim().split(":");
                    if (f.length == 2) { eInt = digit(f[0].trim().charAt(0), 2); eDec = parseInt(f[1].trim(), 4); }
                }
                continue;
            }
            if (s.equals("M48") || s.equals("M30") || s.equals("M00")) continue;
            if (s.equals("METRIC")) { metric = true; continue; }
            if (s.equals("INCH")) { metric = false; continue; }
            if (s.equals("ICI") || s.startsWith("FMAT") || s.startsWith("VER") || s.startsWith("DET")) continue;
            if (s.startsWith("T")) {
                String rest = s.substring(1);
                int ci = rest.indexOf('C');
                if (ci > 0) {
                    int code = parseInt(rest.substring(0, ci), -1);
                    double d = parseDouble(rest.substring(ci + 1).trim(), 0.8);
                    if (code >= 0) {
                        if (!metric) d *= 25.4;
                        tools.put(code, d);
                    }
                } else {
                    int code = parseInt(rest.replaceAll("[^0-9]", ""), -1);
                    if (code >= 0 && tools.containsKey(code)) toolDia = tools.get(code);
                }
                continue;
            }
            // 钻孔坐标：X..Y.. （可带小数或按 FILE_FORMAT 定点）
            int xi = s.indexOf('X'), yi = s.indexOf('Y');
            if (xi < 0 && yi < 0) continue;
            double x = curX, y = curY;
            if (xi >= 0) {
                int j = xi + 1; while (j < s.length() && isNumChar(s.charAt(j))) j++;
                x = coord(s.substring(xi + 1, j), eInt, eDec) * (metric ? 1.0 : 25.4);
            }
            if (yi >= 0) {
                int j = yi + 1; while (j < s.length() && isNumChar(s.charAt(j))) j++;
                y = coord(s.substring(yi + 1, j), eInt, eDec) * (metric ? 1.0 : 25.4);
            }
            addCircle(x, y, toolDia, true, DRILL);
            double tick = Math.max(toolDia * 0.8, 0.3);
            addLine(x - tick, y, x + tick, y, 0.04, DRILL);
            addLine(x, y - tick, x, y + tick, 0.04, DRILL);
            curX = x; curY = y;
        }
    }

    private static boolean looksExcellon(String text) {
        String head = text.length() > 800 ? text.substring(0, 800) : text;
        return head.toUpperCase().contains("M48") && head.toUpperCase().contains("T");
    }

    // ================================================================
    // 图元构造与工具
    // ================================================================

    private void addLine(double x1, double y1, double x2, double y2, double w, int color) {
        DxfParser.Entity e = new DxfParser.Entity();
        e.type = "LINE";
        e.pts = new float[]{(float)x1,(float)y1,(float)x2,(float)y2};
        e.strokeWidth = (float) Math.max(w, 0.002);
        e.color = color;
        r.entities.add(e);
        track(x1,y1); track(x2,y2);
    }

    private void addPoly(double[] p, boolean filled, int color) {
        DxfParser.Entity e = new DxfParser.Entity();
        e.type = "POLY";
        e.pts = new float[p.length];
        for (int i = 0; i < p.length; i++) e.pts[i] = (float) p[i];
        e.closed = true; e.isFilled = filled; e.color = color;
        r.entities.add(e);
        for (int i = 0; i + 1 < p.length; i += 2) track(p[i], p[i+1]);
    }

    private void addCircle(double cx, double cy, double dia, boolean filled, int color) {
        int n = 32;
        double[] p = new double[n * 2];
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n;
            p[2*i] = cx + dia/2 * Math.cos(a);
            p[2*i+1] = cy + dia/2 * Math.sin(a);
        }
        addPoly(p, filled, color);
    }

    private void addEllipse(double cx, double cy, double rx, double ry, boolean filled, int color) {
        int n = 40;
        double[] p = new double[n * 2];
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n;
            p[2*i] = cx + rx * Math.cos(a);
            p[2*i+1] = cy + ry * Math.sin(a);
        }
        addPoly(p, filled, color);
    }

    private void track(double x, double y) {
        if (x < minX) minX = x; if (x > maxX) maxX = x;
        if (y < minY) minY = y; if (y > maxY) maxY = y;
    }

    /** 按 X 位数把命令拆成 [%扩展% | 普通命令] 列表。 */
    private static List<String> tokenize(String text) {
        ArrayList<String> out = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (c == '%') {
                int j = text.indexOf('%', i + 1);
                if (j < 0) break;
                String block = text.substring(i + 1, j);
                for (String part : block.split("\\*")) {
                    String p = part.replaceAll("\\s+", "").toUpperCase();
                    if (!p.isEmpty()) out.add("%" + p + "%");
                }
                i = j + 1;
            } else {
                int j = i;
                while (j < text.length() && text.charAt(j) != '*' && text.charAt(j) != '%') j++;
                String cmd = text.substring(i, j).replaceAll("\\s+", "");
                if (!cmd.isEmpty()) out.add(cmd);
                i = (j < text.length() && text.charAt(j) == '*') ? j + 1 : j;
            }
        }
        return out;
    }

    private double coord(String s) { return coord(s, intDigits, decDigits); }

    private static double coord(String s, int ip, int dp) {
        if (s.indexOf('.') >= 0) return parseDouble(s, 0);
        boolean neg = s.startsWith("-");
        String d = neg ? s.substring(1) : s;
        if (d.isEmpty()) return 0;
        double v = parseDouble(d, 0) / Math.pow(10, dp);
        return neg ? -v : v;
    }

    private static boolean hasCoord(String s) {
        return s.indexOf('X') >= 0 || s.indexOf('Y') >= 0;
    }

    private static boolean isNumChar(char c) {
        return (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+';
    }

    private static int digit(char c, int def) {
        return c >= '0' && c <= '9' ? c - '0' : def;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static double parseDouble(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
