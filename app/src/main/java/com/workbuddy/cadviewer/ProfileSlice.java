package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;

/**
 * 胶条测量（v1.14.2 截面截交 / v1.14.3 粘圈展开长度）。
 *
 * <p>{@link #ring} 是 v1.14.3 的主入口：胶条**粘成圈**后，「周长」指沿圈中心线
 * 一周的展开长度（下料长度），不是截面周长——过圈的中面切一刀，交线得外圈 / 内圈
 * 两条环，展开长度 = (外圈周长 + 内圈周长) / 2，任意异型截面、任意圈形都成立。
 *
 * <p>{@link #build} 是 v1.14.2 的截面截交（量未粘圈胶条的端面截面周长）：
 * 胶条（密封条 / 垫条）的端面常是异型截面：弧段、鼓形、带碎面的小平面拼接，
 * 顶点还可能带微小抖动。{@link FaceOutline} 的共面生长在这种面上容易把平面切成碎块，
 * 只得到碎块的环。这里换一条路：**过拾取点取一个截面平面，与整张网格求交**，
 * 把交线段串成闭合环，取离拾取点最近的那个环，按实际边界累加周长——
 * 与网格怎么剖分无关，碎面、弧段、鼓形都能量出整圈。
 *
 * <p>两个关键处理：
 * <ul>
 * <li>**平面内偏移**：拾取点通常就在胶条端面上，端面整体落在截面平面内。
 *     把切割面沿法线往材料内侧偏移一小段（相对模型尺度 1e-5 起步），截面取在
 *     端面内侧一点点——棱柱形胶条周长与端面完全一致；偏移量阶梯递增重试，
 *     碎面 / 微凸端面一次切不全时加大偏移量切到碎面以下，取第一个能串出闭合环的。</li>
 * <li>**符号微扰**：顶点到平面的距离近 0 时统一推到正侧 ε，保证跨平面三角形
 *     恰好 2 条边相交，避免端面三角形本身产生横穿面内的假交线。</li>
 * </ul>
 *
 * <p>纯 Java、无 Android 依赖，可在 JVM 上回归（Probe26）。
 */
public final class ProfileSlice {

    /** 求交结果：全部闭合环 + 离拾取点最近的环。 */
    public static final class Result {
        /** 闭合环顶点（xyz 展开，首尾不重复），下标与 loopPerims 对齐。 */
        public float[][] loops = new float[0][];
        /** 每条闭合环的周长。 */
        public double[] loopPerims = new double[0];
        /** 离拾取点最近的环的周长（胶条截面周长）。 */
        public double perimeter = 0;
        /** 离拾取点最近的环（xyz 展开）。 */
        public float[] loop = new float[0];
        /** 离拾取点最近的环下标。 */
        public int nearest = -1;
        /** 闭合环总数（带孔截面 >1）。 */
        public int closedCount = 0;
        /** 开放链（开口圈的中面交线，内外边界各一条弧），仅 ring 路径使用。 */
        public float[][] openLoops = new float[0][];
        /** 每条开放链的长度，与 openLoops 对齐。 */
        public double[] openPerims = new double[0];
        /** 提示（多环时说明取了哪个；失败时为原因）。 */
        public String reason = "";

        public boolean ok() { return perimeter > 0 && loop.length >= 9; }
    }

    private static Result fail(String why) {
        Result r = new Result();
        r.reason = why;
        return r;
    }

