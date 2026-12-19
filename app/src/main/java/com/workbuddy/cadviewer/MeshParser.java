package com.workbuddy.cadviewer;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** STL（二进制/ASCII）与 OBJ 网格解析器，输出三角面顶点数组并计算面法线。 */
public class MeshParser {

    public static class Mesh {
        public float[] positions; // 每顶点 x,y,z
        public float[] normals;   // 每顶点 nx,ny,nz
        /** v1.7.0：每顶点 RGB（0–1），长度必须等于 positions.length；null 表示文件无颜色，回退灰白。 */
        public float[] colors;
        public boolean zUp = true; // true: Z 轴向上（STL/3MF 等）；false: Y 轴向上（glTF/OBJ 标准）
        public float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        public float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;

        public float centerX() { return (minX + maxX) / 2; }
        public float centerY() { return (minY + maxY) / 2; }
        public float centerZ() { return (minZ + maxZ) / 2; }
        public float radius() {
            float dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
            return (float) (Math.sqrt(dx * dx + dy * dy + dz * dz) / 2.0);
        }
        public int triangleCount() { return positions.length / 9; }
        public boolean hasColors() {
            return colors != null && positions != null && colors.length == positions.length;
        }
        /** 分配颜色数组并全部置 1（白 = 不改变原灰白着色）。 */
        public void initColors() {
            colors = new float[positions.length];
            java.util.Arrays.fill(colors, 1f);
        }
        /** 给第 t 个三角形的三个顶点统一着色（按面/按材质）。 */
        public void setTriColor(int t, float r, float g, float b) {
            if (colors == null) initColors();
            int o = t * 9;
            if (o + 8 >= colors.length) return;
            for (int k = 0; k < 3; k++) {
                colors[o + k * 3] = r; colors[o + k * 3 + 1] = g; colors[o + k * 3 + 2] = b;
            }
        }
        /** 给展开后第 vi 个顶点着色（按顶点色）。 */
        public void setVertexColor(int vi, float r, float g, float b) {
            if (colors == null) initColors();
            int o = vi * 3;
            if (o + 2 >= colors.length) return;
            colors[o] = r; colors[o + 1] = g; colors[o + 2] = b;
        }
    }

    /** #RRGGBB / RRGGBB / "r g b" 浮点（0–1）→ RGB 数组；无法解析返回 null。 */
    public static float[] parseColor(String s) {
        if (s == null) return null;
        String v = s.trim();
        if (v.isEmpty()) return null;
        if (v.charAt(0) == '#') v = v.substring(1);
        if (v.length() == 6 || v.length() == 8) {
            try {
                long n = Long.parseLong(v.substring(0, 6), 16);
                return new float[]{((n >> 16) & 0xFF) / 255f,
                        ((n >> 8) & 0xFF) / 255f, (n & 0xFF) / 255f};
            } catch (Exception ignored) { }
        }
        String[] t = v.split("[\\s,]+");
        if (t.length >= 3) {
            try {
                float r = Float.parseFloat(t[0]), g = Float.parseFloat(t[1]), b = Float.parseFloat(t[2]);
                // OpenGL 颜色为线性 0–1；若写成 0–255 则归一化
                float mx = Math.max(r, Math.max(g, b));
                float k = mx > 1.001f ? 1f / 255f : 1f;
                return new float[]{clamp01(r * k), clamp01(g * k), clamp01(b * k)};
            } catch (Exception ignored) { }
        }
        return null;
    }

