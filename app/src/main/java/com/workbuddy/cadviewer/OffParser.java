package com.workbuddy.cadviewer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * OFF 网格格式解析器。v1.7.0：COFF / NOFF 顶点行附带的 RGB(A) 会作为顶点色显示。
 */
public class OffParser {

    public MeshParser.Mesh parse(InputStream in) throws IOException {
        BufferedReader br = new BufferedReader(
                new InputStreamReader(in, Charset.forName("UTF-8")));
        List<float[]> verts = new ArrayList<>();
        List<int[]> faces = new ArrayList<>();

        String line;
        boolean sawMagic = false;
        boolean colored = false;
        int nv = -1, nf = -1;
        int vi = 0, fi = 0;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] t = line.split("\\s+");
            if (!sawMagic) {
                if (t[0].equalsIgnoreCase("OFF")) {
                    sawMagic = true;
                    if (t.length >= 4) { nv = Integer.parseInt(t[1]); nf = Integer.parseInt(t[2]); }
                } else if (t[0].equalsIgnoreCase("COFF") || t[0].equalsIgnoreCase("NOFF")) {
                    sawMagic = true;
                    colored = t[0].equalsIgnoreCase("COFF");
                    if (t.length >= 4) { nv = Integer.parseInt(t[1]); nf = Integer.parseInt(t[2]); }
                }
                continue;
            }
            if (nv < 0) {
                nv = Integer.parseInt(t[0]);
                if (t.length >= 2) nf = Integer.parseInt(t[1]);
                continue;
            }
            if (vi < nv) {
                float[] p = new float[]{Float.parseFloat(t[0]), Float.parseFloat(t[1]),
                        Float.parseFloat(t[2]), 1f, 1f, 1f};
                if (colored && t.length >= 6) {
                    float r = Float.parseFloat(t[3]), g = Float.parseFloat(t[4]),
                            b = Float.parseFloat(t[5]);
                    float k = Math.max(r, Math.max(g, b)) > 1.001f ? 1f / 255f : 1f;
                    p[3] = MeshParser.clamp01(r * k);
                    p[4] = MeshParser.clamp01(g * k);
                    p[5] = MeshParser.clamp01(b * k);
                }
                verts.add(p);
                vi++;
                continue;
            }
            if (fi < nf) {
                int n = Integer.parseInt(t[0]);
                int[] f = new int[n];
                for (int k = 0; k < n && k + 1 < t.length; k++) {
                    f[k] = Integer.parseInt(t[k + 1]);
                }
                faces.add(f);
                fi++;
            }
            if (vi >= nv && fi >= nf) break;
        }
        return build(verts, faces, colored);
    }

    private static MeshParser.Mesh build(List<float[]> verts, List<int[]> faces,
                                         boolean colored) {
        List<Float> pos = new ArrayList<>();
        List<Float> col = new ArrayList<>();
        for (int[] f : faces) {
            for (int k = 1; k + 1 < f.length; k++) {
                addTri(pos, col, verts, f[0], f[k], f[k + 1]);
            }
        }
        float[] arr = new float[pos.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = pos.get(i).floatValue();
        float[] carr = null;
        if (colored && col.size() == pos.size()) {
            carr = new float[col.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = col.get(i).floatValue();
        }
        return MeshParser.buildMesh(arr, carr);
    }

    private static void addTri(List<Float> pos, List<Float> col, List<float[]> v,
                               int a, int b, int c) {
        if (a < 0 || b < 0 || c < 0 || a >= v.size() || b >= v.size() || c >= v.size()) return;
        for (float[] p : new float[][]{v.get(a), v.get(b), v.get(c)}) {
            pos.add(p[0]); pos.add(p[1]); pos.add(p[2]);
            col.add(p[3]); col.add(p[4]); col.add(p[5]);
        }
    }
}
