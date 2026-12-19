package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.HashMap;

/**
 * 面轮廓周长（v1.12.0）。
 *
 * <p>给定网格 + 一个落在平面上的种子三角形，先按「法线同向 + 共面」把整张平面上的三角形
 * 聚成一个面片集合，再取该集合的**边界边**（只出现一次的边），串成闭合环，得到：
 * 外轮廓周长、每条边长、边数、净面积；带孔的面会多出内环。
 *
 * <p>为什么不用「拾取点附近所有共面三角形」了事：面距 / 壁厚那种聚合只求面积与法线，
 * 边界完全不管；周长必须精确知道「哪条边是自由边」，否则会把面内部的对角线也算进去。
 *
 * <p>纯 Java、无 Android 依赖，可在 JVM 上回归（Probe24）。
 */
public final class FaceOutline {

    /** 顶点焊接容差相对模型半径的比例：太小会把同一个点拆成两个（假边界），太大又会吃掉细边。 */
    private static final float WELD_RATIO = 1e-4f;
    /** 判定「拐角」的最小转角；小于它视为同一直线上的中间点，合并掉。 */
    private static final double CORNER_DEG = 1.5;

    /** 主轮廓（顶点 xyz 展开，首尾不重复），用于叠加层描线。 */
    public float[] mainLoop = new float[0];
    /** 主轮廓周长。 */
    public double perimeter;
    /** 全部环的周长之和（含内孔）。 */
    public double totalPerimeter;
    /** 净面积 = 外环 − 内孔（按边方向求有向面积）。 */
    public double area;
    /** 去掉共线点后的边长序列（按环顺序）。 */
    public float[] sides = new float[0];
    /** 主轮廓拐角数（= 边数）。 */
    public int corners;
    /** 环总数：1 = 实心面；>1 = 带孔 / 多块共面区域。 */
    public int loopCount;
    /** 参与该面的三角形数量。 */
    public int faceTris;
    /** 面片在世界坐标下的法线（用于标注朝向 / 判断矩形）。 */
    public float nx, ny, nz;
    /** 失败原因（成功时为空串）。 */
    public String reason = "";

    /** v1.14.0 圈长：全部环的顶点（xyz 展开，首尾不重复），下标与 loopPerims 对齐。 */
    public float[][] allLoops = new float[0][];
    /** v1.14.0 圈长：每条环的周长，下标与 allLoops 对齐。 */
    public double[] loopPerims = new double[0];

    public boolean ok() { return perimeter > 0 && mainLoop.length >= 9; }

    /** 是否近似矩形（4 边且相邻边垂直）：真机上量图框、板件最常见就是这种。 */
    public boolean rectangular() {
        if (corners != 4 || sides.length != 4) return false;
        double a = sides[0], b = sides[1];
        if (a < 1e-6 || b < 1e-6) return false;
        return Math.abs(a - sides[2]) < a * 0.02 && Math.abs(b - sides[3]) < b * 0.02;
    }

    /** 「长 × 宽」文本；非矩形返回空串。 */
    public String sizeText() {
        if (!rectangular()) return "";
        double a = Math.max(sides[0], sides[1]), b = Math.min(sides[0], sides[1]);
        return String.format(java.util.Locale.US, "%.2f × %.2f", a, b);
    }

    private static FaceOutline fail(String why) {
        FaceOutline o = new FaceOutline();
        o.reason = why;
        return o;
    }

