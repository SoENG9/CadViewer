package com.workbuddy.cadviewer;

import java.util.HashMap;

/**
 * 网格后处理：平滑法线重建 + 特征边提取。
 *
 * <p>STL / 3MF 这类三角网格是「逐面法线」——同一个圆柱面上被拆成几十个平面片，
 * 每个片一条法线，手机上看着就是一格一格的色带（表面不光滑）。这里按顶点位置
 * 把重复顶点焊起来，再把夹角小的相邻面法线平均，圆柱面就恢复成连续的渐变；
 * 夹角大的地方（台阶、端面、棱边）保持原法线，硬边不会被抹掉。
 *
 * <p>特征边是给「边描」用的：相邻两面夹角超过阈值（或只有单面 = 边界边）的边，
 * 在深色背景上描一条浅色线、浅色背景上描一条深色线，零件轮廓一眼能看清。
 * 全部是纯 Java，不依赖 Android，桌面 JVM 可直接回归。
 */
public final class MeshEnhance {

    private MeshEnhance() {}

    /** 三角形超过这个数就不做后处理，避免低端机内存/耗时爆掉。 */
    public static final int MAX_TRI = 160000;

    // ============================================================
    // 平滑法线
    // ============================================================

    /**
     * 重建顶点法线（长度与 pos 相同）。
     *
     * @param pos        三角形顶点串（每 9 个 float 一个三角形）
     * @param nor        原始逐顶点法线（STL 里就是面法线）
     * @param smoothDeg  夹角小于它的相邻面法线会被平均；建议 35°
     * @return 平滑后的法线；网格太大或退化时返回原法线
     */
    public static float[] smoothNormals(float[] pos, float[] nor, float smoothDeg) {
        if (pos == null || nor == null || nor.length < pos.length) return nor;
        int tri = pos.length / 9;
        if (tri <= 0 || tri > MAX_TRI) return nor;
        float tol = weldTol(pos);
        if (tol <= 0) return nor;

        int nv = pos.length / 3;
        int[] vid = new int[nv];
        int uniq = weld(pos, tol, vid);
        if (uniq <= 0 || uniq >= nv) return nor;      // 没有重复顶点，说明本来就不是非索引网格

        // ---- 每个面的几何法线与面积（比 STL 存的法线更可靠）----
        float[] fn = new float[tri * 3];
        float[] fa = new float[tri];
        for (int t = 0; t < tri; t++) {
            int o = t * 9;
            float ax = pos[o + 3] - pos[o], ay = pos[o + 4] - pos[o + 1], az = pos[o + 5] - pos[o + 2];
            float bx = pos[o + 6] - pos[o], by = pos[o + 7] - pos[o + 1], bz = pos[o + 8] - pos[o + 2];
            float cx = ay * bz - az * by, cy = az * bx - ax * bz, cz = ax * by - ay * bx;
            float l = (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
            fa[t] = l * 0.5f;
            if (l > 1e-12f) { fn[3 * t] = cx / l; fn[3 * t + 1] = cy / l; fn[3 * t + 2] = cz / l; }
            else { fn[3 * t] = 0; fn[3 * t + 1] = 0; fn[3 * t + 2] = 1; }
        }

        // ---- 焊点 → (面, 角) 邻接表（CSR 布局，避免逐顶点建 List）----
        int[] off = new int[uniq + 1];
        for (int i = 0; i < nv; i++) off[vid[i] + 1]++;
        for (int i = 0; i < uniq; i++) off[i + 1] += off[i];
        int[] adjFace = new int[nv];
        int[] adjCorner = new int[nv];
        int[] cur = new int[uniq];
        System.arraycopy(off, 0, cur, 0, uniq);
        for (int t = 0; t < tri; t++) {
            for (int k = 0; k < 3; k++) {
                int v = vid[t * 3 + k];
                int p = cur[v]++;
                adjFace[p] = t;
                adjCorner[p] = k;
            }
        }

        // ---- 关键：每个焊点把相邻面按法线相似度「分簇」再平均 ----
        // 不能把一个焊点上所有面的法线直接平均：孔口那圈焊点同时挨着端面（法线朝上）
        // 和孔壁（法线径向），平均出来一条斜法线。端面三角形面积又大，平均结果
        // 偏向端面，只歪 10° 左右，过不了 35° 硬边检查却被端面采纳——沿孔口
        // 扇形三角剖分插值出去，就是截图里那种从每个孔辐射出来的放射条纹。
        // 分簇后端面归端面、孔壁归孔壁，曲面内部照常平滑，硬边两侧互不掺和。
        float cosTh = (float) Math.cos(Math.toRadians(smoothDeg));
        float[] out = new float[pos.length];
        float[] gsum = new float[nv * 3];          // 簇的法线累加和（所有焊点共享，总数 ≤ nv）
        int[] guse = new int[nv];                  // 每个簇被几个面使用
        int[] assign = new int[Math.max(nv / 3, 8)];  // 当前焊点里每个邻面分到的簇号，按需扩容
        for (int v = 0; v < uniq; v++) {
            int s = off[v], e = off[v + 1];
            if (assign.length < e - s) assign = new int[e - s];
            int nG = 0;
            for (int p = s; p < e; p++) {
                int t = adjFace[p];
                float nx = fn[3 * t], ny = fn[3 * t + 1], nz = fn[3 * t + 2];
                int g = -1;
                for (int gi = 0; gi < nG; gi++) {
                    float gx = gsum[3 * gi], gy = gsum[3 * gi + 1], gz = gsum[3 * gi + 2];
                    float gl = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
                    if (gl > 1e-12f && (gx * nx + gy * ny + gz * nz) / gl >= cosTh) { g = gi; break; }
                }
                if (g < 0) {                       // 开新簇
                    g = nG++;
                    gsum[3 * g] = 0; gsum[3 * g + 1] = 0; gsum[3 * g + 2] = 0;
                    guse[g] = 0;
                }
                float w = fa[t] > 1e-12f ? fa[t] : 1e-6f;
                gsum[3 * g] += nx * w; gsum[3 * g + 1] += ny * w; gsum[3 * g + 2] += nz * w;
                guse[g]++;
                assign[p - s] = g;
            }
            // 簇平均归一化后写回该焊点的每个角点
            for (int gi = 0; gi < nG; gi++) {
                float gx = gsum[3 * gi], gy = gsum[3 * gi + 1], gz = gsum[3 * gi + 2];
                float gl = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
                if (gl > 1e-12f) { gsum[3 * gi] = gx / gl; gsum[3 * gi + 1] = gy / gl; gsum[3 * gi + 2] = gz / gl; }
            }
            for (int p = s; p < e; p++) {
                int g = assign[p - s];
                int o = adjFace[p] * 9 + 3 * adjCorner[p];
                out[o] = gsum[3 * g];
                out[o + 1] = gsum[3 * g + 1];
                out[o + 2] = gsum[3 * g + 2];
            }
        }
        return out;
    }

    // ============================================================
    // 特征边
    // ============================================================

    /**
     * 提取特征边，返回 GL_LINES 用的顶点串（每 6 个 float 一条线段）。
     *
     * @param dihedralDeg 二面角阈值，超过它才算硬边；建议 25°
     * @return 线段顶点；网格太大时返回 null（不画边描）
     */
    public static float[] featureEdges(float[] pos, float[] nor, float dihedralDeg) {
        if (pos == null || pos.length < 9) return null;
        int tri = pos.length / 9;
        if (tri > MAX_TRI) return null;
        float tol = weldTol(pos);
        if (tol <= 0) return null;
        int nv = pos.length / 3;
        int[] vid = new int[nv];
        int uniq = weld(pos, tol, vid);
        if (uniq <= 0) return null;

        float cosTh = (float) Math.cos(Math.toRadians(dihedralDeg));
        // 边 → 首个三角形的编号；第二次遇到时判定并移除
        HashMap<Long, Integer> first = new HashMap<>(Math.min(tri * 2, 600000));
        float[] buf = new float[Math.min(tri * 6, 1500000)];   // 上限 25 万条线段
        int k = 0;

        for (int t = 0; t < tri; t++) {
            for (int e = 0; e < 3; e++) {
                int a = vid[t * 3 + e];
                int b = vid[t * 3 + (e + 1) % 3];
                if (a == b) continue;
                int lo = Math.min(a, b), hi = Math.max(a, b);
                long key = ((long) lo << 32) | (hi & 0xFFFFFFFFL);
                Integer prev = first.get(key);
                if (prev == null) {
                    first.put(key, t);
                    continue;
                }
                first.remove(key);
                if (!hardEdge(nor, prev, t, cosTh)) continue;
                if (k + 6 > buf.length) continue;
                int p = prev * 9;
                // 用「上一个面的顶点坐标」定位这条边：位置一致，只是取哪个三角形的副本无所谓
                k = putEdge(buf, k, p, t * 9, pos, a, b, vid);
            }
        }
        // 剩下的是边界边（只被一个三角形用到）：开口网格的轮廓也要画出来
        for (HashMap.Entry<Long, Integer> en : first.entrySet()) {
            int t = en.getValue();
            long key = en.getKey();
            int a = (int) (key >>> 32), b = (int) (key & 0xFFFFFFFFL);
            if (k + 6 > buf.length) break;
            k = putEdge(buf, k, t * 9, -1, pos, a, b, vid);
        }
        if (k == 0) return null;
        float[] out = new float[k];
        System.arraycopy(buf, 0, out, 0, k);
        return out;
    }

    /** 从三角形 t 的三个顶点里找出与 (a,b) 对应的那条边，写进 buf。 */
    private static int putEdge(float[] buf, int k, int off, int off2,
                               float[] pos, int a, int b, int[] vid) {
        int ia = -1, ib = -1;
        int base = off / 3;
        for (int i = 0; i < 3; i++) {
            if (vid[base + i] == a) ia = base + i;
            if (vid[base + i] == b) ib = base + i;
        }
        if (ia < 0 || ib < 0) return k;
        buf[k] = pos[3 * ia]; buf[k + 1] = pos[3 * ia + 1]; buf[k + 2] = pos[3 * ia + 2];
        buf[k + 3] = pos[3 * ib]; buf[k + 4] = pos[3 * ib + 1]; buf[k + 5] = pos[3 * ib + 2];
        return k + 6;
    }

    /** 两个相邻面片的法线夹角是否超过阈值（背面朝向相反时按绝对值算）。 */
    private static boolean hardEdge(float[] nor, int t1, int t2, float cosTh) {
        int a = t1 * 9, b = t2 * 9;
        if (a + 2 >= nor.length || b + 2 >= nor.length) return true;
        double la = Math.sqrt(nor[a] * nor[a] + nor[a + 1] * nor[a + 1] + nor[a + 2] * nor[a + 2]);
        double lb = Math.sqrt(nor[b] * nor[b] + nor[b + 1] * nor[b + 1] + nor[b + 2] * nor[b + 2]);
        if (la < 1e-9 || lb < 1e-9) return true;
        double d = Math.abs((nor[a] * nor[b] + nor[a + 1] * nor[b + 1] + nor[a + 2] * nor[b + 2]) / (la * lb));
        return d < cosTh;
    }

    // ============================================================
    // 顶点焊接
    // ============================================================

    /** 相对焊接容差：坐标跨度的十万分之一，足以合并 STL 里完全重合的副本。 */
    private static float weldTol(float[] pos) {
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        for (int i = 0; i + 2 < pos.length; i += 3) {
            for (int k = 0; k < 3; k++) {
                float v = pos[i + k];
                if (v < min) min = v;
                if (v > max) max = v;
            }
        }
        float span = max - min;
        if (!(span > 0) || Float.isNaN(span) || Float.isInfinite(span)) return 0;
        return Math.max(span * 1e-5f, 1e-6f);
    }

    /**
     * 把位置相同的顶点映射到同一个 id。
     * 坐标量化到 21 位/轴（±104 万），超出范围说明模型尺度异常，直接放弃后处理。
     */
    private static int weld(float[] pos, float tol, int[] vid) {
        final int OFF = 1 << 20;
        final int LIM = (1 << 20) - 1;
        int nv = pos.length / 3;
        HashMap<Long, Integer> map = new HashMap<>(Math.max(16, nv / 2));
        int uniq = 0;
        int[] q = new int[3];
        for (int i = 0; i < nv; i++) {
            boolean ok = true;
            for (int k = 0; k < 3; k++) {
                int v = Math.round(pos[3 * i + k] / tol);
                if (v > LIM || v < -LIM) { ok = false; break; }
                q[k] = v + OFF;
            }
            if (!ok) return -1;
            long key = ((long) q[0] << 42) | ((long) q[1] << 21) | q[2];
            Integer id = map.get(key);
            if (id == null) {
                id = uniq++;
                map.put(key, id);
            }
            vid[i] = id;
        }
        return uniq;
    }
}