    /**
     * @param pos      网格顶点（每三角形 9 个 float）
     * @param n        截面平面法线（取拾取点所在三角形的平面法线即可，朝向不限）
     * @param px,py,pz 拾取点（切割面过该点、再往材料内偏移）
     * @param radius   模型尺度（用于焊接容差）
     */
    public static Result build(float[] pos, float[] nIn,
                               float px, float py, float pz, float radius) {
        if (pos == null || pos.length < 9) return fail("网格为空");
        if (nIn == null) return fail("没有可用的截面方向");
        double nl = Math.sqrt((double) nIn[0] * nIn[0] + (double) nIn[1] * nIn[1]
                + (double) nIn[2] * nIn[2]);
        if (nl < 1e-12) return fail("截面方向退化");
        double nx = nIn[0] / nl, ny = nIn[1] / nl, nz = nIn[2] / nl;

        int triCount = pos.length / 9;
        int vCount = triCount * 3;

        // ---- 0. 把法线调成朝外（拾取点相对网格中心的外侧），偏移才有「往材料里」的语义 ----
        double cx = 0, cy = 0, cz = 0;
        for (int i = 0; i < vCount; i++) {
            cx += pos[i * 3]; cy += pos[i * 3 + 1]; cz += pos[i * 3 + 2];
        }
        cx /= vCount; cy /= vCount; cz /= vCount;
        double out = nx * (px - cx) + ny * (py - cy) + nz * (pz - cz);
        if (out < 0) { nx = -nx; ny = -ny; nz = -nz; }

        // ---- 1. 顶点平面投影（相对过拾取点的平面），用于偏移与微扰 ----
        double[] rel = new double[vCount];
        double maxAbs = 1e-12;
        for (int i = 0; i < vCount; i++) {
            rel[i] = nx * pos[i * 3] + ny * pos[i * 3 + 1] + nz * pos[i * 3 + 2];
        }
        double d0 = nx * px + ny * py + nz * pz;
        for (int i = 0; i < vCount; i++) {
            rel[i] -= d0;
            double a = Math.abs(rel[i]);
            if (a > maxAbs) maxAbs = a;
        }
        double eps = Math.max(maxAbs * 1e-7, 1e-12);

        // ---- 2. 阶梯偏移重试：1e-5 起步（棱柱端面直接命中），碎面 / 微凸切不全时加大 ----
        double[] scales = {1e-5, 1e-4, 1e-3, 1e-2};
        String lastWhy = "";
        for (int si = 0; si < scales.length; si++) {
            double shift = maxAbs * scales[si];
            double[] dist = new double[vCount];
            for (int i = 0; i < vCount; i++) {
                double d = rel[i] + shift;   // 平面往材料内（-n）挪 shift
                if (d > -eps && d < eps) d = eps;   // 近零统一推正侧：端面整面同侧被跳过
                dist[i] = d;
            }
            Result r = cut(pos, dist, eps, vCount, triCount, radius, false);
            if (r != null) return pickNearest(r, px, py, pz);
            lastWhy = "偏移 " + scales[si] + " 未闭合";
        }
        return fail("截面不闭合（可能点到了侧面，请点在胶条端面 / 截面上）· " + lastWhy);
    }

    // ================= v1.14.3 粘圈胶条的展开长度 =================

    /**
     * 粘圈胶条的周长（展开长度）：胶条粘成圈后，「周长」指**沿圈中心线一周的长度**
     * （下料长度），不是截面周长。做法：
     * <ol>
     * <li>取拾取点所在三角形的连通分量（顶点焊接 + 并查集）；</li>
     * <li>分量质心 + 协方差的最小方差轴作圈轴，过质心垂直于轴切一刀——
     *     正好是圈的中面；</li>
     * <li>中面与网格求交得外圈 / 内圈两条环，胶条展开长度 = (外圈周长 + 内圈周长) / 2。</li>
     * </ol>
     * 对平行曲线这条恒等式严格成立（P外 = L + 2πd、P内 = L − 2πd），
     * 所以异型截面、方条、椭圆圈都准；交线只在圈面上走，与网格剖分无关。
     * D 形圈等「平面恰好落在中面上」的情况切不出交线，沿轴双向阶梯偏移重试。
     */
    public static Result ring(float[] pos, float px, float py, float pz, float radius) {
        if (pos == null || pos.length < 9) return fail("网格为空");
        int triCount = pos.length / 9;

        // ---- 1. 拾取点最近三角形（质心距离即可，只用于选连通分量） ----
        int seed = -1;
        double bestD = Double.MAX_VALUE;
        for (int t = 0; t < triCount; t++) {
            double mx = 0, my = 0, mz = 0;
            for (int j = 0; j < 3; j++) {
                mx += pos[t * 9 + j * 3];
                my += pos[t * 9 + j * 3 + 1];
                mz += pos[t * 9 + j * 3 + 2];
            }
            double dx = mx / 3 - px, dy = my / 3 - py, dz = mz / 3 - pz;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bestD) { bestD = d; seed = t; }
        }
        if (seed < 0) return fail("没有找到该点所在的面片");

