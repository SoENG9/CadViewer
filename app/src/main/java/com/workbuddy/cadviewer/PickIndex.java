package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

/**
 * 拾取特征索引：模型/图纸加载时一次性预处理，之后每次长按拾取只做「附近块查询 + 投影 + 可见性剔除」。
 *
 * 候选特征共 5 类（优先级见 PickFeature）：
 *  - 顶点 VERTEX        : 折线端点 / 网格去重顶点 / POINT 实体
 *  - 交点 INTERSECTION  : 2D 线段真实交叉点；3D 边界环上的棱角拐点（≥3 条棱交汇）
 *  - 圆心 CENTER        : 2D CIRCLE/ARC/ELLIPSE 定圆；3D 近似圆形的边界环（孔/圆柱端面）拟合圆心
 *  - 边中点 MIDPOINT    : 线段 / 网格去重边的中点
 *  - 面中心 FACE_CENTER : 2D 填充多边形质心；3D 三角形质心（带外法线）
 *
 * 加速结构：
 *  - 均匀空间网格（分块）把候选按坐标散列，拾取时只访问指尖附近若干块；
 *  - 3D 另建 PickBVH 三角形树，用于逐候选的遮挡/背面射线验证；
 *  - 特征总量超过 MAX_FEATURES 时按块做 LOD 抽样，保证大模型仍能在帧预算内响应。
 *
 * 纯 Java（仅引用同包解析器的数据类），可在桌面 JVM 上回归测试。
 */
public final class PickIndex {

    /**
     * 单个空间块内保留的特征上限（v1.11.0）。
     *
     * <p>旧版用「全局 30000」整表抽稀：装配体图纸一超限，全图所有块都被砍，
     * 连稀疏区域的候选也会掉。拾取的耗时其实只取决于<b>指尖附近几块</b>里的特征数，
     * 与全局总量无关，因此改为按块限流：每块最多留这么多，局部密度受控、
     * 全局总量可以放大一个数量级而不影响响应。
     */
    public static final int CELL_LIMIT_2D = 96;
    public static final int CELL_LIMIT_3D = 72;
    /** 全局硬上限（内存保护）：正常图纸远达不到，仅防病态文件把堆撑爆。 */
    public static final int HARD_MAX = 240000;
    /** 兼容旧名：超过该值不再整表抽稀，只做分块限流（v1.11.0 起）。 */
    public static final int MAX_FEATURES = HARD_MAX;
    /** 单个块内实际生效的上限（按 2D/3D 区分）。 */
    public final int cellLimit;

    public final boolean is3D;
    public final ArrayList<PickFeature> features = new ArrayList<>();
    /** 3D 遮挡剔除用三角形 BVH；2D 为 null。 */
    public final PickBVH bvh;
    /** 2D 填充多边形（图纸坐标），用于「内部特征」遮挡剔除。 */
    public final ArrayList<float[]> fillPolys = new ArrayList<>();
    /** 去重容差（图纸/模型单位）。 */
    public final float eps;
    /** 模型包围球半径（3D），用于深度容差；2D 为图幅对角线一半。 */
    public final float radius;

    private final float minX, minY, minZ;
    private final float cellSize;
    private final HashMap<Long, int[]> cells = new HashMap<>();
    private int[] stamp;
    private int stampGen = 1;
    /** LOD 阶段丢弃的候选数（观测用）。 */
    public int lodDropped = 0;

    private PickIndex(boolean is3D, float[] positions, float eps, float minX, float minY, float minZ,
                      float extent, float radius) {
        this(is3D, positions, eps, minX, minY, minZ, extent, radius,
                is3D ? CELL_LIMIT_3D : CELL_LIMIT_2D);
    }

    private PickIndex(boolean is3D, float[] positions, float eps, float minX, float minY, float minZ,
                      float extent, float radius, int cellLimit) {
        this.is3D = is3D;
        this.eps = eps;
        this.minX = minX; this.minY = minY; this.minZ = minZ;
        this.radius = radius;
        this.bvh = is3D ? new PickBVH(positions) : null;
        this.cellSize = Math.max(Math.max(extent / (is3D ? 12f : 24f), eps * 8f), 1e-6f);
        this.cellLimit = Math.max(8, cellLimit);
    }

