package com.workbuddy.cadviewer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * CNC G-code 解析器：将 XY 平面刀具路径转为 2D 图元。
 * 支持 G0/G1/G2/G3（I/J 圆心与 R 半径两种圆弧格式）、G90/G91、注释。
 */
public class GcodeParser {

    private static final int CUT_COLOR = 0xFF00E5FF;   // 切削路径（青色）
    private static final int RAPID_COLOR = 0xFF616161; // 快速定位（灰色）

    private float x, y;   // 当前 XY
    private boolean absolute = true;
    private char motionMode = '0';
    private DxfParser.Result r;

    public DxfParser.Result parse(InputStream in) throws IOException {
        r = new DxfParser.Result();
        x = y = 0;
        absolute = true;
        motionMode = '0';

        BufferedReader br = new BufferedReader(
                new InputStreamReader(in, Charset.forName("UTF-8")));
        String line;
        while ((line = br.readLine()) != null) {
            line = stripComment(line);
            processLine(line);
        }
        return r;
    }

    private static String stripComment(String line) {
        // 去掉括号注释 (...) 与分号注释 (;...)
        int p = line.indexOf('(');
        if (p >= 0) {
            int q = line.indexOf(')', p);
            line = (q >= 0 ? line.substring(0, p) + line.substring(q + 1) : line.substring(0, p));
        }
        int s = line.indexOf(';');
        if (s >= 0) line = line.substring(0, s);
        return line.trim();
    }

    private void processLine(String line) {
        if (line.isEmpty()) return;
        // 解析行内所有字（word = 字母 + 数字）
        Float xw = null, yw = null, zw = null, iw = null, jw = null, rw = null;
        Integer gWord = null;
        boolean hasMotion = false;

        int i = 0, len = line.length();
        while (i < len) {
            char c = Character.toUpperCase(line.charAt(i));
            if (!Character.isLetter(c)) { i++; continue; }
            int start = ++i;
            while (i < len && (Character.isDigit(line.charAt(i)) || line.charAt(i) == '.'
                    || line.charAt(i) == '-' || line.charAt(i) == '+')) i++;
            String numStr = line.substring(start, i);
            double v;
            try { v = Double.parseDouble(numStr); } catch (Exception e) { continue; }

            switch (c) {
                case 'G':
                    int g = (int) v;
                    if (g == 90) absolute = true;
                    else if (g == 91) absolute = false;
                    else if (g == 0 || g == 1 || g == 2 || g == 3) { gWord = g; hasMotion = true; }
                    break;
                case 'X': xw = (float) v; break;
                case 'Y': yw = (float) v; break;
                case 'Z': zw = (float) v; break;
                case 'I': iw = (float) v; break;
                case 'J': jw = (float) v; break;
                case 'R': rw = (float) v; break;
                default: break;
            }
        }

        if (gWord != null) motionMode = (char) ('0' + gWord);
        if (!hasMotion && xw == null && yw == null && iw == null && jw == null && rw == null) return;
        // 无运动字但模态是 0/1/2/3 且有坐标字 → 执行模态运动
        if (!hasMotion && !(xw != null || yw != null)) return;
        if (motionMode != '0' && motionMode != '1' && motionMode != '2' && motionMode != '3') return;

        float nx = xw != null ? (absolute ? xw : x + xw) : x;
        float ny = yw != null ? (absolute ? yw : y + yw) : y;

        if (motionMode == '0' || motionMode == '1') {
            if (nx != x || ny != y) {
                addSeg(x, y, nx, ny, motionMode == '0' ? RAPID_COLOR : CUT_COLOR);
            }
            x = nx; y = ny;
        } else if (motionMode == '2' || motionMode == '3') {
            // G2 顺时针 / G3 逆时针
            boolean ccw = motionMode == '3';
            float cx, cy;
            if (iw != null || jw != null) {
                cx = x + (iw != null ? iw : 0);
                cy = y + (jw != null ? jw : 0);
            } else if (rw != null) {
                double[] c = centerFromR(x, y, nx, ny, rw, ccw);
                if (c == null) { x = nx; y = ny; return; }
                cx = (float) c[0]; cy = (float) c[1];
            } else {
                x = nx; y = ny;
                return;
            }
            double rad = Math.hypot(x - cx, y - cy);
            if (rad > 1e-9) {
                double a0 = Math.atan2(y - cy, x - cx);
                double a1 = Math.atan2(ny - cy, nx - cx);
                double sweep;
                if (x == nx && y == ny) {
                    sweep = ccw ? 2 * Math.PI : -2 * Math.PI; // 整圆
                } else {
                    sweep = a1 - a0;
                    if (ccw && sweep <= 0) sweep += 2 * Math.PI;
                    if (!ccw && sweep >= 0) sweep -= 2 * Math.PI;
                }
                int n = Math.max(8, (int) (Math.abs(sweep) * 16));
                float px = x, py = y;
                for (int k = 1; k <= n; k++) {
                    double a = a0 + sweep * k / n;
                    float ax = (float) (cx + rad * Math.cos(a));
                    float ay = (float) (cy + rad * Math.sin(a));
                    addSeg(px, py, ax, ay, CUT_COLOR);
                    px = ax; py = ay;
                }
            }
            x = nx; y = ny;
        }
    }

    /** R 格式圆弧圆心：优先取满足方向要求的解（劣弧）。 */
    private static double[] centerFromR(double x0, double y0, double x1, double y1,
                                        double r, boolean ccw) {
        double mx = (x0 + x1) / 2, my = (y0 + y1) / 2;
        double dx = x1 - x0, dy = y1 - y0;
        double d = Math.hypot(dx, dy);
        if (d < 1e-9 || Math.abs(r) < d / 2) return null;
        double h = Math.sqrt(Math.max(0, r * r - d * d / 4));
        double ux = -dy / d, uy = dx / d; // 弦方向的垂直
        double c1x = mx + ux * h, c1y = my + uy * h;
        double c2x = mx - ux * h, c2y = my - uy * h;
        double rr = Math.abs(r);

        double[][] cand = {{c1x, c1y}, {c2x, c2y}};
        for (double[] c : cand) {
            double a0 = Math.atan2(y0 - c[1], x0 - c[0]);
            double a1 = Math.atan2(y1 - c[1], x1 - c[0]);
            double sweep = a1 - a0;
            if (ccw && sweep < 0) sweep += 2 * Math.PI;
            if (!ccw && sweep > 0) sweep -= 2 * Math.PI;
            boolean minor = Math.abs(sweep) <= Math.PI + 1e-9;
            if (r > 0 && minor) return c;
            if (r < 0 && !minor) return c;
        }
        return cand[0]; // 半圆时任意解
    }

    private void addSeg(float x0, float y0, float x1, float y1, int color) {
        DxfParser.Entity en = new DxfParser.Entity();
        en.type = "GCODE";
        en.color = color;
        en.pts = new float[]{x0, y0, x1, y1};
        expand(x0, y0); expand(x1, y1);
        r.entities.add(en);
    }

    private void expand(float px, float py) {
        if (!r.hasGeom) {
            r.minX = r.maxX = px; r.minY = r.maxY = py; r.hasGeom = true;
            return;
        }
        if (px < r.minX) r.minX = px;
        if (px > r.maxX) r.maxX = px;
        if (py < r.minY) r.minY = py;
        if (py > r.maxY) r.maxY = py;
    }
}
