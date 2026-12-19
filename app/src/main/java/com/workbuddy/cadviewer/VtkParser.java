package com.workbuddy.cadviewer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;

/**
 * legacy VTK ASCII（POLYDATA）解析器：POINTS + POLYGONS / TRIANGLE_STRIPS。
 * 多边形扇形三角化，TRIANGLE_STRIPS 按条带展开。
 *
 * <p>v1.7.0：读取 POINT_DATA 下的 {@code COLOR_SCALARS name 3/4} 作为顶点色
 * （uchar 0–255 或 float 0–1 自动归一化）。</p>
 *
 * <p>纯 Java，不依赖 Android API。</p>
 */
public class VtkParser {

    public MeshParser.Mesh parse(InputStream in) throws IOException {
        BufferedReader br = new BufferedReader(
                new InputStreamReader(in, Charset.forName("UTF-8")));
        ArrayList<Float> verts = new ArrayList<>();
        ArrayList<Float> out = new ArrayList<>();
        ArrayList<Float> outCol = new ArrayList<>();
        ArrayList<float[]> pointColors = new ArrayList<>();
        ArrayList<int[]> polys = new ArrayList<>();
        ArrayList<Boolean> strips = new ArrayList<>();
        String line;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] t = line.split("\\s+");
            String key = t[0].toUpperCase();
            if (key.equals("POINTS") && t.length >= 2) {
                int n = parseInt(t[1], 0);
                readNumbers(br, n * 3, verts);
            } else if (key.equals("COLOR_SCALARS") && t.length >= 3) {
                int ncomp = parseInt(t[2], 3);
                if (ncomp < 3) ncomp = 3;
                int npts = verts.size() / 3;
                ArrayList<Float> raw = new ArrayList<>();
                readNumbers(br, npts * ncomp, raw);
                float mx = 0f;
                for (Float v : raw) if (v.floatValue() > mx) mx = v.floatValue();
                float k = mx > 1.001f ? 1f / 255f : 1f;
                pointColors.clear();
                for (int i = 0; i + ncomp - 1 < raw.size() && i / ncomp < npts; i += ncomp) {
                    pointColors.add(new float[]{
                            MeshParser.clamp01(raw.get(i) * k),
                            MeshParser.clamp01(raw.get(i + 1) * k),
                            MeshParser.clamp01(raw.get(i + 2) * k)});
                }
            } else if (key.equals("POLYGONS") || key.equals("TRIANGLE_STRIPS")) {
                boolean strip = key.equals("TRIANGLE_STRIPS");
                int count = t.length >= 2 ? parseInt(t[1], 0) : 0;
                int total = t.length >= 3 ? parseInt(t[2], 0) : 0;
                ArrayList<Integer> nums = new ArrayList<>();
                if (total > 0) readInts(br, total, nums);
                else readIntsUntilBlank(br, nums);
                int p = 0;
                for (int f = 0; f < count && p < nums.size(); f++) {
                    int nv = nums.get(p++).intValue();
                    if (nv < 3 || p + nv > nums.size()) break;
                    int[] poly = new int[nv];
                    for (int k = 0; k < nv; k++) poly[k] = nums.get(p++).intValue();
                    polys.add(poly);
                    strips.add(Boolean.valueOf(strip));
                }
            }
            // LINES / VERTICES / CELL_DATA / POINT_DATA 等不生成三角面，跳过
        }
        // 面数据在前、COLOR_SCALARS 在后：必须先读完整文件再统一展开，
        // 否则顶点色数组还没就绪，所有面会拿到默认白。
        for (int f = 0; f < polys.size(); f++) {
            if (strips.get(f).booleanValue())
                emitStrip(polys.get(f), verts, out, outCol, pointColors);
            else
                emitPolygon(polys.get(f), verts, out, outCol, pointColors);
        }
        if (out.size() < 9) throw new IOException("VTK 中未找到可显示的三角面");
        float[] pos = new float[out.size()];
        for (int i = 0; i < pos.length; i++) pos[i] = out.get(i).floatValue();
        float[] carr = null;
        if (!pointColors.isEmpty() && outCol.size() == out.size()) {
            carr = new float[outCol.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = outCol.get(i).floatValue();
        }
        return MeshParser.buildMesh(pos, carr);
    }

    private static void readNumbers(BufferedReader br, int need, ArrayList<Float> dst)
            throws IOException {
        String line;
        while (need > 0 && (line = br.readLine()) != null) {
            if (line.trim().isEmpty()) continue;
            String[] t = line.trim().split("\\s+");
            for (int i = 0; i < t.length && need > 0; i++) {
                try { dst.add(Float.valueOf(Float.parseFloat(t[i]))); need--; }
                catch (Exception ignored) { }
            }
        }
    }

    private static void readInts(BufferedReader br, int need, ArrayList<Integer> dst)
            throws IOException {
        String line;
        while (need > 0 && (line = br.readLine()) != null) {
            if (line.trim().isEmpty()) continue;
            String[] t = line.trim().split("\\s+");
            for (int i = 0; i < t.length && need > 0; i++) {
                try { dst.add(Integer.valueOf(Integer.parseInt(t[i]))); need--; }
                catch (Exception ignored) { }
            }
        }
    }

    private static void readIntsUntilBlank(BufferedReader br, ArrayList<Integer> dst)
            throws IOException {
        String line;
        while ((line = br.readLine()) != null) {
            String s = line.trim();
            if (s.isEmpty()) break;
            String[] t = s.split("\\s+");
            boolean allInt = true;
            for (int i = 0; i < t.length; i++) {
                try { dst.add(Integer.valueOf(Integer.parseInt(t[i]))); }
                catch (Exception e) { allInt = false; }
            }
            if (!allInt) break;
        }
    }

    private static void vertex(int idx, ArrayList<Float> verts, ArrayList<Float> out,
                               ArrayList<Float> outCol, ArrayList<float[]> colors) {
        int p = idx * 3;
        if (p < 0 || p + 2 >= verts.size()) return;
        out.add(verts.get(p)); out.add(verts.get(p + 1)); out.add(verts.get(p + 2));
        float[] c = idx >= 0 && idx < colors.size() ? colors.get(idx) : WHITE;
        outCol.add(c[0]); outCol.add(c[1]); outCol.add(c[2]);
    }

    private static final float[] WHITE = {1f, 1f, 1f};

    private static void emitPolygon(int[] poly, ArrayList<Float> verts, ArrayList<Float> out,
                                    ArrayList<Float> outCol, ArrayList<float[]> colors) {
        for (int i = 1; i + 1 < poly.length; i++) {
            vertex(poly[0], verts, out, outCol, colors);
            vertex(poly[i], verts, out, outCol, colors);
            vertex(poly[i + 1], verts, out, outCol, colors);
        }
    }

    private static void emitStrip(int[] poly, ArrayList<Float> verts, ArrayList<Float> out,
                                  ArrayList<Float> outCol, ArrayList<float[]> colors) {
        for (int i = 0; i + 2 < poly.length; i++) {
            if ((i & 1) == 0) {
                vertex(poly[i], verts, out, outCol, colors);
                vertex(poly[i + 1], verts, out, outCol, colors);
                vertex(poly[i + 2], verts, out, outCol, colors);
            } else {
                vertex(poly[i + 1], verts, out, outCol, colors);
                vertex(poly[i], verts, out, outCol, colors);
                vertex(poly[i + 2], verts, out, outCol, colors);
            }
        }
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
    }
}