    // ================================================================
    // 2D：从 DXF/SVG/HPGL/G-code 解析结果构建
    // ================================================================
    public static PickIndex build2D(DxfParser.Result r) {
        // 用鲁棒 fit 包围盒：避免 1e20 哨兵 / 远处废点把 eps 撑大，导致主图短线段被误判为退化线丢弃
        float minX = r.fMinX(), minY = r.fMinY(), maxX = r.fMaxX(), maxY = r.fMaxY();
        float span = Math.max(maxX - minX, maxY - minY);
        if (!(span > 0) || !Float.isFinite(span)) span = 100f;
        float eps = Math.max(span * 2e-4f, 1e-6f);
        float extent = Math.max(span, eps);
        float rad = (float) (Math.hypot(maxX - minX, maxY - minY) / 2.0);
        PickIndex idx = new PickIndex(false, null, eps, minX, minY, 0f, extent, Math.max(rad, eps));

        // 1) 拆线段
        ArrayList<float[]> segs = new ArrayList<>();   // {x1,y1,x2,y2, entityIndex}
        for (int ei = 0; ei < r.entities.size(); ei++) {
            DxfParser.Entity e = r.entities.get(ei);
            if (e.isText) continue;
            if (e.isPoint) {
                if (!badCoord(e.px) && !badCoord(e.py))
                    idx.addUnique(e.px, e.py, 0f, PickFeature.VERTEX, ei, 0, 0, 0);
                continue;
            }
            // 跳过含 NaN/Inf/1e20 哨兵的实体，避免污染特征索引
            if (e.pts == null || e.pts.length < 4 || badPts(e.pts)) continue;
            int n = e.pts.length / 2;
            for (int k = 0; k + 1 < n; k++) {
                idx.addEdge(segs, e.pts[k * 2], e.pts[k * 2 + 1],
                        e.pts[k * 2 + 2], e.pts[k * 2 + 3], ei);
            }
            if (e.closed && n >= 3) {
                idx.addEdge(segs, e.pts[(n - 1) * 2], e.pts[(n - 1) * 2 + 1],
                        e.pts[0], e.pts[1], ei);
            }
            // 圆心
            if (e.type != null) {
                float[] c = circleCenter(e);
                if (c != null) idx.addUnique(c[0], c[1], 0f, PickFeature.CENTER, ei, 0, 0, 0);
            }
            // 填充面中心 + 遮挡多边形
            if (e.isFilled && n >= 3) {
                idx.fillPolys.add(e.pts);
                float[] g = polygonCentroid(e.pts);
                idx.addUnique(g[0], g[1], 0f, PickFeature.FACE_CENTER, ei, 0, 0, 0);
            }
        }

        // 2) 顶点 / 边中点
        for (int i = 0; i < segs.size(); i++) {
            float[] s = segs.get(i);
            idx.addUnique(s[0], s[1], 0f, PickFeature.VERTEX, (int) s[4], 0, 0, 0);
            idx.addUnique(s[2], s[3], 0f, PickFeature.VERTEX, (int) s[4], 0, 0, 0);
            float len = (float) Math.hypot(s[2] - s[0], s[3] - s[1]);
            if (len > eps * 4f) {
                idx.addUnique((s[0] + s[2]) / 2f, (s[1] + s[3]) / 2f, 0f,
                        PickFeature.MIDPOINT, (int) s[4], 0, 0, 0);
            }
        }

        // 3) 线段交点（分块加速，避免 O(n²) 全表扫描）
        idx.buildIntersections(segs);
        idx.finish();
        return idx;
    }

    /** CAD 转换产物常见的「无穷」哨兵：1e20 / NaN / Inf。 */
    private static boolean badCoord(float v) {
        return Float.isNaN(v) || Float.isInfinite(v) || Math.abs(v) >= 1e18f;
    }

    private static boolean badPts(float[] pts) {
        for (int i = 0; i < pts.length; i++) {
            if (badCoord(pts[i])) return true;
        }
        return false;
    }

    private void addEdge(ArrayList<float[]> segs, float x1, float y1, float x2, float y2, int ei) {
        if (badCoord(x1) || badCoord(y1) || badCoord(x2) || badCoord(y2)) return;
        if (Math.hypot(x2 - x1, y2 - y1) < eps * 2f) return; // 退化线段
        if (segs.size() >= 120000) return;                    // 上限保护
        segs.add(new float[]{x1, y1, x2, y2, ei});
    }

