package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;

/**
 * 装配树 / BOM（v1.12.0）。
 *
 * <p>3D 格式里只有 STEP / 3MF / glTF 之类带「装配节点」的文件才有真实零件名，
 * STL / OBJ / PLY 通篇是一张三角面片汤。这里统一按**连通体**拆件：把共享顶点的
 * 三角形并成一个零件，于是「车削件 + 两个螺栓」这种网格会自然拆成 3 件。
 *
 * <p>每件给出面数、包围盒尺寸、体积、表面积，可单独隔离显示、导出 BOM 表。
 * 拆件只是显示与统计的分组，不改动几何，也不影响测量。
 *
 * <p>纯 Java、无 Android 依赖，可 JVM 回归（Probe24）。
 */
public final class AssemblyTree {

    /** 超过这个面数不做拆件：并查集 + 顶点哈希在手机上会吃掉几十 MB。 */
    public static final int MAX_TRIS = 260000;
    /** 最多列出多少件；其余合并到「其它零件」。 */
    public static final int MAX_PARTS = 60;

    public static final class Part {
        public int index;
        public String name = "";
        public int triCount;
        public int[] tris;
        public float minX, minY, minZ, maxX, maxY, maxZ;
        public double volume;
        public double area;

        public float sizeX() { return maxX - minX; }
        public float sizeY() { return maxY - minY; }
        public float sizeZ() { return maxZ - minZ; }

        /** 包围盒尺寸，长→短排序（同一件在不同朝向下读出来一样）。 */
        public String sizeText() {
            float[] s = new float[]{sizeX(), sizeY(), sizeZ()};
            Arrays.sort(s);
            return String.format(java.util.Locale.US, "%.2f × %.2f × %.2f", s[2], s[1], s[0]);
        }

        public float maxSize() { return Math.max(sizeX(), Math.max(sizeY(), sizeZ())); }