    public static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }

    /** MTL 材质名 → Kd 漫反射色（RGB 0–1）。 */
    public static Map<String, float[]> parseMtl(InputStream in) throws IOException {
        Map<String, float[]> out = new HashMap<>();
        BufferedReader br = new BufferedReader(new InputStreamReader(in, Charset.forName("UTF-8")));
        String cur = null, line;
        while ((line = br.readLine()) != null) {
            String l = line.trim();
            if (l.startsWith("newmtl ")) cur = l.substring(7).trim();
            else if (cur != null && (l.startsWith("Kd ") || l.startsWith("kd "))) {
                float[] c = parseColor(l.substring(3));
                if (c != null) out.put(cur, c);
            }
        }
        return out;
    }

    /** 读取 OBJ 引用的同目录 MTL 文件（外部 content Uri 通常无同目录访问能力，可传 null）。 */
    public interface SiblingProvider {
        InputStream open(String name) throws IOException;
    }

    public static Mesh parse(InputStream in, String filename) throws IOException {
        return parse(in, filename, null);
    }

    public static Mesh parse(InputStream in, String filename, SiblingProvider sib)
            throws IOException {
        String name = filename == null ? "" : filename.toLowerCase();
        if (name.endsWith(".obj")) return parseObj(in, sib);
        // 先探测是否为二进制 STL
        byte[] data = readAll(in);
        if (looksLikeBinaryStl(data)) return parseBinaryStl(data);
        return parseAsciiStl(new String(data, Charset.forName("UTF-8")));
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static boolean looksLikeBinaryStl(byte[] data) {
        if (data.length < 84) return false;
        long count = (data[80] & 0xFFL) | (data[81] & 0xFFL) << 8
                | (data[82] & 0xFFL) << 16 | (data[83] & 0xFFL) << 24;
        return 84 + count * 50 == data.length;
    }

    private static Mesh parseBinaryStl(byte[] data) {
        long count = (data[80] & 0xFFL) | (data[81] & 0xFFL) << 8
                | (data[82] & 0xFFL) << 16 | (data[83] & 0xFFL) << 24;
        int tris = (int) count;
        float[] pos = new float[tris * 9];
        float[] col = new float[tris * 9];
        java.util.Arrays.fill(col, 1f);
        int colored = 0;
        int off = 84;
        for (int t = 0; t < tris && off + 50 <= data.length; t++) {
            int p = off + 12; // 跳过法线（自行重算）
            for (int v = 0; v < 3; v++) {
                pos[t * 9 + v * 3] = leFloat(data, p);
                pos[t * 9 + v * 3 + 1] = leFloat(data, p + 4);
                pos[t * 9 + v * 3 + 2] = leFloat(data, p + 8);
                p += 12;
            }
            // v1.7.0：二进制 STL 的 2 字节 attribute 可被 CAD 软件写入面颜色
            // （常见 RGB555 + 最高位有效标志）。只有多数三角都带色才启用，避免把随机字节当色。
            int attr = (data[off + 48] & 0xFF) | (data[off + 49] & 0xFF) << 8;
            if ((attr & 0x8000) != 0) {
                float r = ((attr >> 10) & 31) / 31f, g = ((attr >> 5) & 31) / 31f,
                        b = (attr & 31) / 31f;
                for (int k = 0; k < 3; k++) {
                    col[t * 9 + k * 3] = r; col[t * 9 + k * 3 + 1] = g; col[t * 9 + k * 3 + 2] = b;
                }
                colored++;
            }
            off += 50;
        }
        boolean use = colored > 0 && colored * 2 >= tris;
        Mesh m = buildMesh(pos, use ? col : null);
        return m;
    }

    private static float leFloat(byte[] b, int off) {
        int bits = (b[off] & 0xFF) | (b[off + 1] & 0xFF) << 8
                | (b[off + 2] & 0xFF) << 16 | (b[off + 3] & 0xFF) << 24;
        return Float.intBitsToFloat(bits);
    }

    private static Mesh parseAsciiStl(String text) {
        List<Float> verts = new ArrayList<>();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                new java.io.ByteArrayInputStream(text.getBytes(Charset.forName("UTF-8")))));
        try {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("vertex")) {
                    String[] p = line.split("\\s+");
                    if (p.length >= 4) {
                        try {
                            verts.add(Float.parseFloat(p[1]));
                            verts.add(Float.parseFloat(p[2]));
                            verts.add(Float.parseFloat(p[3]));
                        } catch (NumberFormatException ignored) {}
                    }
                }
            }
        } catch (IOException ignored) {}
        float[] pos = new float[verts.size()];
        for (int i = 0; i < pos.length; i++) pos[i] = verts.get(i);
        return buildMesh(pos);
    }

    private static Mesh parseObj(InputStream in, SiblingProvider sib) throws IOException {
        List<Float> v = new ArrayList<>();
        List<Integer> idx = new ArrayList<>();
        List<float[]> triColors = new ArrayList<>();   // 每个展开三角面一个 RGB
        Map<String, float[]> mtl = new HashMap<>();
        float[] cur = null;
        boolean anyMtl = false;
        BufferedReader br = new BufferedReader(new InputStreamReader(in, Charset.forName("UTF-8")));
        String line;
        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.startsWith("mtllib ")) {
                // 同目录 .mtl：内置 assets 可打开；外部 content Uri 无同目录能力时跳过
                if (sib != null) {
                    String[] parts = line.substring(7).trim().split("\\s+");
                    for (String fn : parts) {
                        try {
                            InputStream mi = sib.open(fn);
                            if (mi != null) {
                                try { mtl.putAll(parseMtl(mi)); } finally { mi.close(); }
                            }
                        } catch (Exception ignored) { }
                    }
                }
            } else if (line.startsWith("usemtl ")) {
                String key = line.substring(7).trim();
                cur = mtl.get(key);
                if (cur == null) {
                    // MTL 不可读时按材质名派生稳定区分色，让多材质 OBJ 仍能分件显示
                    cur = deriveColor(key);
                }
                anyMtl = true;
            } else if (line.startsWith("v ")) {
                String[] p = line.split("\\s+");
                try {
                    v.add(Float.parseFloat(p[1]));
                    v.add(Float.parseFloat(p[2]));
                    v.add(Float.parseFloat(p[3]));
                } catch (Exception ignored) {}
            } else if (line.startsWith("f ")) {
                String[] p = line.split("\\s+");
                List<Integer> face = new ArrayList<>();
                for (int i = 1; i < p.length; i++) {
                    String token = p[i].split("/")[0];
                    try {
                        int vi = Integer.parseInt(token);
                        if (vi < 0) vi = v.size() / 3 + vi; else vi -= 1;
                        if (vi >= 0 && vi < v.size() / 3) face.add(vi);
                    } catch (NumberFormatException ignored) {}
                }
                for (int i = 1; i + 1 < face.size(); i++) { // 三角化（扇形）
                    idx.add(face.get(0)); idx.add(face.get(i)); idx.add(face.get(i + 1));
                    triColors.add(cur == null ? new float[]{1f, 1f, 1f} : cur);
                }
            }
        }
        float[] pos = new float[idx.size() * 3];
        for (int i = 0; i < idx.size(); i++) {
            int vi = idx.get(i);
            pos[i * 3] = v.get(vi * 3);
            pos[i * 3 + 1] = v.get(vi * 3 + 1);
            pos[i * 3 + 2] = v.get(vi * 3 + 2);
        }
        float[] col = null;
        if (anyMtl && triColors.size() * 9 == pos.length) {
            col = new float[pos.length];
            for (int t = 0; t < triColors.size(); t++) {
                float[] c = triColors.get(t);
                for (int k = 0; k < 3; k++) {
                    col[t * 9 + k * 3] = c[0];
                    col[t * 9 + k * 3 + 1] = c[1];
                    col[t * 9 + k * 3 + 2] = c[2];
                }
            }
        }
        return buildMesh(pos, col);
    }

    /** 材质名 → 稳定 HSL 色（仅 MTL 缺失时兜底，保证不同件不同色）。 */
    private static float[] deriveColor(String key) {
        int h = key == null ? 0 : key.hashCode();
        float hue = (h & 0x7FFFFFFF) % 360 / 360f;
        float s = 0.55f, l = 0.62f;
        float q = l < 0.5f ? l * (1 + s) : l + s - l * s;
        float p2 = 2 * l - q;
        return new float[]{hue2rgb(p2, q, hue + 1f / 3), hue2rgb(p2, q, hue),
                hue2rgb(p2, q, hue - 1f / 3)};
    }

    private static float hue2rgb(float p, float q, float t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1f / 6) return p + (q - p) * 6 * t;
        if (t < 1f / 2) return q;
        if (t < 2f / 3) return p + (q - p) * (2f / 3 - t) * 6;
        return p;
    }

    /** 计算面法线并构建 Mesh（供其他解析器复用）。 */
    static Mesh buildMesh(float[] pos) { return buildMesh(pos, null); }

    /**
     * v1.7.0：带颜色的构建入口。colors 为每顶点 RGB（长度须 = pos.length），
     * 长度不符或为 null 时视为无颜色数据，渲染器回退到原灰白。
     */
    static Mesh buildMesh(float[] pos, float[] colors) {
        Mesh m = new Mesh();
        int triCount = pos.length / 9;
        float[] nor = new float[pos.length];
        for (int t = 0; t < triCount; t++) {
            float ax = pos[t * 9],     ay = pos[t * 9 + 1], az = pos[t * 9 + 2];
            float bx = pos[t * 9 + 3], by = pos[t * 9 + 4], bz = pos[t * 9 + 5];
            float cx = pos[t * 9 + 6], cy = pos[t * 9 + 7], cz = pos[t * 9 + 8];
            float ux = bx - ax, uy = by - ay, uz = bz - az;
            float vx = cx - ax, vy = cy - ay, vz = cz - az;
            float nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len > 1e-12f) { nx /= len; ny /= len; nz /= len; }
            for (int k = 0; k < 3; k++) {
                nor[t * 9 + k * 3] = nx; nor[t * 9 + k * 3 + 1] = ny; nor[t * 9 + k * 3 + 2] = nz;
            }
            updateBounds(m, ax, ay, az); updateBounds(m, bx, by, bz); updateBounds(m, cx, cy, cz);
        }
        m.positions = pos;
        m.normals = nor;
        if (colors != null && colors.length == pos.length) m.colors = colors;
        if (m.minX > m.maxX) { m.minX = m.minY = m.minZ = 0; m.maxX = m.maxY = m.maxZ = 1; }
        return m;
    }

    private static void updateBounds(Mesh m, float x, float y, float z) {
        if (x < m.minX) m.minX = x; if (y < m.minY) m.minY = y; if (z < m.minZ) m.minZ = z;
        if (x > m.maxX) m.maxX = x; if (y > m.maxY) m.maxY = y; if (z > m.maxZ) m.maxZ = z;
    }
}