        // ---- 2. 顶点焊接 + 并查集 → 拾取点所在连通分量 ----
        ArrayList<float[]> vlist = new ArrayList<>();
        HashMap<Long, int[]> cells = new HashMap<>();
        float cell = Math.max(radius * 1e-5f, 1e-9f);
        double cellInv = 1.0 / cell;
        int[] corner = new int[triCount * 3];
        for (int t = 0; t < triCount; t++) {
            for (int j = 0; j < 3; j++) {
                corner[t * 3 + j] = weld(vlist, cells,
                        pos[t * 9 + j * 3], pos[t * 9 + j * 3 + 1], pos[t * 9 + j * 3 + 2],
                        cellInv, cell);
            }
        }
        int vCount = vlist.size();
        int[] parent = new int[vCount];
        for (int i = 0; i < vCount; i++) parent[i] = i;
        for (int t = 0; t < triCount; t++) {
            union(parent, corner[t * 3], corner[t * 3 + 1]);
            union(parent, corner[t * 3 + 1], corner[t * 3 + 2]);
        }
        int root = find(parent, corner[seed * 3]);
        boolean[] inComp = new boolean[triCount * 3];   // 按角点记，非分量角点不参与切割
        for (int i = 0; i < triCount * 3; i++) inComp[i] = find(parent, corner[i]) == root;

        // ---- 3. 分量质心 + 协方差 → 最小方差轴 = 圈轴；包围盒对角 = 偏移尺度 ----
        double cx = 0, cy = 0, cz = 0;
        int cn = 0;
        double minX = 0, minY = 0, minZ = 0, maxX = 0, maxY = 0, maxZ = 0;
        for (int i = 0; i < vCount; i++) {
            if (find(parent, i) != root) continue;
            float[] q = vlist.get(i);
            cx += q[0]; cy += q[1]; cz += q[2];
            if (cn == 0) {
                minX = maxX = q[0]; minY = maxY = q[1]; minZ = maxZ = q[2];
            } else {
                if (q[0] < minX) minX = q[0]; if (q[0] > maxX) maxX = q[0];
                if (q[1] < minY) minY = q[1]; if (q[1] > maxY) maxY = q[1];
                if (q[2] < minZ) minZ = q[2]; if (q[2] > maxZ) maxZ = q[2];
            }
            cn++;
        }
        if (cn < 3) return fail("胶条圈太小");
        cx /= cn; cy /= cn; cz /= cn;
        double m00 = 0, m01 = 0, m02 = 0, m11 = 0, m12 = 0, m22 = 0;
        for (int i = 0; i < vCount; i++) {
            if (find(parent, i) != root) continue;
            float[] q = vlist.get(i);
            double x = q[0] - cx, y = q[1] - cy, z = q[2] - cz;
            m00 += x * x; m01 += x * y; m02 += x * z;
            m11 += y * y; m12 += y * z; m22 += z * z;
        }
        double[] axis = minEigVec(m00, m01, m02, m11, m12, m22);
        double diag = Math.sqrt((maxX - minX) * (maxX - minX) + (maxY - minY) * (maxY - minY)
                + (maxZ - minZ) * (maxZ - minZ));
        if (diag < 1e-12) diag = (float) radius;