        public boolean containsTri(int t) {
            if (tris == null) return false;
            int lo = 0, hi = tris.length - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (tris[mid] == t) return true;
                if (tris[mid] < t) lo = mid + 1;
                else hi = mid - 1;
            }
            return false;
        }
    }

    public static final class Result {
        public final ArrayList<Part> parts = new ArrayList<>();
        /** 模型过大被跳过拆件（parts 里会给一个整体件）。 */
        public boolean tooBig;
        public int totalTris;
        public String note = "";

        public int size() { return parts.size(); }

        public double totalVolume() {
            double v = 0;
            for (Part p : parts) v += p.volume;
            return v;
        }
    }

    private AssemblyTree() {}

    public static Result build(float[] pos, float radius) {
        Result r = new Result();
        if (pos == null || pos.length < 9) {
            r.note = "网格为空";
            return r;
        }
        int tri = pos.length / 9;
        r.totalTris = tri;
        if (tri > MAX_TRIS) {
            // 直接给一个整体件：面数太多，拆件的并查集在手机上不划算
            Part all = new Part();
            all.index = 1;
            all.name = "整体模型";
            all.triCount = tri;
            all.tris = new int[0];      // 空 = 全部
            bboxOf(pos, null, all);
            double[] va = volumeArea(pos, null);
            all.volume = va[0];
            all.area = va[1];
            r.parts.add(all);
            r.tooBig = true;
            r.note = "面数超过 " + MAX_TRIS + "，未做拆件（BOM 只有一行）";
            return r;
        }

        float cell = Math.max(radius * 1e-4f, 1e-7f);
        double inv = 1.0 / cell;
        int[] parent = new int[tri];
        for (int i = 0; i < tri; i++) parent[i] = i;
        HashMap<Long, Integer> firstTri = new HashMap<>(tri * 2);

        for (int t = 0; t < tri; t++) {
            int o = t * 9;
            for (int j = 0; j < 3; j++) {
                int p = o + j * 3;
                long key = qkey(pos[p], pos[p + 1], pos[p + 2], inv);
                Integer other = firstTri.get(Long.valueOf(key));
                if (other == null) {
                    firstTri.put(Long.valueOf(key), Integer.valueOf(t));
                } else if (other.intValue() != t) {
                    union(parent, t, other.intValue());
                }
            }
        }
        firstTri.clear();

        // 统计每根根节点下的三角形
        int[] count = new int[tri];
        for (int t = 0; t < tri; t++) count[find(parent, t)]++;

        int[][] tris = new int[tri][];
        int[] fill = new int[tri];
        for (int t = 0; t < tri; t++) {
            int root = find(parent, t);
            if (tris[root] == null) tris[root] = new int[count[root]];
            tris[root][fill[root]++] = t;      // t 递增，天然有序，containsTri 可二分
        }

        ArrayList<Part> list = new ArrayList<>();
        for (int t = 0; t < tri; t++) {
            if (tris[t] == null) continue;
            Part p = new Part();
            p.triCount = tris[t].length;
            p.tris = tris[t];
            bboxOf(pos, p.tris, p);
            double[] va = volumeArea(pos, p.tris);
            p.volume = va[0];
            p.area = va[1];
            list.add(p);
        }
        // 体积大的排前面（主体件一眼可见），体积相同的按面数
        java.util.Collections.sort(list, new Comparator<Part>() {
            @Override public int compare(Part a, Part b) {
                int c = Double.compare(b.volume, a.volume);
                if (c != 0) return c;
                return Integer.compare(b.triCount, a.triCount);
            }
        });

        // 超过上限时把最小的若干件合成一件，BOM 不至于几千行
        if (list.size() > MAX_PARTS) {
            Part rest = new Part();
            rest.name = "其它零件";
            int n = 0;
            for (int i = MAX_PARTS - 1; i < list.size(); i++) n += list.get(i).triCount;
            int[] all = new int[n];
            int k = 0;
            for (int i = MAX_PARTS - 1; i < list.size(); i++) {
                Part p = list.get(i);
                System.arraycopy(p.tris, 0, all, k, p.tris.length);
                k += p.tris.length;
                rest.volume += p.volume;
                rest.area += p.area;
                rest.triCount += p.triCount;
            }
            Arrays.sort(all);
            rest.tris = all;
            rest.minX = rest.minY = rest.minZ = Float.MAX_VALUE;
            rest.maxX = rest.maxY = rest.maxZ = -Float.MAX_VALUE;
            for (int i = MAX_PARTS - 1; i < list.size(); i++) {
                Part p = list.get(i);
                rest.minX = Math.min(rest.minX, p.minX); rest.maxX = Math.max(rest.maxX, p.maxX);
                rest.minY = Math.min(rest.minY, p.minY); rest.maxY = Math.max(rest.maxY, p.maxY);
                rest.minZ = Math.min(rest.minZ, p.minZ); rest.maxZ = Math.max(rest.maxZ, p.maxZ);
            }
            list.subList(MAX_PARTS - 1, list.size()).clear();
            list.add(rest);
            r.note = "件数较多，尾部零件已合并";
        }

        int i = 1;
        for (Part p : list) {
            p.index = i;
            if (p.name == null || p.name.isEmpty()) p.name = "零件 " + i;
            i++;
        }
        r.parts.addAll(list);
        return r;
    }

    /** 过滤用的「保留集合」：part 的三角形下标；part 为空表示全部。 */
    public static boolean[] maskFor(Result r, Part keep) {
        if (r == null) return null;
        int n = r.totalTris;
        boolean[] m = new boolean[n];
        if (keep == null || keep.tris == null || keep.tris.length == 0) {
            Arrays.fill(m, true);
            return m;
        }
        for (int i = 0; i < keep.tris.length; i++) {
            int t = keep.tris[i];
            if (t >= 0 && t < n) m[t] = true;
        }
        return m;
    }

    /** BOM 表格（UTF-8 CSV）。 */
    public static String csv(Result r, String title, String unit) {
        StringBuilder b = new StringBuilder();
        b.append("序号,名称,三角面数,尺寸(长×宽×高 ").append(unit).append("),体积(")
                .append(unit).append("³),表面积(").append(unit).append("²)\n");
        if (r != null) {
            for (Part p : r.parts) {
                b.append(p.index).append(',')
                        .append(escape(p.name)).append(',')
                        .append(p.triCount).append(',')
                        .append(p.sizeText()).append(',')
                        .append(String.format(java.util.Locale.US, "%.2f", p.volume)).append(',')
                        .append(String.format(java.util.Locale.US, "%.2f", p.area)).append('\n');
            }
        }
        return b.toString();
    }

    /** 清单文本（复制 / 分享用）。 */
    public static String plain(Result r, String title, String unit) {
        StringBuilder b = new StringBuilder();
        b.append(title == null ? "装配树" : title).append('\n');
        if (r == null) return b.toString();
        b.append("共 ").append(r.parts.size()).append(" 件 · ")
                .append(r.totalTris).append(" 面\n");
        for (Part p : r.parts) {
            b.append(String.format(java.util.Locale.US,
                    "%2d. %-12s %6d 面   %s   V %.1f %s³\n",
                    p.index, p.name, p.triCount, p.sizeText(), p.volume, unit));
        }
        if (!r.note.isEmpty()) b.append("注：").append(r.note).append('\n');
        return b.toString();
    }

    // ------------------------------------------------------------------

    private static void bboxOf(float[] pos, int[] tris, Part p) {
        float mnx = Float.MAX_VALUE, mny = Float.MAX_VALUE, mnz = Float.MAX_VALUE;
        float mxx = -Float.MAX_VALUE, mxy = -Float.MAX_VALUE, mxz = -Float.MAX_VALUE;
        if (tris == null) {
            for (int o = 0; o + 8 < pos.length; o += 3) {
                float x = pos[o], y = pos[o + 1], z = pos[o + 2];
                if (x < mnx) mnx = x; if (x > mxx) mxx = x;
                if (y < mny) mny = y; if (y > mxy) mxy = y;
                if (z < mnz) mnz = z; if (z > mxz) mxz = z;
            }
        } else {
            for (int i = 0; i < tris.length; i++) {
                int o = tris[i] * 9;
                for (int j = 0; j < 3; j++) {
                    float x = pos[o + j * 3], y = pos[o + j * 3 + 1], z = pos[o + j * 3 + 2];
                    if (x < mnx) mnx = x; if (x > mxx) mxx = x;
                    if (y < mny) mny = y; if (y > mxy) mxy = y;
                    if (z < mnz) mnz = z; if (z > mxz) mxz = z;
                }
            }
        }
        p.minX = mnx; p.minY = mny; p.minZ = mnz;
        p.maxX = mxx; p.maxY = mxy; p.maxZ = mxz;
    }

    /** 体积（散度定理）/ 表面积。 */
    private static double[] volumeArea(float[] pos, int[] tris) {
        double vol = 0, area = 0;
        int n = tris == null ? pos.length / 9 : tris.length;
        for (int i = 0; i < n; i++) {
            int o = (tris == null ? i : tris[i]) * 9;
            double ax = pos[o], ay = pos[o + 1], az = pos[o + 2];
            double bx = pos[o + 3], by = pos[o + 4], bz = pos[o + 5];
            double cx = pos[o + 6], cy = pos[o + 7], cz = pos[o + 8];
            vol += (ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx)
                    + az * (bx * cy - by * cx)) / 6.0;
            double ux = bx - ax, uy = by - ay, uz = bz - az;
            double vx = cx - ax, vy = cy - ay, vz = cz - az;
            double mx = uy * vz - uz * vy, my = uz * vx - ux * vz, mz = ux * vy - uy * vx;
            area += Math.sqrt(mx * mx + my * my + mz * mz) * 0.5;
        }
        return new double[]{Math.abs(vol), area};
    }

    private static long qkey(float x, float y, float z, double inv) {
        long ix = Math.round(x * inv), iy = Math.round(y * inv), iz = Math.round(z * inv);
        return (ix & 0x1FFFFF) << 42 | (iy & 0x1FFFFF) << 21 | (iz & 0x1FFFFF);
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a), rb = find(parent, b);
        if (ra != rb) parent[rb] = ra;
    }

    private static String escape(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }
}
