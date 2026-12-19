package com.workbuddy.cadviewer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * VRML 2.0 / X3D 经典编码解析器：提取 IndexedFaceSet 的 Coordinate.point 与 coordIndex，
 * 对多边形做扇形三角化。多个 Shape 按 point / coordIndex 在文件中的出现顺序配对。
 *
 * <p>v1.7.0：读取 {@code Material { diffuseColor r g b }} 与 {@code Color { color [...] }}，
 * 按 Shape / 顶点给面上色。纯 Java，不依赖 Android API。</p>
 */
public class VrmlParser {

    private static final Pattern P_POINT = Pattern.compile(
            "\\bpoint\\s*\\[([^\\]]*)\\]", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern P_INDEX = Pattern.compile(
            "\\bcoordIndex\\s*\\[([^\\]]*)\\]", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern P_CINDEX = Pattern.compile(
            "\\bcolorIndex\\s*\\[([^\\]]*)\\]", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern P_COLOR = Pattern.compile(
            "\\bcolor\\s*\\[([^\\]]*)\\]", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern P_DIFFUSE = Pattern.compile(
            "\\bdiffuseColor\\s+([^\\}\\r\\n]*)", Pattern.CASE_INSENSITIVE);

    private static final int K_POINT = 0, K_INDEX = 1, K_DIFFUSE = 2, K_COLOR = 3, K_CINDEX = 4;

    private static final class Block {
        int start;
        int kind;
        String body;
    }

    public MeshParser.Mesh parse(InputStream in) throws IOException {
        String text = stripComments(new String(readAll(in), Charset.forName("UTF-8")));
        List<Block> blocks = new ArrayList<>();
        collect(blocks, P_POINT, K_POINT, text);
        collect(blocks, P_INDEX, K_INDEX, text);
        collect(blocks, P_CINDEX, K_CINDEX, text);
        collect(blocks, P_COLOR, K_COLOR, text);
        collect(blocks, P_DIFFUSE, K_DIFFUSE, text);
        Collections.sort(blocks, new Comparator<Block>() {
            @Override public int compare(Block a, Block b) { return a.start - b.start; }
        });

        float[] verts = new float[0];
        ArrayList<Float> out = new ArrayList<>();
        ArrayList<Float> outCol = new ArrayList<>();
        boolean any = false;
        float[] curDiffuse = null;
        List<float[]> colorList = null;
        int[] colorIndex = null;

        for (Block b : blocks) {
            switch (b.kind) {
                case K_POINT:
                    verts = parseDoubles(b.body);
                    break;
                case K_COLOR: {
                    float[] c = parseDoubles(b.body);
                    colorList = new ArrayList<>();
                    for (int i = 0; i + 2 < c.length; i += 3)
                        colorList.add(new float[]{c[i], c[i + 1], c[i + 2]});
                    break;
                }
                case K_CINDEX:
                    colorIndex = parseInts(b.body);
                    break;
                case K_DIFFUSE: {
                    float[] c = parseDoubles(b.body);
                    if (c.length >= 3) curDiffuse = new float[]{clamp(c[0]), clamp(c[1]), clamp(c[2])};
                    break;
                }
                case K_INDEX: {
                    int[] idx = parseInts(b.body);
                    ArrayList<Integer> poly = new ArrayList<>();
                    for (int i = 0; i < idx.length; i++) {
                        if (idx[i] < 0) {
                            emit(poly, verts, out, outCol, curDiffuse, colorList, colorIndex);
                            poly.clear();
                        } else poly.add(Integer.valueOf(idx[i]));
                    }
                    emit(poly, verts, out, outCol, curDiffuse, colorList, colorIndex);
                    if (curDiffuse != null || colorList != null) any = true;
                    break;
                }
            }
        }
        if (out.size() < 9) throw new IOException("VRML 中未找到可用的 IndexedFaceSet 面");
        float[] pos = new float[out.size()];
        for (int i = 0; i < pos.length; i++) pos[i] = out.get(i).floatValue();
        float[] carr = null;
        if (any && outCol.size() == out.size()) {
            carr = new float[outCol.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = outCol.get(i).floatValue();
        }
        MeshParser.Mesh mesh = MeshParser.buildMesh(pos, carr);
        mesh.zUp = false; // VRML / X3D 默认 Y 轴向上
        return mesh;
    }

    private static void collect(List<Block> dst, Pattern pat, int kind, String text) {
        Matcher m = pat.matcher(text);
        while (m.find()) {
            Block b = new Block(); b.start = m.start(); b.kind = kind; b.body = m.group(1);
            dst.add(b);
        }
    }

    private static float clamp(float v) { return MeshParser.clamp01(v > 1.001f ? v / 255f : v); }

    private static void emit(List<Integer> poly, float[] verts, ArrayList<Float> out,
                             ArrayList<Float> outCol, float[] diffuse, List<float[]> colors,
                             int[] cidx) {
        if (poly.size() < 3) return;
        int v0 = poly.get(0).intValue();
        for (int i = 1; i + 1 < poly.size(); i++) {
            int[] ids = {v0, poly.get(i).intValue(), poly.get(i + 1).intValue()};
            for (int id : ids) {
                vertex(id, verts, out);
                float[] c = colorFor(id, diffuse, colors, cidx);
                outCol.add(c[0]); outCol.add(c[1]); outCol.add(c[2]);
            }
        }
    }

    private static float[] colorFor(int vi, float[] diffuse, List<float[]> colors, int[] cidx) {
        if (colors != null) {
            int ci = cidx != null ? (vi < cidx.length ? cidx[vi] : -1) : vi;
            if (ci >= 0 && ci < colors.size()) return colors.get(ci);
        }
        return diffuse != null ? diffuse : new float[]{1f, 1f, 1f};
    }

    private static void vertex(int idx, float[] verts, ArrayList<Float> out) {
        int p = idx * 3;
        if (p < 0 || p + 2 >= verts.length) return;
        out.add(Float.valueOf(verts[p]));
        out.add(Float.valueOf(verts[p + 1]));
        out.add(Float.valueOf(verts[p + 2]));
    }

    private static String stripComments(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (String line : s.split("\n", -1)) {
            int h = line.indexOf('#');
            sb.append(h >= 0 ? line.substring(0, h) : line).append('\n');
        }
        return sb.toString();
    }

    private static float[] parseDoubles(String body) {
        ArrayList<Float> v = new ArrayList<>();
        String[] toks = body.replace(',', ' ').trim().split("\\s+");
        for (int i = 0; i < toks.length; i++) {
            try { v.add(Float.valueOf(Float.parseFloat(toks[i]))); } catch (Exception ignored) { }
        }
        float[] a = new float[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i).floatValue();
        return a;
    }

    private static int[] parseInts(String body) {
        ArrayList<Integer> v = new ArrayList<>();
        String[] toks = body.replace(',', ' ').trim().split("\\s+");
        for (int i = 0; i < toks.length; i++) {
            try { v.add(Integer.valueOf(Integer.parseInt(toks[i]))); } catch (Exception ignored) { }
        }
        int[] a = new int[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i).intValue();
        return a;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