    /**
     * @param pos     网格顶点（每三角形 9 个 float）
     * @param seedTri 种子三角形下标
     * @param tol     共面容差（沿法线的偏移）
     * @param radius  模型尺度（用于顶点焊接容差）
     */
    public static FaceOutline build(float[] pos, int seedTri, float tol, float radius) {
        if (pos == null || pos.length < 9) return fail("网格为空");
        int triCount = pos.length / 9;
        if (seedTri < 0 || seedTri >= triCount) return fail("没有可用的种子面片");
        if (tol <= 0f) tol = 1e-4f;

        float[] n = SolidMeasure.triNormal(pos, seedTri);
        if (n == null) return fail("种子面片退化（面积为 0）");
        int so = seedTri * 9;
        float px = (pos[so] + pos[so + 3] + pos[so + 6]) / 3f;
        float py = (pos[so + 1] + pos[so + 4] + pos[so + 7]) / 3f;
        float pz = (pos[so + 2] + pos[so + 5] + pos[so + 8]) / 3f;

        // ---- 1. 共面候选：法线同向（允许反向绕序）+ 面心到平面距离在容差内 ----
        boolean[] cand = new boolean[triCount];
        int candCount = 0;
        for (int t = 0; t < triCount; t++) {
            int o = t * 9;
            float tn = triNormalDot(pos, o, n);
            if (Math.abs(tn) < 0.995f) continue;
            float gx = (pos[o] + pos[o + 3] + pos[o + 6]) / 3f - px;
            float gy = (pos[o + 1] + pos[o + 4] + pos[o + 7]) / 3f - py;
            float gz = (pos[o + 2] + pos[o + 5] + pos[o + 8]) / 3f - pz;
            if (Math.abs(gx * n[0] + gy * n[1] + gz * n[2]) > tol) continue;
            cand[t] = true;
            candCount++;
        }
        if (candCount == 0) return fail("该点不在平面上");

        // ---- 2. 只对候选三角形的顶点做焊接（避免整网格建表，百万面也不卡） ----
        HashMap<Integer, Integer> g2l = new HashMap<>(Math.max(16, candCount * 3));
        HashMap<Long, int[]> cells = new HashMap<>();   // 格键 -> 该格内已分配的局部顶点 id
        ArrayList<float[]> vlist = new ArrayList<>();
        float cell = Math.max(radius * WELD_RATIO, 1e-7f);
        double cellInv = 1.0 / cell;

        int[] triLocal = new int[candCount * 3];
        int[] triSrc = new int[candCount];            // 候选下标 -> 原始三角形下标
        int k = 0;
        for (int t = 0; t < triCount; t++) {
            if (!cand[t]) continue;
            triSrc[k / 3] = t;
            int o = t * 9;
            for (int j = 0; j < 3; j++) {
                int gv = o + j * 3;
                Integer cached = g2l.get(Integer.valueOf(gv));
                if (cached != null) { triLocal[k++] = cached.intValue(); continue; }
                float x = pos[gv], y = pos[gv + 1], z = pos[gv + 2];
                int id = weld(vlist, cells, x, y, z, cellInv, cell);
                g2l.put(Integer.valueOf(gv), Integer.valueOf(id));
                triLocal[k++] = id;
            }
        }
        int welded = vlist.size();
        float[] vx = new float[welded], vy = new float[welded], vz = new float[welded];
        for (int i = 0; i < welded; i++) {
            float[] p = vlist.get(i);
            vx[i] = p[0]; vy[i] = p[1]; vz[i] = p[2];
        }

        // ---- 3. 顶点 -> 候选三角形，用于连通（区域生长） ----
        HashMap<Integer, ArrayList<Integer>> v2t = new HashMap<>();
        for (int i = 0; i < candCount; i++) {
            for (int j = 0; j < 3; j++) {
                Integer key = Integer.valueOf(triLocal[i * 3 + j]);
                ArrayList<Integer> l = v2t.get(key);
                if (l == null) { l = new ArrayList<>(); v2t.put(key, l); }
                l.add(Integer.valueOf(i));
            }
        }
        int seedLocal = -1;
        for (int i = 0; i < candCount; i++) {
            if (triSrc[i] == seedTri) { seedLocal = i; break; }
        }
        if (seedLocal < 0) return fail("种子面片未进入共面集合");

        boolean[] inFace = new boolean[candCount];
        int[] queue = new int[candCount];
        int qh = 0, qt = 0;
        queue[qt++] = seedLocal;
        inFace[seedLocal] = true;
        while (qh < qt) {
            int i = queue[qh++];
            for (int j = 0; j < 3; j++) {
                ArrayList<Integer> nb = v2t.get(Integer.valueOf(triLocal[i * 3 + j]));
                if (nb == null) continue;
                for (int q = 0; q < nb.size(); q++) {
                    int m = nb.get(q).intValue();
                    if (!inFace[m]) { inFace[m] = true; queue[qt++] = m; }
                }
            }
        }
        int faceTris = qt;
        if (faceTris < 1) return fail("面片集合为空");

        // ---- 4. 边界边：面片集合里只出现一次的边；方向按三角形绕序（法线朝 n 统一） ----
        HashMap<Long, int[]> edgeCount = new HashMap<>(faceTris * 2);
        ArrayList<int[]> edgeDir = new ArrayList<>(faceTris);
        for (int i = 0; i < candCount; i++) {
            if (!inFace[i]) continue;
            int a = triLocal[i * 3], b = triLocal[i * 3 + 1], c = triLocal[i * 3 + 2];
            // 绕序统一：三角形法线与 n 反向时交换 b/c，保证有向边一致
            if (triNormalDot(pos, triSrc[i] * 9, n) < 0f) { int tmp = b; b = c; c = tmp; }
            addEdge(edgeCount, edgeDir, a, b);
            addEdge(edgeCount, edgeDir, b, c);
            addEdge(edgeCount, edgeDir, c, a);
        }

        ArrayList<int[]> border = new ArrayList<>();
        for (int i = 0; i < edgeDir.size(); i++) {
            int[] e = edgeDir.get(i);
            long key = edgeKey(e[0], e[1]);
            int[] cnt = edgeCount.get(Long.valueOf(key));
            if (cnt != null && cnt[0] == 1) border.add(e);
        }
        if (border.isEmpty()) return fail("该面没有自由边（可能是封闭曲面）");

        // ---- 4b. T 型接点：一条长边被对面拆成几段短边（CAD 导出网格常见）时，
        //      按「落在边上的其它面顶点」把长边切开，再重新计数，否则内部接缝会被当成外轮廓。
        if (border.size() <= 20000 && welded <= 60000) {
            ArrayList<int[]> split = new ArrayList<>(border.size());
            for (int i = 0; i < border.size(); i++) {
                splitEdge(border.get(i), vx, vy, vz, welded, cell, split);
            }
            HashMap<Long, int[]> cnt2 = new HashMap<>(split.size() * 2);
            for (int i = 0; i < split.size(); i++) {
                long key = edgeKey(split.get(i)[0], split.get(i)[1]);
                int[] c = cnt2.get(Long.valueOf(key));
                if (c == null) cnt2.put(Long.valueOf(key), new int[]{1});
                else c[0]++;
            }
            ArrayList<int[]> kept = new ArrayList<>(split.size());
            for (int i = 0; i < split.size(); i++) {
                int[] seg = split.get(i);
                int[] c = cnt2.get(Long.valueOf(edgeKey(seg[0], seg[1])));
                if (c != null && c[0] == 1) kept.add(seg);
            }
            if (!kept.isEmpty()) border = kept;
        }

        // ---- 5. 串成闭合环 ----
        HashMap<Integer, ArrayList<Integer>> fromV = new HashMap<>();
        for (int i = 0; i < border.size(); i++) {
            Integer key = Integer.valueOf(border.get(i)[0]);
            ArrayList<Integer> l = fromV.get(key);
            if (l == null) { l = new ArrayList<>(); fromV.put(key, l); }
            l.add(Integer.valueOf(i));
        }
        boolean[] used = new boolean[border.size()];
        ArrayList<ArrayList<Integer>> loops = new ArrayList<>();
        for (int s = 0; s < border.size(); s++) {
            if (used[s]) continue;
            ArrayList<Integer> loop = new ArrayList<>();
            int cur = s;
            int guard = border.size() + 2;
            while (cur >= 0 && !used[cur] && guard-- > 0) {
                used[cur] = true;
                loop.add(Integer.valueOf(border.get(cur)[1]));
                int v = border.get(cur)[1];
                ArrayList<Integer> next = fromV.get(Integer.valueOf(v));
                int pick = -1;
                if (next != null) {
                    for (int q = 0; q < next.size(); q++) {
                        int m = next.get(q).intValue();
                        if (!used[m]) { pick = m; break; }
                    }
                }
                cur = pick;
            }
            if (loop.size() >= 3) loops.add(loop);
        }
        if (loops.isEmpty()) return fail("边界边无法串成闭合环");

        // ---- 6. 统计：每条环的周长 / 面积 / 拐角 ----
        FaceOutline out = new FaceOutline();
        out.faceTris = faceTris;
        out.nx = n[0]; out.ny = n[1]; out.nz = n[2];
        out.loopCount = loops.size();
        // v1.14.0 圈长：把每条环的顶点与周长都留下来，供「点在哪个环附近就量哪个环」
        out.allLoops = new float[loops.size()][];
        out.loopPerims = new double[loops.size()];

        double best = -1;
        int bestIdx = 0;
        double total = 0;
        double netArea = 0;
        int innerLoops = 0;
        for (int li = 0; li < loops.size(); li++) {
            ArrayList<Integer> loop = loops.get(li);
            int m = loop.size();
            float[] pts = new float[m * 3];
            for (int i = 0; i < m; i++) {
                int v = loop.get(i).intValue();
                pts[i * 3] = vx[v]; pts[i * 3 + 1] = vy[v]; pts[i * 3 + 2] = vz[v];
            }
            double len = 0;
            for (int i = 0; i < m; i++) {
                int j = (i + 1) % m;
                len += dist(pts, i, j);
            }
            out.allLoops[li] = pts;
            out.loopPerims[li] = len;
            total += len;
            double a = signedArea(pts, m, n);
            netArea += a;
            if (len > best) { best = len; bestIdx = li; }
            if (li != 0 && a < 0) innerLoops++;
        }
        out.perimeter = best;
        out.totalPerimeter = total;
        out.area = Math.abs(netArea);

        // 主环：复用 allLoops 里周长最大的那条，去掉共线点求边长
        float[] pts = out.allLoops[bestIdx];
        int m = pts.length / 3;
        ArrayList<Integer> cornersIdx = cornersOf(pts, m);
        out.mainLoop = pts;
        out.corners = cornersIdx.size();
        float[] sides = new float[cornersIdx.size()];
        for (int i = 0; i < cornersIdx.size(); i++) {
            int i0 = cornersIdx.get(i).intValue();
            int i1 = cornersIdx.get((i + 1) % cornersIdx.size()).intValue();
            sides[i] = (float) dist(pts, i0, i1);
        }
        out.sides = sides;
        if (innerLoops > 0) out.reason = "含 " + innerLoops + " 个内环";
        return out;
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private static float triNormalDot(float[] pos, int o, float[] n) {
        double ux = pos[o + 3] - pos[o], uy = pos[o + 4] - pos[o + 1], uz = pos[o + 5] - pos[o + 2];
        double wx = pos[o + 6] - pos[o], wy = pos[o + 7] - pos[o + 1], wz = pos[o + 8] - pos[o + 2];
        double mx = uy * wz - uz * wy, my = uz * wx - ux * wz, mz = ux * wy - uy * wx;
        double ml = Math.sqrt(mx * mx + my * my + mz * mz);
        if (ml < 1e-12) return 0f;
        return (float) ((mx * n[0] + my * n[1] + mz * n[2]) / ml);
    }

    /**
     * 把一条有向边按「落在它上面的其它面顶点」切开，结果按行进方向输出到 out。
     * 端点严格在内部（t∈(0,1)）且到直线距离小于焊接容差才算落在边上。
     */
    private static void splitEdge(int[] e, float[] vx, float[] vy, float[] vz,
                                  int welded, float tol, ArrayList<int[]> out) {
        int a = e[0], b = e[1];
        double ax = vx[a], ay = vy[a], az = vz[a];
        double dx = vx[b] - ax, dy = vy[b] - ay, dz = vz[b] - az;
        double len2 = dx * dx + dy * dy + dz * dz;
        if (len2 < 1e-20) { out.add(e); return; }
        double minX = Math.min(ax, ax + dx) - tol, maxX = Math.max(ax, ax + dx) + tol;
        double minY = Math.min(ay, ay + dy) - tol, maxY = Math.max(ay, ay + dy) + tol;
        double minZ = Math.min(az, az + dz) - tol, maxZ = Math.max(az, az + dz) + tol;

        int[] ids = new int[8];
        double[] ts = new double[8];
        int n = 0;
        for (int v = 0; v < welded; v++) {
            if (v == a || v == b) continue;
            double px = vx[v], py = vy[v], pz = vz[v];
            if (px < minX || px > maxX || py < minY || py > maxY || pz < minZ || pz > maxZ) continue;
            double t = ((px - ax) * dx + (py - ay) * dy + (pz - az) * dz) / len2;
            if (t <= 1e-4 || t >= 1 - 1e-4) continue;
            double qx = ax + t * dx, qy = ay + t * dy, qz = az + t * dz;
            double ex = px - qx, ey = py - qy, ez = pz - qz;
            if (ex * ex + ey * ey + ez * ez > (double) tol * tol) continue;
            if (n == ids.length) {
                ids = java.util.Arrays.copyOf(ids, n * 2);
                ts = java.util.Arrays.copyOf(ts, n * 2);
            }
            // 插入排序，按 t 递增
            int k = n;
            while (k > 0 && ts[k - 1] > t) {
                ts[k] = ts[k - 1];
                ids[k] = ids[k - 1];
                k--;
            }
            ts[k] = t;
            ids[k] = v;
            n++;
        }
        int prev = a;
        for (int i = 0; i < n; i++) {
            out.add(new int[]{prev, ids[i]});
            prev = ids[i];
        }
        out.add(new int[]{prev, b});
    }

    /** 顶点焊接：优先在同一格及 26 个邻格里找容差内的已有点。 */    private static int weld(ArrayList<float[]> vlist, HashMap<Long, int[]> cells,
                            float x, float y, float z, double inv, float cell) {
        long cx = Math.round(x * inv), cy = Math.round(y * inv), cz = Math.round(z * inv);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int[] bucket = cells.get(Long.valueOf(cellKey(cx + dx, cy + dy, cz + dz)));
                    if (bucket == null) continue;
                    for (int i = 0; i < bucket.length; i++) {
                        float[] p = vlist.get(bucket[i]);
                        if (Math.abs(p[0] - x) <= cell && Math.abs(p[1] - y) <= cell
                                && Math.abs(p[2] - z) <= cell) return bucket[i];
                    }
                }
            }
        }
        int id = vlist.size();
        vlist.add(new float[]{x, y, z});
        Long key = Long.valueOf(cellKey(cx, cy, cz));
        int[] bucket = cells.get(key);
        if (bucket == null) {
            cells.put(key, new int[]{id});
        } else {
            int[] nb = new int[bucket.length + 1];
            System.arraycopy(bucket, 0, nb, 0, bucket.length);
            nb[bucket.length] = id;
            cells.put(key, nb);
        }
        return id;
    }

    private static long cellKey(long x, long y, long z) {
        return (x & 0x1FFFFF) << 42 | (y & 0x1FFFFF) << 21 | (z & 0x1FFFFF);
    }

    private static long edgeKey(int a, int b) {
        int lo = Math.min(a, b), hi = Math.max(a, b);
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }

    private static void addEdge(HashMap<Long, int[]> count, ArrayList<int[]> dir, int a, int b) {
        long key = edgeKey(a, b);
        int[] c = count.get(Long.valueOf(key));
        if (c == null) count.put(Long.valueOf(key), new int[]{1});
        else c[0]++;
        dir.add(new int[]{a, b});
    }

    private static double dist(float[] p, int i, int j) {
        double dx = p[i * 3] - p[j * 3], dy = p[i * 3 + 1] - p[j * 3 + 1],
                dz = p[i * 3 + 2] - p[j * 3 + 2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** 环的有向面积（投影到法线 n 的平面上）。外环为正、内孔为负。 */
    private static double signedArea(float[] p, int m, float[] n) {
        double sx = 0, sy = 0, sz = 0;
        for (int i = 0; i < m; i++) {
            int j = (i + 1) % m;
            double ax = p[i * 3], ay = p[i * 3 + 1], az = p[i * 3 + 2];
            double bx = p[j * 3], by = p[j * 3 + 1], bz = p[j * 3 + 2];
            sx += ay * bz - az * by;
            sy += az * bx - ax * bz;
            sz += ax * by - ay * bx;
        }
        return 0.5 * (sx * n[0] + sy * n[1] + sz * n[2]);
    }

    /** 去掉同一直线上的中间点，留下真正的拐角。 */
    private static ArrayList<Integer> cornersOf(float[] p, int m) {
        ArrayList<Integer> idx = new ArrayList<>(m);
        for (int i = 0; i < m; i++) idx.add(Integer.valueOf(i));
        boolean changed = true;
        int guard = 0;
        while (changed && idx.size() > 3 && guard++ < 64) {
            changed = false;
            for (int i = 0; i < idx.size(); i++) {
                int pm = idx.get((i - 1 + idx.size()) % idx.size()).intValue();
                int pc = idx.get(i).intValue();
                int pn = idx.get((i + 1) % idx.size()).intValue();
                if (angleDeg(p, pm, pc, pn) < CORNER_DEG) {
                    idx.remove(i);
                    changed = true;
                    break;
                }
            }
        }
        return idx;
    }

    /** 中间点为顶点时的转角（0° = 完全共线）。 */
    private static double angleDeg(float[] p, int a, int b, int c) {
        double ux = p[b * 3] - p[a * 3], uy = p[b * 3 + 1] - p[a * 3 + 1],
                uz = p[b * 3 + 2] - p[a * 3 + 2];
        double wx = p[c * 3] - p[b * 3], wy = p[c * 3 + 1] - p[b * 3 + 1],
                wz = p[c * 3 + 2] - p[b * 3 + 2];
        double lu = Math.sqrt(ux * ux + uy * uy + uz * uz);
        double lw = Math.sqrt(wx * wx + wy * wy + wz * wz);
        if (lu < 1e-12 || lw < 1e-12) return 0;
        double dot = (ux * wx + uy * wy + uz * wz) / (lu * lw);
        double cx = uy * wz - uz * wy, cy = uz * wx - ux * wz, cz = ux * wy - uy * wx;
        double cross = Math.sqrt(cx * cx + cy * cy + cz * cz) / (lu * lw);
        return Math.toDegrees(Math.atan2(cross, dot));
    }

    /** 供 UI 拼「完整边界」文本（含内孔信息）。 */
    public String summary(int loopCountAll, double allPerimeter) {
        StringBuilder b = new StringBuilder();
        b.append(String.format(java.util.Locale.US, "周长 %.2f", perimeter));
        if (corners >= 3) b.append(" · ").append(corners).append(" 边");
        String sz = sizeText();
        if (!sz.isEmpty()) b.append(" · ").append(sz);
        if (area > 0) b.append(String.format(java.util.Locale.US, " · 面积 %.2f", area));
        if (loopCountAll > 1) {
            b.append(String.format(java.util.Locale.US, " · 含 %d 环（合计 %.2f）",
                    loopCountAll - 1, allPerimeter - perimeter));
        }
        return b.toString();
    }
}