    /** 用线段包围盒覆盖的格子做邻接，仅对邻近线段对求交。 */
    private void buildIntersections(ArrayList<float[]> segs) {
        int n = segs.size();
        if (n < 2) return;
        float grid = Math.max(cellSize, eps * 4f);
        HashMap<Long, ArrayList<Integer>> bins = new HashMap<>();
        for (int i = 0; i < n; i++) {
            float[] s = segs.get(i);
            int x0 = cellOf(Math.min(s[0], s[2]), minX, grid);
            int x1 = cellOf(Math.max(s[0], s[2]), minX, grid);
            int y0 = cellOf(Math.min(s[1], s[3]), minY, grid);
            int y1 = cellOf(Math.max(s[1], s[3]), minY, grid);
            // 长线段最多登记 64 格，避免单个实体撑爆索引
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) > 64) {
                x1 = x0; y1 = y0;
            }
            for (int cx = x0; cx <= x1; cx++) {
                for (int cy = y0; cy <= y1; cy++) {
                    Long key = packKey(cx, cy, 0);
                    ArrayList<Integer> list = bins.get(key);
                    if (list == null) { list = new ArrayList<>(); bins.put(key, list); }
                    list.add(Integer.valueOf(i));
                }
            }
        }
        HashSet<Long> pairSeen = new HashSet<>();
        int cap = 20000;
        for (int i = 0; i < n && features.size() < cap; i++) {
            float[] s = segs.get(i);
            int x0 = cellOf(Math.min(s[0], s[2]), minX, grid);
            int x1 = cellOf(Math.max(s[0], s[2]), minX, grid);
            int y0 = cellOf(Math.min(s[1], s[3]), minY, grid);
            int y1 = cellOf(Math.max(s[1], s[3]), minY, grid);
            if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) > 64) { x1 = x0; y1 = y0; }
            for (int cx = x0; cx <= x1; cx++) {
                for (int cy = y0; cy <= y1; cy++) {
                    ArrayList<Integer> list = bins.get(packKey(cx, cy, 0));
                    if (list == null) continue;
                    for (int k = 0; k < list.size(); k++) {
                        int j = list.get(k).intValue();
                        if (j <= i) continue;
                        long pk = ((long) i << 32) | (j & 0xFFFFFFFFL);
                        if (!pairSeen.add(Long.valueOf(pk))) continue;
                        float[] p = segIntersect(s, segs.get(j));
                        if (p == null) continue;
                        addUnique(p[0], p[1], 0f, PickFeature.INTERSECTION, (int) s[4], 0, 0, 0);
                        if (features.size() >= cap) return;
                    }
                }
            }
        }
    }

    /** 线段求交（参数式），排除平行、端点重合（那属于顶点）。 */
    private static float[] segIntersect(float[] a, float[] b) {
        float rx = a[2] - a[0], ry = a[3] - a[1];
        float sx = b[2] - b[0], sy = b[3] - b[1];
        float den = rx * sy - ry * sx;
        if (Math.abs(den) < 1e-12f) return null;
        float qx = b[0] - a[0], qy = b[1] - a[1];
        float t = (qx * sy - qy * sx) / den;
        float u = (qx * ry - qy * rx) / den;
        float e = 1e-4f;
        if (t <= e || t >= 1f - e || u <= e || u >= 1f - e) return null;
        return new float[]{a[0] + t * rx, a[1] + t * ry};
    }

    /** 圆/圆弧/椭圆中心：整圆用包围盒中心，圆弧用首中末三点定圆。 */
    private static float[] circleCenter(DxfParser.Entity e) {
        String t = e.type;
        if (t == null || e.pts == null || e.pts.length < 6) return null;
        boolean arc = t.equals("ARC");
        if (!arc && !t.equals("CIRCLE") && !t.equals("ELLIPSE")) return null;
        int n = e.pts.length / 2;
        float minx = Float.MAX_VALUE, miny = Float.MAX_VALUE;
        float maxx = -Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            float x = e.pts[i * 2], y = e.pts[i * 2 + 1];
            if (x < minx) minx = x; if (x > maxx) maxx = x;
            if (y < miny) miny = y; if (y > maxy) maxy = y;
        }
        if (maxx - minx < 1e-9f || maxy - miny < 1e-9f) return null;
        if (arc && n >= 3) {
            int m = n / 2;
            float ax = e.pts[0], ay = e.pts[1];
            float bx = e.pts[m * 2], by = e.pts[m * 2 + 1];
            float cx = e.pts[(n - 1) * 2], cy = e.pts[(n - 1) * 2 + 1];
            float d = 2f * (ax * (by - cy) + bx * (cy - ay) + cx * (ay - by));
            if (Math.abs(d) > 1e-9f) {
                float a2 = ax * ax + ay * ay, b2 = bx * bx + by * by, c2 = cx * cx + cy * cy;
                float ux = (a2 * (by - cy) + b2 * (cy - ay) + c2 * (ay - by)) / d;
                float uy = (a2 * (cx - bx) + b2 * (ax - cx) + c2 * (bx - ax)) / d;
                return new float[]{ux, uy};
            }
        }
        return new float[]{(minx + maxx) / 2f, (miny + maxy) / 2f};
    }

    private static float[] polygonCentroid(float[] pts) {
        int n = pts.length / 2;
        double a = 0, cx = 0, cy = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double x0 = pts[i * 2], y0 = pts[i * 2 + 1];
            double x1 = pts[j * 2], y1 = pts[j * 2 + 1];
            double cr = x0 * y1 - x1 * y0;
            a += cr; cx += (x0 + x1) * cr; cy += (y0 + y1) * cr;
        }
        if (Math.abs(a) < 1e-12) {
            double sx = 0, sy = 0;
            for (int i = 0; i < n; i++) { sx += pts[i * 2]; sy += pts[i * 2 + 1]; }
            return new float[]{(float) (sx / n), (float) (sy / n)};
        }
        return new float[]{(float) (cx / (3 * a)), (float) (cy / (3 * a))};
    }

    // ================================================================
    // 3D：从三角网格构建
    // ================================================================
    public static PickIndex build3D(float[] positions) {
        return build3D(positions, CELL_LIMIT_3D);
    }

    /**
     * v1.11.0：只建三角形 BVH、不建特征表（省内存档用）。
     *
     * <p>百万面模型光「顶点去重表 + 环形边 + 特征对象」就要几十 MB，但拾取仍需要
     * 「指尖射线打在模型哪一点」这个回退取点。只建 BVH 时内存约为完整索引的 1/20，
     * 长按照样能取到表面点，只是不再吸附圆心 / 交点等特征。
     */
    public static PickIndex bvhOnly(float[] positions) {
        if (positions == null || positions.length < 9) return null;
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < positions.length; i += 3) {
            for (int a = 0; a < 3; a++) {
                float v = positions[i + a];
                if (v < lo[a]) lo[a] = v;
                if (v > hi[a]) hi[a] = v;
            }
        }
        float extent = Math.max(Math.max(hi[0] - lo[0], hi[1] - lo[1]), hi[2] - lo[2]);
        if (!(extent > 0)) extent = 1f;
        float rad = (float) (Math.sqrt(sq(hi[0] - lo[0]) + sq(hi[1] - lo[1]) + sq(hi[2] - lo[2])) / 2f);
        float eps = Math.max(extent * 2e-5f, 1e-7f);
        return new PickIndex(true, positions, eps, lo[0], lo[1], lo[2], extent,
                Math.max(rad, eps), 8);
    }

    /** v1.11.0：可指定块内特征上限（省内存档用更小的值）。 */
    public static PickIndex build3D(float[] positions, int cellLimit) {
        if (positions == null || positions.length < 9) {
            return new PickIndex(true, new float[0], 1e-6f, 0, 0, 0, 1f, 1f, cellLimit);
        }
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < positions.length; i += 3) {
            for (int a = 0; a < 3; a++) {
                float v = positions[i + a];
                if (v < lo[a]) lo[a] = v;
                if (v > hi[a]) hi[a] = v;
            }
        }
        float extent = Math.max(Math.max(hi[0] - lo[0], hi[1] - lo[1]), hi[2] - lo[2]);
        if (!(extent > 0)) extent = 1f;
        float rad = (float) (Math.sqrt(sq(hi[0] - lo[0]) + sq(hi[1] - lo[1]) + sq(hi[2] - lo[2])) / 2f);
        float eps = Math.max(extent * 2e-5f, 1e-7f);
        PickIndex idx = new PickIndex(true, positions, eps, lo[0], lo[1], lo[2], extent,
                Math.max(rad, eps), cellLimit);

        int nt = positions.length / 9;
        HashMap<Long, Integer> vmap = new HashMap<>();
        ArrayList<float[]> vlist = new ArrayList<>();
        int[] vi = new int[nt * 3];
        for (int t = 0; t < nt; t++) {
            int o = t * 9;
            for (int v = 0; v < 3; v++) {
                vi[t * 3 + v] = idx.vertexId(vmap, vlist,
                        positions[o + v * 3], positions[o + v * 3 + 1], positions[o + v * 3 + 2]);
            }
        }

        // 面中心 + 面法线（法线数组供锐边判断复用）
        float[][] faceN = new float[nt][];
        for (int t = 0; t < nt; t++) {
            int o = t * 9;
            float[] n = triNormal(positions, o);
            faceN[t] = n;
            idx.addUnique((positions[o] + positions[o + 3] + positions[o + 6]) / 3f,
                    (positions[o + 1] + positions[o + 4] + positions[o + 7]) / 3f,
                    (positions[o + 2] + positions[o + 5] + positions[o + 8]) / 3f,
                    PickFeature.FACE_CENTER, t, n[0], n[1], n[2]);
        }

        // 边表：统计引用次数并记录两侧面法线
        HashMap<Long, Edge> edges = new HashMap<>();
        for (int t = 0; t < nt; t++) {
            float[] n = faceN[t];
            for (int k = 0; k < 3; k++) {
                int a = vi[t * 3 + k], b = vi[t * 3 + (k + 1) % 3];
                if (a == b) continue;
                long key = edgeKey(a, b);
                Edge e = edges.get(Long.valueOf(key));
                if (e == null) { e = new Edge(); e.a = a; e.b = b; edges.put(Long.valueOf(key), e); }
                if (e.count == 0) e.n1 = n;
                else if (e.count == 1) e.n2 = n;
                e.count++;
            }
        }
        for (Map.Entry<Long, Edge> en : edges.entrySet()) {
            Edge e = en.getValue();
            float[] a = vlist.get(e.a), b = vlist.get(e.b);
            float len = (float) Math.sqrt(sq(b[0] - a[0]) + sq(b[1] - a[1]) + sq(b[2] - a[2]));
            if (len <= eps * 4f) continue;
            float mx = (a[0] + b[0]) / 2f, my = (a[1] + b[1]) / 2f, mz = (a[2] + b[2]) / 2f;
            idx.addUnique(mx, my, mz, PickFeature.MIDPOINT, e.a, 0, 0, 0);

            // 锐边（相邻面夹角 > 35°）或边界轮廓边：其中点作为「棱线交点」候选。
            // 与 MIDPOINT 同位置并存，由评分权重保证交点优先于边中点。
            boolean sharp;
            if (e.count == 1) sharp = true;
            else if (e.n1 != null && e.n2 != null) {
                float dp = e.n1[0] * e.n2[0] + e.n1[1] * e.n2[1] + e.n1[2] * e.n2[2];
                sharp = dp < 0.82f; // cos(35°)
            } else sharp = false;
            if (sharp) idx.addUnique(mx, my, mz, PickFeature.INTERSECTION, e.a, 0, 0, 0);
        }

        // 边界环 -> 棱角交点 / 圆孔圆心
        HashMap<Integer, ArrayList<Integer>> adj = new HashMap<>();
        for (Map.Entry<Long, Edge> en : edges.entrySet()) {
            Edge e = en.getValue();
            if (e.count != 1) continue;
            link(adj, e.a, e.b);
            link(adj, e.b, e.a);
        }
        HashSet<Integer> corners = new HashSet<>();
        HashSet<Integer> visited = new HashSet<>();
        for (Map.Entry<Long, Edge> en : edges.entrySet()) {
            Edge e = en.getValue();
            if (e.count != 1 || visited.contains(Integer.valueOf(e.a))) continue;
            ArrayList<Integer> loop = traceLoop(adj, visited, e.a);
            if (loop.size() < 3) continue;
            markCorners(idx, vlist, loop, corners, adj);
            float[] center = fitCircleCenter(vlist, loop, eps);
            if (center != null) {
                float[] n = loopNormal(vlist, loop);
                idx.addUnique(center[0], center[1], center[2], PickFeature.CENTER,
                        loop.get(0).intValue(), n[0], n[1], n[2]);
            }
        }

        // 顶点：全部登记为 VERTEX（最高优先级）
        for (int i = 0; i < vlist.size(); i++) {
            float[] v = vlist.get(i);
            idx.addUnique(v[0], v[1], v[2], PickFeature.VERTEX, i, 0, 0, 0);
        }
        // 棱角拐点额外并列一个 INTERSECTION 候选：位置可与顶点重合，
        // 由评分权重保证同距离时顶点胜出，同时放大镜里仍能显示交点标记。
        for (Integer cid : corners) {
            float[] v = vlist.get(cid.intValue());
            idx.addUnique(v[0], v[1], v[2], PickFeature.INTERSECTION, cid.intValue(), 0, 0, 0);
        }

        idx.finish();
        return idx;
    }

    private static void link(HashMap<Integer, ArrayList<Integer>> adj, int a, int b) {
        ArrayList<Integer> l = adj.get(Integer.valueOf(a));
        if (l == null) { l = new ArrayList<>(); adj.put(Integer.valueOf(a), l); }
        if (!l.contains(Integer.valueOf(b))) l.add(Integer.valueOf(b));
    }

    /** 沿边界边邻接表走出一个环（开放边界也能返回链）。 */
    private static ArrayList<Integer> traceLoop(HashMap<Integer, ArrayList<Integer>> adj,
                                                HashSet<Integer> visited, int seed) {
        ArrayList<Integer> loop = new ArrayList<>();
        int cur = seed, prev = -1;
        int guard = 0;
        while (cur >= 0 && !visited.contains(Integer.valueOf(cur)) && guard++ < 100000) {
            visited.add(Integer.valueOf(cur));
            loop.add(Integer.valueOf(cur));
            ArrayList<Integer> nb = adj.get(Integer.valueOf(cur));
            if (nb == null || nb.isEmpty()) break;
            int next = -1;
            for (int i = 0; i < nb.size(); i++) {
                int c = nb.get(i).intValue();
                if (c != prev && !visited.contains(Integer.valueOf(c))) { next = c; break; }
            }
            if (next < 0) {
                // 回到起点形成闭环
                for (int i = 0; i < nb.size(); i++) {
                    int c = nb.get(i).intValue();
                    if (c == seed && c != prev) { next = c; break; }
                }
            }
            prev = cur;
            cur = next;
        }
        return loop;
    }

    /** 环上相邻边转角大于 30° 的顶点视为棱角交汇点（工程上的「交点」）。 */
    private static void markCorners(PickIndex idx, ArrayList<float[]> vlist,
                                    ArrayList<Integer> loop, HashSet<Integer> corners,
                                    HashMap<Integer, ArrayList<Integer>> adj) {
        int n = loop.size();
        // traceLoop 遇到已访问顶点即停止，闭环表现为「末顶点与首顶点在邻接表中相连」
        ArrayList<Integer> lastNb = adj.get(loop.get(n - 1));
        boolean closed = n >= 3 && lastNb != null && lastNb.contains(loop.get(0));
        for (int i = 0; i < n; i++) {
            if (!closed && (i == 0 || i == n - 1)) continue;
            int ip = (i - 1 + n) % n, in = (i + 1) % n;
            float[] va = vlist.get(loop.get(ip).intValue());
            float[] vb = vlist.get(loop.get(i).intValue());
            float[] vc = vlist.get(loop.get(in).intValue());
            float[] u = {va[0] - vb[0], va[1] - vb[1], va[2] - vb[2]};
            float[] w = {vc[0] - vb[0], vc[1] - vb[1], vc[2] - vb[2]};
            MeasureMath.normalize(u); MeasureMath.normalize(w);
            float dot = Math.max(-1f, Math.min(1f, u[0] * w[0] + u[1] * w[1] + u[2] * w[2]));
            if (dot < 0.866f) corners.add(loop.get(i)); // cos(30°)：转角 > 30°
        }
    }

    /** 边界环近似圆形（孔 / 圆柱端面）时拟合圆心。 */
    private static float[] fitCircleCenter(ArrayList<float[]> vlist, ArrayList<Integer> loop, float eps) {
        int n = loop.size();
        if (n < 8) return null;
        double cx = 0, cy = 0, cz = 0;
        for (int i = 0; i < n; i++) {
            float[] v = vlist.get(loop.get(i).intValue());
            cx += v[0]; cy += v[1]; cz += v[2];
        }
        cx /= n; cy /= n; cz /= n;
        double rmin = Double.MAX_VALUE, rmax = -Double.MAX_VALUE, rsum = 0;
        for (int i = 0; i < n; i++) {
            float[] v = vlist.get(loop.get(i).intValue());
            double r = Math.sqrt(sq(v[0] - cx) + sq(v[1] - cy) + sq(v[2] - cz));
            if (r < rmin) rmin = r;
            if (r > rmax) rmax = r;
            rsum += r;
        }
        double mean = rsum / n;
        if (mean < eps * 8 || (rmax - rmin) / mean > 0.25) return null;
        return new float[]{(float) cx, (float) cy, (float) cz};
    }

    /** Newell 法计算环平面法线。 */
    private static float[] loopNormal(ArrayList<float[]> vlist, ArrayList<Integer> loop) {
        double nx = 0, ny = 0, nz = 0;
        int n = loop.size();
        for (int i = 0; i < n; i++) {
            float[] a = vlist.get(loop.get(i).intValue());
            float[] b = vlist.get(loop.get((i + 1) % n).intValue());
            nx += (a[1] - b[1]) * (a[2] + b[2]);
            ny += (a[2] - b[2]) * (a[0] + b[0]);
            nz += (a[0] - b[0]) * (a[1] + b[1]);
        }
        float[] v = {(float) nx, (float) ny, (float) nz};
        MeasureMath.normalize(v);
        return v;
    }

    private static float[] triNormal(float[] p, int o) {
        float ax = p[o + 3] - p[o], ay = p[o + 4] - p[o + 1], az = p[o + 5] - p[o + 2];
        float bx = p[o + 6] - p[o], by = p[o + 7] - p[o + 1], bz = p[o + 8] - p[o + 2];
        float[] v = {ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx};
        MeasureMath.normalize(v);
        return v;
    }

    private static final class Edge { int a, b, count; float[] n1, n2; }

    private static long edgeKey(int a, int b) {
        int lo = Math.min(a, b), hi = Math.max(a, b);
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }

    private int vertexId(HashMap<Long, Integer> map, ArrayList<float[]> list,
                         float x, float y, float z) {
        long key = quantKey(x, y, z, eps);
        Integer id = map.get(Long.valueOf(key));
        if (id != null) return id.intValue();
        int nid = list.size();
        map.put(Long.valueOf(key), Integer.valueOf(nid));
        list.add(new float[]{x, y, z});
        return nid;
    }

    // ================================================================
    // 去重 / 分块 / LOD
    // ================================================================
    private final HashSet<Long> uniqueKeys = new HashSet<>();

    private void addUnique(float x, float y, float z, int type, int ref,
                           float nx, float ny, float nz) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
        long key = quantKey(x, y, z, eps);
        // 同一位置允许不同优先级类型共存时保留更高优先级：这里用「位置 + 类型」去重，
        // 让圆心/面中心即便与顶点重合也能作为独立候选被评估。
        long full = key * 31L + type;
        if (!uniqueKeys.add(Long.valueOf(full))) return;
        features.add(new PickFeature(x, y, z, type, ref, nx, ny, nz));
    }

    /**
     * 块内抽样：先按类型优先级占 60% 名额，其余名额在剩余特征里按间隔均匀补齐，
     * 避免整块只剩顶点、或某一小片区域被抽干。
     */
    private void trimBucket(ArrayList<PickFeature> l, int limit) {
        int before = l.size();
        java.util.Collections.sort(l, new java.util.Comparator<PickFeature>() {
            @Override public int compare(PickFeature a, PickFeature b) {
                return a.type - b.type;
            }
        });
        int head = Math.max(1, (int) (limit * 0.6f));
        ArrayList<PickFeature> kept = new ArrayList<>(limit);
        for (int i = 0; i < head && i < l.size(); i++) kept.add(l.get(i));
        int rest = l.size() - head;
        int need = limit - kept.size();
        if (rest > 0 && need > 0) {
            double step = rest / (double) need;
            for (int i = 0; i < need; i++) {
                int idx = head + (int) (i * step);
                if (idx >= l.size()) break;
                kept.add(l.get(idx));
            }
        }
        l.clear();
        l.addAll(kept);
        lodDropped += before - l.size();
    }

    /**
     * 建立空间分块，并按「每块上限」做局部抽样（v1.11.0 起不再整表砍到 30000）。
     *
     * <p>旧行为：全局特征数超 30000 时，按块平均分配名额整表重采样，
     * 稀疏区域的候选也跟着被砍。新行为：每块最多 {@link #cellLimit} 个，
     * 块内优先保留高优先级类型（圆心/交点/顶点），余下名额均匀抽样保证空间覆盖。
     * 这样局部密度恒定（拾取耗时可控），图纸再密也不会丢整片区域的吸附点。
     */
    private void finish() {
        HashMap<Long, ArrayList<PickFeature>> buckets = new HashMap<>();
        for (int i = 0; i < features.size(); i++) {
            PickFeature f = features.get(i);
            Long k = Long.valueOf(packKey(cellOf(f.x, minX, cellSize),
                    cellOf(f.y, minY, cellSize), cellOf(f.z, minZ, cellSize)));
            ArrayList<PickFeature> l = buckets.get(k);
            if (l == null) { l = new ArrayList<>(); buckets.put(k, l); }
            l.add(f);
        }

        boolean trimmed = false;
        for (ArrayList<PickFeature> l : buckets.values()) {
            if (l.size() <= cellLimit) continue;
            trimBucket(l, cellLimit);
            trimmed = true;
        }
        if (trimmed) {
            features.clear();
            for (ArrayList<PickFeature> l : buckets.values()) features.addAll(l);
        }

        // 病态文件兜底：整体仍超硬上限时按间隔均匀抽稀（正常图纸不会触发）
        if (features.size() > HARD_MAX) {
            int keep = HARD_MAX;
            ArrayList<PickFeature> kept = new ArrayList<>(keep);
            double step = features.size() / (double) keep;
            for (int i = 0; i < keep; i++) {
                int idx = (int) (i * step);
                if (idx >= features.size()) break;
                kept.add(features.get(idx));
            }
            lodDropped += features.size() - kept.size();
            features.clear();
            features.addAll(kept);
        }

        HashMap<Long, ArrayList<Integer>> build = new HashMap<>();
        for (int i = 0; i < features.size(); i++) {
            PickFeature f = features.get(i);
            Long k = Long.valueOf(packKey(cellOf(f.x, minX, cellSize),
                    cellOf(f.y, minY, cellSize), cellOf(f.z, minZ, cellSize)));
            ArrayList<Integer> l = build.get(k);
            if (l == null) { l = new ArrayList<>(); build.put(k, l); }
            l.add(Integer.valueOf(i));
        }
        for (Map.Entry<Long, ArrayList<Integer>> en : build.entrySet()) {
            ArrayList<Integer> l = en.getValue();
            int[] a = new int[l.size()];
            for (int i = 0; i < a.length; i++) a[i] = l.get(i).intValue();
            cells.put(en.getKey(), a);
        }
        stamp = new int[Math.max(1, features.size())];
    }

    /** 查询以 (x,y,z) 为中心、半径 radius 的球内候选特征索引（去重）。 */
    public int[] query(float x, float y, float z, float radius) {
        if (features.isEmpty()) return new int[0];
        int gen = ++stampGen;
        int x0 = cellOf(x - radius, minX, cellSize), x1 = cellOf(x + radius, minX, cellSize);
        int y0 = cellOf(y - radius, minY, cellSize), y1 = cellOf(y + radius, minY, cellSize);
        int z0 = is3D ? cellOf(z - radius, minZ, cellSize) : 0;
        int z1 = is3D ? cellOf(z + radius, minZ, cellSize) : 0;
        // 保护：半径过大时退化为全量扫描，避免遍历海量格子
        long cellsToVisit = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
        ArrayList<Integer> out = new ArrayList<>();
        if (cellsToVisit > 4096) {
            for (int i = 0; i < features.size(); i++) out.add(Integer.valueOf(i));
        } else {
            for (int cx = x0; cx <= x1; cx++)
                for (int cy = y0; cy <= y1; cy++)
                    for (int cz = z0; cz <= z1; cz++) {
                        int[] a = cells.get(Long.valueOf(packKey(cx, cy, cz)));
                        if (a == null) continue;
                        for (int i = 0; i < a.length; i++) {
                            int id = a[i];
                            if (stamp[id] == gen) continue;
                            stamp[id] = gen;
                            out.add(Integer.valueOf(id));
                        }
                    }
        }
        int[] res = new int[out.size()];
        for (int i = 0; i < res.length; i++) res[i] = out.get(i).intValue();
        return res;
    }

    /** 2D 遮挡：点是否落在任一填充多边形内部（且不在边界上）。 */
    public boolean insideFill(float x, float y) {
        for (int i = 0; i < fillPolys.size(); i++) {
            float[] poly = fillPolys.get(i);
            if (pointInPolygon(x, y, poly) && !onBoundary(x, y, poly, eps * 3f)) return true;
        }
        return false;
    }

    private static boolean pointInPolygon(float x, float y, float[] poly) {
        int n = poly.length / 2;
        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            float xi = poly[i * 2], yi = poly[i * 2 + 1];
            float xj = poly[j * 2], yj = poly[j * 2 + 1];
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside;
        }
        return inside;
    }

    private static boolean onBoundary(float x, float y, float[] poly, float tol) {
        int n = poly.length / 2;
        float t2 = tol * tol;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            float ax = poly[i * 2], ay = poly[i * 2 + 1];
            float bx = poly[j * 2], by = poly[j * 2 + 1];
            float dx = bx - ax, dy = by - ay;
            float len2 = dx * dx + dy * dy;
            float t = len2 > 0 ? ((x - ax) * dx + (y - ay) * dy) / len2 : 0f;
            t = Math.max(0f, Math.min(1f, t));
            float px = ax + t * dx - x, py = ay + t * dy - y;
            if (px * px + py * py < t2) return true;
        }
        return false;
    }

    private static int cellOf(float v, float origin, float size) {
        return (int) Math.floor((v - origin) / size);
    }

    /** 3 轴各 20 位的空间块键，碰撞概率极低。 */
    private static long packKey(int cx, int cy, int cz) {
        return ((long) (cx & 0xFFFFF) << 40) | ((long) (cy & 0xFFFFF) << 20) | (cz & 0xFFFFFL);
    }

    private static long quantKey(float x, float y, float z, float eps) {
        long qx = Math.round(x / eps), qy = Math.round(y / eps), qz = Math.round(z / eps);
        long h = qx;
        h = h * 1000003L + qy;
        h = h * 1000003L + qz;
        return h;
    }

    private static float sq(double v) { return (float) (v * v); }

    /** 单块内最大特征数（观测用：验证按块限流是否生效）。 */
    public int maxCellSize() {
        int mx = 0;
        for (int[] a : cells.values()) if (a.length > mx) mx = a.length;
        return mx;
    }

    public int size() { return features.size(); }

    public int chunkCount() { return cells.size(); }
}