        // ---- 4. 中面切割 + 双向阶梯偏移（平面正好贴中面的 D 形圈挪一点再切） ----
        double[] scales = {0, 1e-4, -1e-4, 3e-4, -3e-4, 1e-3, -1e-3,
                3e-3, -3e-3, 1e-2, -1e-2, 3e-2, -3e-2, 1e-1, -1e-1};
        Result fallback = null;
        for (int si = 0; si < scales.length; si++) {
            double d0 = axis[0] * cx + axis[1] * cy + axis[2] * cz + diag * scales[si];
            double[] dist = new double[triCount * 3];
            double maxAbs = 0;
            for (int i = 0; i < triCount * 3; i++) {
                if (!inComp[i]) { dist[i] = 1; continue; }   // 非分量三角形整体同侧被跳过
                double d = axis[0] * pos[i * 3] + axis[1] * pos[i * 3 + 1]
                        + axis[2] * pos[i * 3 + 2] - d0;
                dist[i] = d;
                double a = Math.abs(d);
                if (a > maxAbs) maxAbs = a;
            }
            double eps = Math.max(maxAbs * 1e-7, 1e-12);
            for (int i = 0; i < triCount * 3; i++) {
                if (!inComp[i]) continue;
                double d = dist[i];
                if (d > -eps && d < eps) dist[i] = eps;      // 近零统一推正侧
            }
            Result r = cut(pos, dist, eps, triCount * 3, triCount, radius, true);
            if (r != null && r.closedCount >= 2) return pickTwo(r);
            if (r != null && fallback == null
                    && (r.loops.length > 0 || r.openLoops.length > 0)) fallback = r;
        }
        if (fallback != null && fallback.closedCount > 0 && fallback.loopPerims[0] > 0) {
            // 单闭合环：封闭但网格缺口的圈，中面只切出一条环——半周即胶条长度
            Result r = fallback;
            r.perimeter = r.loopPerims[0] / 2;
            r.loop = r.loops[0];
            r.nearest = 0;
            r.reason = String.format(java.util.Locale.US,
                    "只切出 1 条闭合环，按半周估算 · 环周长 %.2f", r.loopPerims[0]);
            return r;
        }
        if (fallback != null && fallback.openLoops.length > 0) {
            return pickOpen(fallback);
        }
        return fail("没有切出闭合环 · 请点在粘好的胶条圈侧面上");
    }

    /** 开口圈（C 形）：中面交线是外 / 内两条边界弧，两弧平均即中心线长度。 */
    private static Result pickOpen(Result r) {
        int n = r.openLoops.length;
        int i1 = 0, i2 = -1;
        for (int i = 1; i < n; i++) if (r.openPerims[i] > r.openPerims[i1]) i1 = i;
        for (int i = 0; i < n; i++) {
            if (i == i1) continue;
            if (i2 < 0 || r.openPerims[i] > r.openPerims[i2]) i2 = i;
        }
        double p1 = r.openPerims[i1], p2 = i2 >= 0 ? r.openPerims[i2] : 0;
        r.perimeter = n >= 2 ? (p1 + p2) / 2 : p1 / 2;
        r.loop = r.openLoops[i1];
        r.nearest = -1;
        r.reason = n >= 2
                ? String.format(java.util.Locale.US,
                        "开口圈 · 外弧 %.2f · 内弧 %.2f（两弧平均）",
                        Math.max(p1, p2), Math.min(p1, p2))
                : String.format(java.util.Locale.US,
                        "开口圈 · 单边界弧 %.2f（按半长估算）", p1);
        return r;
    }

    /** 双环（外圈 / 内圈）→ 展开长度 = (P1 + P2) / 2；loop 取较大环供描边。 */
    private static Result pickTwo(Result r) {
        int n = r.loops.length;
        int i1 = 0, i2 = -1;
        for (int i = 1; i < n; i++) if (r.loopPerims[i] > r.loopPerims[i1]) i1 = i;
        for (int i = 0; i < n; i++) {
            if (i == i1) continue;
            if (i2 < 0 || r.loopPerims[i] > r.loopPerims[i2]) i2 = i;
        }
        double p1 = r.loopPerims[i1], p2 = i2 >= 0 ? r.loopPerims[i2] : 0;
        r.nearest = i1;
        r.loop = r.loops[i1];
        r.perimeter = (p1 + p2) / 2;
        r.reason = String.format(java.util.Locale.US,
                "外圈 %.2f · 内圈 %.2f", Math.max(p1, p2), Math.min(p1, p2));
        return r;
    }

    /** 并查集：路径压缩查找。 */
    private static int find(int[] p, int i) {
        while (p[i] != i) { p[i] = p[p[i]]; i = p[i]; }
        return i;
    }

    private static void union(int[] p, int a, int b) {
        a = find(p, a); b = find(p, b);
        if (a != b) p[b] = a;
    }

    /**
     * 3×3 对称矩阵最小特征值对应的特征向量（幂迭代于 trace·I − M：
     * 协方差半正定，trace ≥ λmax，故 trace−λ 最小者即最小方差方向）。
     */
    private static double[] minEigVec(double m00, double m01, double m02,
                                      double m11, double m12, double m22) {
        double c = m00 + m11 + m22;
        double[] v = {0.31, 0.53, 0.79};
        for (int it = 0; it < 200; it++) {
            double x = c * v[0] - (m00 * v[0] + m01 * v[1] + m02 * v[2]);
            double y = c * v[1] - (m01 * v[0] + m11 * v[1] + m12 * v[2]);
            double z = c * v[2] - (m02 * v[0] + m12 * v[1] + m22 * v[2]);
            double l = Math.sqrt(x * x + y * y + z * z);
            if (l < 1e-18) { v[0] = 0.73; v[1] = -0.11; v[2] = 0.67; continue; }
            v[0] = x / l; v[1] = y / l; v[2] = z / l;
        }
        return v;
    }

    /** 给定各顶点符号距离（已微扰），求交线段 → 串环 → 最近环。失败返回 null。
     *  keepOpen 时同时收集开放链（开口圈的中面交线），存入 Result.openLoops。 */
    private static Result cut(float[] pos, double[] dist, double eps,
                              int vCount, int triCount, float radius, boolean keepOpen) {
        // ---- 逐三角形求交线段；端点焊接（相邻三角形共享边，交点公式一致天然重合） ----
        ArrayList<float[]> vlist = new ArrayList<>();
        HashMap<Long, int[]> cells = new HashMap<>();
        float cell = Math.max(radius * 1e-5f, 1e-9f);
        double cellInv = 1.0 / cell;
        HashSet<Long> seen = new HashSet<>();          // 线段去重（共享边）
        ArrayList<int[]> segs = new ArrayList<>();     // 焊接后端点对
        for (int t = 0; t < triCount; t++) {
            int o = t * 9;
            int[] vi = {t * 3, t * 3 + 1, t * 3 + 2};   // dist 按顶点序号（dist[t*3+j]）
            double dA = dist[vi[0]], dB = dist[vi[1]], dC = dist[vi[2]];
            if ((dA > 0) == (dB > 0) && (dB > 0) == (dC > 0)) continue;   // 同侧
            double[] xs = new double[3], ys = new double[3], zs = new double[3];
            int m = 0;
            for (int e = 0; e < 3; e++) {
                int i = vi[e], j = vi[(e + 1) % 3];
                if ((dist[i] > 0) == (dist[j] > 0)) continue;
                double di = dist[i], dj = dist[j];
                double tt = di / (di - dj);
                // 顶点 i 的坐标在 pos[i*3]，顶点 j 在 pos[j*3]（顶点序号 × 3）
                xs[m] = pos[i * 3] + (pos[j * 3] - pos[i * 3]) * tt;
                ys[m] = pos[i * 3 + 1] + (pos[j * 3 + 1] - pos[i * 3 + 1]) * tt;
                zs[m] = pos[i * 3 + 2] + (pos[j * 3 + 2] - pos[i * 3 + 2]) * tt;
                m++;
            }
            if (m < 2) continue;
            for (int a = 0; a < m; a++) {
                for (int b = a + 1; b < m; b++) {
                    double dx = xs[a] - xs[b], dy = ys[a] - ys[b], dz = zs[a] - zs[b];
                    double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (len < eps * 10) continue;   // 退化小段，丢
                    int ia = weld(vlist, cells, xs[a], ys[a], zs[a], cellInv, cell);
                    int ib = weld(vlist, cells, xs[b], ys[b], zs[b], cellInv, cell);
                    if (ia == ib) continue;
                    long key = edgeKey(ia, ib);
                    if (!seen.add(Long.valueOf(key))) continue;
                    segs.add(new int[]{ia, ib});
                }
            }
        }
        if (segs.isEmpty()) return null;

        // ---- 邻接表（无向：两端都能续） ----
        int segCount = segs.size();
        HashMap<Integer, ArrayList<Integer>> fromV = new HashMap<>();
        for (int i = 0; i < segCount; i++) {
            put(fromV, segs.get(i)[0], i);
            put(fromV, segs.get(i)[1], i);
        }
        float[] vx = new float[vlist.size()], vy = new float[vlist.size()],
                vz = new float[vlist.size()];
        for (int i = 0; i < vlist.size(); i++) {
            float[] q = vlist.get(i);
            vx[i] = q[0]; vy[i] = q[1]; vz[i] = q[2];
        }

        // ---- 串环：以段为种子双向生长，顶点接多条段时选方向变化最小的（最像同一条边界）。
        // 单向走会在开口链的死端上立刻断掉（v1.14.3 修复：开口圈中面交线是两条开放弧） ----
        boolean[] used = new boolean[segCount];
        ArrayList<float[]> loops = new ArrayList<>();
        ArrayList<Double> perims = new ArrayList<>();
        ArrayList<Boolean> closedL = new ArrayList<>();
        ArrayList<float[]> openL = new ArrayList<>();
        ArrayList<Double> openP = new ArrayList<>();
        for (int s = 0; s < segCount; s++) {
            if (used[s]) continue;
            used[s] = true;
            LinkedList<Integer> chain = new LinkedList<>();
            chain.add(Integer.valueOf(s));
            int headV = segs.get(s)[0];   // 链头外侧顶点
            int tailV = segs.get(s)[1];   // 链尾外侧顶点
            // 先向尾生长（闭合目标 = 链头），没闭合再向头生长（闭合目标 = 链尾）
            int[] tailR = grow(chain, tailV, headV, true, headV,
                    segs, fromV, used, vx, vy, vz);
            boolean loopClosed = tailR[0] == 1;
            tailV = tailR[1];
            if (!loopClosed) {
                int[] headR = grow(chain, headV, segs.get(s)[1], false, tailV,
                        segs, fromV, used, vx, vy, vz);
                loopClosed = headR[0] == 1;
                headV = headR[1];
            }
            int cn = chain.size();
            if (cn < 3) continue;
            int pn = loopClosed ? cn : cn + 1;
            float[] L = new float[pn * 3];
            int v = headV;
            double len = 0;
            for (int i = 0; i < cn; i++) {
                L[i * 3] = vx[v]; L[i * 3 + 1] = vy[v]; L[i * 3 + 2] = vz[v];
                int nv = other(chain.get(i).intValue(), v, segs);
                len += Math.sqrt(sq(vx[nv] - vx[v]) + sq(vy[nv] - vy[v]) + sq(vz[nv] - vz[v]));
                v = nv;
            }
            if (!loopClosed) {
                L[cn * 3] = vx[v]; L[cn * 3 + 1] = vy[v]; L[cn * 3 + 2] = vz[v];
            }
            if (len < radius * 1e-4) continue;   // 退化碎环
            loops.add(L);
            perims.add(Double.valueOf(len));
            closedL.add(Boolean.valueOf(loopClosed));
        }
        // 只保留闭合环（开放链说明该偏移下切不全，交给上层加大偏移重试；
        // ring 路径需要开放链——开口圈的中面交线就是内外两条边界弧）
        ArrayList<float[]> cl = new ArrayList<>();
        ArrayList<Double> cp = new ArrayList<>();
        for (int i = 0; i < loops.size(); i++) {
            if (closedL.get(i).booleanValue()) { cl.add(loops.get(i)); cp.add(perims.get(i)); }
            else { openL.add(loops.get(i)); openP.add(perims.get(i)); }
        }
        if (cl.isEmpty() && !keepOpen) return null;
        if (cl.isEmpty() && openL.isEmpty()) return null;

        Result r = new Result();
        r.loops = cl.toArray(new float[0][]);
        r.loopPerims = new double[cl.size()];
        r.closedCount = cl.size();
        for (int i = 0; i < cl.size(); i++) r.loopPerims[i] = cp.get(i).doubleValue();
        r.openLoops = openL.toArray(new float[0][]);
        r.openPerims = new double[openL.size()];
        for (int i = 0; i < openL.size(); i++) r.openPerims[i] = openP.get(i).doubleValue();
        return r;
    }

    /**
     * 链生长：从链端顶点 v 沿交线段继续走（forward=false 时向头部插入），
     * 接多条段时选转角最小的（最像同一条边界）；走到 stopV 闭合，或无段可接为止。
     * 返回 [是否闭合(1/0), 新端点顶点]。
     */
    private static int[] grow(LinkedList<Integer> chain, int v, int insideV,
                              boolean forward, int stopV, ArrayList<int[]> segs,
                              HashMap<Integer, ArrayList<Integer>> fromV, boolean[] used,
                              float[] vx, float[] vy, float[] vz) {
        int guard = used.length + 2;
        while (guard-- > 0) {
            if (v == stopV && chain.size() >= 3) return new int[]{1, v};
            ArrayList<Integer> cand = fromV.get(Integer.valueOf(v));
            if (cand == null) return new int[]{0, v};
            double dxIn = vx[v] - vx[insideV], dyIn = vy[v] - vy[insideV],
                    dzIn = vz[v] - vz[insideV];
            double dl = Math.sqrt(dxIn * dxIn + dyIn * dyIn + dzIn * dzIn);
            if (dl > 1e-20) { dxIn /= dl; dyIn /= dl; dzIn /= dl; }
            int pick = -1;
            double bestTurn = Double.MAX_VALUE;
            for (int q = 0; q < cand.size(); q++) {
                int e = cand.get(q).intValue();
                if (used[e]) continue;
                int nv = other(e, v, segs);
                double dx = vx[nv] - vx[v], dy = vy[nv] - vy[v], dz = vz[nv] - vz[v];
                double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (l < 1e-20) { pick = e; break; }
                dx /= l; dy /= l; dz /= l;
                double dot = dxIn * dx + dyIn * dy + dzIn * dz;
                if (dot < -1) dot = -1; else if (dot > 1) dot = 1;
                double turn = Math.acos(dot);   // 转角越小越像同一条边界
                if (turn < bestTurn) { bestTurn = turn; pick = e; }
            }
            if (pick < 0) return new int[]{0, v};
            used[pick] = true;
            if (forward) chain.addLast(Integer.valueOf(pick));
            else chain.addFirst(Integer.valueOf(pick));
            insideV = v;
            v = other(pick, v, segs);
        }
        return new int[]{0, v};
    }

    /** 在所有闭合环里选离拾取点最近的（环顶点到拾取点的最小距离）。 */
    public static Result pickNearest(Result r, float px, float py, float pz) {
        if (r == null || r.loops.length == 0) return r;
        double bestD = Double.MAX_VALUE;
        int best = 0;
        for (int li = 0; li < r.loops.length; li++) {
            float[] L = r.loops[li];
            for (int i = 0; i + 2 < L.length; i += 3) {
                double d = sq(L[i] - px) + sq(L[i + 1] - py) + sq(L[i + 2] - pz);
                if (d < bestD) { bestD = d; best = li; }
            }
        }
        r.nearest = best;
        r.loop = r.loops[best];
        r.perimeter = r.loopPerims[best];
        if (r.closedCount > 1) {
            r.reason = String.format(java.util.Locale.US,
                    "该截面共 %d 个闭合环，已取离点最近的（第 %d 个）",
                    r.closedCount, best + 1);
        }
        return r;
    }

    private static int other(int e, int v, ArrayList<int[]> segs) {
        int[] s = segs.get(e);
        return s[0] == v ? s[1] : s[0];
    }

    private static double sq(double v) { return v * v; }

    private static void put(HashMap<Integer, ArrayList<Integer>> m, int k, int v) {
        Integer key = Integer.valueOf(k);
        ArrayList<Integer> l = m.get(key);
        if (l == null) { l = new ArrayList<>(); m.put(key, l); }
        l.add(Integer.valueOf(v));
    }

    /** 端点焊接：26 邻格查容差内的已有点，命中复用，否则落新点。 */
    private static int weld(ArrayList<float[]> vlist, HashMap<Long, int[]> cells,
                            double x, double y, double z, double inv, float cell) {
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
        vlist.add(new float[]{(float) x, (float) y, (float) z});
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
}
