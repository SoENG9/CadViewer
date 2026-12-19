package com.workbuddy.cadviewer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.List;

/** HPGL (PLT) 绘图机格式解析器：支持 PU/PD/PA/PR/CI/AA/SP/IN 等指令。 */
public class HpglParser {

    private static final int[] PEN_COLORS = {
            0xFFFFFFFF, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF,
            0xFFFFFF00, 0xFF00FFFF, 0xFFFF00FF, 0xFF808080
    };

    private float px, py;
    private boolean penDown;
    private int penColor = PEN_COLORS[0];
    private DxfParser.Result r;

    public DxfParser.Result parse(InputStream in) throws IOException {
        r = new DxfParser.Result();
        px = py = 0;
        penDown = false;
        penColor = PEN_COLORS[0];

        BufferedReader br = new BufferedReader(
                new InputStreamReader(in, Charset.forName("ISO-8859-1")));
        String content = readAll(br);

        // HPGL 指令以两字母助记符 + 参数构成，分号可省略；按助记符切分
        int i = 0, len = content.length();
        while (i < len) {
            // 跳过非字母
            while (i < len && !isLetter(content.charAt(i))) i++;
            if (i + 2 > len) break;
            String mnemonic = content.substring(i, i + 2).toUpperCase();
            i += 2;
            // 收集参数直到下一个字母（助记符）或分号
            StringBuilder argBuf = new StringBuilder();
            while (i < len) {
                char c = content.charAt(i);
                if (c == ';') { i++; break; }
                if (isLetter(c)) break; // 下一条指令开始
                argBuf.append(c);
                i++;
            }
            exec(mnemonic, argBuf.toString());
        }
        return r;
    }

    private static boolean isLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static String readAll(BufferedReader br) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[4096];
        int n;
        while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
        return sb.toString();
    }

    private void exec(String mnemonic, String argStr) {
        float[] args = nums(argStr);
        switch (mnemonic) {
            case "IN": case "IM": case "DF": case "VS": case "FS": case "LT":
            case "OA": case "OC": case "OS": case "OE": case "PG": case "BP": case "PS":
                return;
            case "SP":
                int pen = args.length > 0 ? (int) args[0] : 0;
                penColor = (pen >= 1 && pen <= PEN_COLORS.length)
                        ? PEN_COLORS[pen - 1] : 0xFFFFFFFF;
                return;
            case "PU":
                penDown = false;
                plotPoints(args, false);
                return;
            case "PD":
                penDown = true;
                plotPoints(args, true);
                return;
            case "PA":
                plotPoints(args, penDown);
                return;
            case "PR":
                plotRelative(args, penDown);
                return;
            case "CI": {
                if (args.length >= 1) {
                    float rad = args[0];
                    List<float[]> pts = new ArrayList<>();
                    for (int k = 0; k <= 48; k++) {
                        double a = 2 * Math.PI * k / 48;
                        pts.add(new float[]{px + rad * (float) Math.cos(a),
                                py + rad * (float) Math.sin(a)});
                    }
                    addPoly(pts, false);
                }
                return;
            }
            case "AA": {
                if (args.length >= 3) {
                    double cx = args[0], cy = args[1];
                    double sweep = Math.toRadians(args[2]);
                    double rad = Math.hypot(px - cx, py - cy);
                    double a0 = Math.atan2(py - cy, px - cx);
                    List<float[]> pts = new ArrayList<>();
                    int n = Math.max(8, (int) (Math.abs(sweep) * 16));
                    for (int k = 1; k <= n; k++) {
                        double a = a0 + (sweep >= 0 ? sweep * k / n : -Math.abs(sweep) * k / n);
                        pts.add(new float[]{(float) (cx + rad * Math.cos(a)),
                                (float) (cy + rad * Math.sin(a))});
                    }
                    if (penDown) addPoly(pts, false);
                    if (!pts.isEmpty()) {
                        float[] last = pts.get(pts.size() - 1);
                        px = last[0]; py = last[1];
                    }
                }
                return;
            }
            default:
                return;
        }
    }

    private void plotPoints(float[] args, boolean draw) {
        for (int i = 0; i + 1 < args.length; i += 2) {
            float x = args[i], y = args[i + 1];
            if (draw) {
                List<float[]> seg = new ArrayList<>();
                seg.add(new float[]{px, py});
                seg.add(new float[]{x, y});
                addPoly(seg, false);
            }
            px = x; py = y;
        }
    }

    private void plotRelative(float[] args, boolean draw) {
        for (int i = 0; i + 1 < args.length; i += 2) {
            float x = px + args[i], y = py + args[i + 1];
            if (draw) {
                List<float[]> seg = new ArrayList<>();
                seg.add(new float[]{px, py});
                seg.add(new float[]{x, y});
                addPoly(seg, false);
            }
            px = x; py = y;
        }
    }

    private void addPoly(List<float[]> pts, boolean closed) {
        if (pts.size() < 2) return;
        DxfParser.Entity en = new DxfParser.Entity();
        en.type = "HPGL";
        en.color = penColor;
        en.closed = closed;
        en.pts = new float[pts.size() * 2];
        int i = 0;
        for (float[] q : pts) {
            en.pts[i++] = q[0];
            en.pts[i++] = q[1]; // HPGL y 向上，与 DXF 一致
        }
        for (int k = 0; k < en.pts.length; k += 2) expand(en.pts[k], en.pts[k + 1]);
        r.entities.add(en);
    }

    private void expand(float x, float y) {
        if (!r.hasGeom) {
            r.minX = r.maxX = x; r.minY = r.maxY = y; r.hasGeom = true;
            return;
        }
        if (x < r.minX) r.minX = x;
        if (x > r.maxX) r.maxX = x;
        if (y < r.minY) r.minY = y;
        if (y > r.maxY) r.maxY = y;
    }

    private static float[] nums(String s) {
        List<Float> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[+-]?[0-9]*\\.?[0-9]+(?:[eE][+-]?[0-9]+)?").matcher(s);
        while (m.find()) out.add(Float.parseFloat(m.group()));
        float[] a = new float[out.size()];
        for (int i = 0; i < a.length; i++) a[i] = out.get(i);
        return a;
    }
}
