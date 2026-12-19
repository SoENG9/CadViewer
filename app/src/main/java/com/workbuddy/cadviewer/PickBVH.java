package com.workbuddy.cadviewer;

/**
 * 三角形 BVH（Bounding Volume Hierarchy），用于加速射线求交与候选特征的遮挡剔除。
 *
 * 输入为三角化后的顶点数组（每 9 个 float 一个三角形，x/y/z 交替），坐标系必须与
 * PickIndex 中的特征坐标一致（模型局部坐标，已居中）。
 *
 * 结构：中位数分割 + 最长轴划分，叶子最多 8 个三角形；节点用扁平数组存储，避免大量对象。
 * 射线求交为双面 Möller–Trumbore（CAD 网格常有 REVERSED 绕序，不做背面剔除）。
 *
 * 纯 Java，无 Android 依赖。
 */
public final class PickBVH {

    private final float[] p;          // 原始三角形顶点
    private int[] tri;                // 重排后的三角形序号（p 偏移 = tri[i] * 9）
    private float[] bmin, bmax;       // 每节点 3 个 float：包围盒
    private int[] left, right;        // 内部节点子节点索引；叶子为 -1
    private int[] start, count;       // 叶子在 tri[] 中的区间
    private int nodes = 0;
    private final int leafSize;

    private float[] minAll = new float[3], maxAll = new float[3];

    public PickBVH(float[] positions) { this(positions, 8); }

    public PickBVH(float[] positions, int leafSize) {
        this.leafSize = Math.max(1, leafSize);
        if (positions == null || positions.length < 9) {
            this.p = new float[0];
            this.tri = new int[0];
            this.bmin = this.bmax = new float[0];
            this.left = this.right = this.start = this.count = new int[0];
            return;
        }
        this.p = positions;
        int n = positions.length / 9;
        tri = new int[n];
        for (int i = 0; i < n; i++) tri[i] = i;

        for (int a = 0; a < 3; a++) {
            minAll[a] = Float.MAX_VALUE;
            maxAll[a] = -Float.MAX_VALUE;
        }
        for (int t = 0; t < n; t++) {
            int o = t * 9;
            for (int v = 0; v < 3; v++) {
                for (int a = 0; a < 3; a++) {
                    float x = p[o + v * 3 + a];
                    if (x < minAll[a]) minAll[a] = x;
                    if (x > maxAll[a]) maxAll[a] = x;
                }
            }
        }

        // 完全二叉树节点上界：2 * ceil(n / leafSize) + 8
        int cap = 2 * (n / this.leafSize + 2) + 16;
        bmin = new float[cap * 3];
        bmax = new float[cap * 3];
        left = new int[cap];
        right = new int[cap];
        start = new int[cap];
        count = new int[cap];

        float[] centroid = new float[n * 3];
        for (int t = 0; t < n; t++) {
            int o = t * 9;
            centroid[t * 3]     = (p[o] + p[o + 3] + p[o + 6]) / 3f;
            centroid[t * 3 + 1] = (p[o + 1] + p[o + 4] + p[o + 7]) / 3f;
            centroid[t * 3 + 2] = (p[o + 2] + p[o + 5] + p[o + 8]) / 3f;
        }
        build(0, n, centroid);
    }

    public int triangleCount() { return p.length / 9; }

    public int nodeCount() { return nodes; }

    public float[] boundsMin() { return minAll; }

    public float[] boundsMax() { return maxAll; }

    private int newNode() {
        if (nodes * 3 + 3 > bmin.length) grow();
        return nodes++;
    }

    private void grow() {
        int cap = Math.max(16, bmin.length / 3 * 2);
        float[] nmin = new float[cap * 3], nmax = new float[cap * 3];
        int[] nl = new int[cap], nr = new int[cap], ns = new int[cap], nc = new int[cap];
        System.arraycopy(bmin, 0, nmin, 0, bmin.length);
        System.arraycopy(bmax, 0, nmax, 0, bmax.length);
        System.arraycopy(left, 0, nl, 0, left.length);
        System.arraycopy(right, 0, nr, 0, right.length);
        System.arraycopy(start, 0, ns, 0, start.length);
        System.arraycopy(count, 0, nc, 0, count.length);
        bmin = nmin; bmax = nmax; left = nl; right = nr; start = ns; count = nc;
    }

    /** 递归建树：把 tri[lo, hi) 按最长轴的质心中位数分成两半。 */
    private int build(int lo, int hi, float[] centroid) {
        int node = newNode();
        int o3 = node * 3;
        for (int a = 0; a < 3; a++) {
            bmin[o3 + a] = Float.MAX_VALUE;
            bmax[o3 + a] = -Float.MAX_VALUE;
        }
        for (int i = lo; i < hi; i++) {
            int t = tri[i] * 9;
            for (int v = 0; v < 3; v++) {
                for (int a = 0; a < 3; a++) {
                    float x = p[t + v * 3 + a];
                    if (x < bmin[o3 + a]) bmin[o3 + a] = x;
                    if (x > bmax[o3 + a]) bmax[o3 + a] = x;
                }
            }
        }
        left[node] = -1;
        right[node] = -1;
        start[node] = lo;
        count[node] = hi - lo;

        int n = hi - lo;
        if (n <= leafSize) return node;

        int axis = 0;
        float ex = bmax[o3] - bmin[o3];
        float ey = bmax[o3 + 1] - bmin[o3 + 1];
        float ez = bmax[o3 + 2] - bmin[o3 + 2];
        if (ey > ex && ey >= ez) axis = 1;
        else if (ez > ex && ez > ey) axis = 2;
        if (Math.max(Math.max(ex, ey), ez) <= 1e-12f) return node; // 退化：全重合

        int mid = lo + n / 2;
        quickSelect(tri, centroid, lo, hi, mid, axis);

        // 极端情况下中位数分割失效（全部同值），改为按序硬切，避免无限递归
        if (mid <= lo || mid >= hi) mid = lo + n / 2;
        int l = build(lo, mid, centroid);
        int r = build(mid, hi, centroid);
        left[node] = l;
        right[node] = r;
        return node;
    }

    /** 按 centroid[tri[i]*3+axis] 做部分排序，使 tri[k] 落在正确的中位数位置。 */
    private static void quickSelect(int[] arr, float[] cent, int lo, int hi, int k, int axis) {
        int l = lo, h = hi - 1;
        while (l < h) {
            float pivot = cent[arr[(l + h) >>> 1] * 3 + axis];
            int i = l, j = h;
            while (i <= j) {
                while (cent[arr[i] * 3 + axis] < pivot) i++;
                while (cent[arr[j] * 3 + axis] > pivot) j--;
                if (i <= j) {
                    int tmp = arr[i]; arr[i] = arr[j]; arr[j] = tmp;
                    i++; j--;
                }
            }
            if (k <= j) h = j;
            else if (k >= i) l = i;
            else return;
        }
    }

    /**
     * 射线与场景求最近交点。返回沿 rd 的参数 t（rd 必须归一化）；未命中返回 -1。
     * 用 bestT 剪枝，典型复杂度 O(log N)。
     */
    public float nearest(float[] ro, float[] rd) {
        if (nodes == 0) return -1f;
        return hitNode(0, ro, rd, Float.MAX_VALUE);
    }

    /** 只关心是否存在比 maxT 更近的遮挡面（比 nearest 更快）。 */
    public float nearest(float[] ro, float[] rd, float maxT) {
        if (nodes == 0) return -1f;
        return hitNode(0, ro, rd, maxT);
    }

    private float hitNode(int node, float[] ro, float[] rd, float bestT) {
        if (!hitBox(node, ro, rd, bestT)) return -1f;
        if (left[node] < 0) {
            float best = -1f;
            int lo = start[node], hi = lo + count[node];
            for (int i = lo; i < hi; i++) {
                int o = tri[i] * 9;
                float t = MeasureMath.rayTri(ro, rd,
                        p[o], p[o + 1], p[o + 2],
                        p[o + 3], p[o + 4], p[o + 5],
                        p[o + 6], p[o + 7], p[o + 8]);
                if (t > 1e-6f && t < bestT && (best < 0f || t < best)) {
                    best = t;
                    bestT = t;
                }
            }
            return best;
        }
        float a = hitNode(left[node], ro, rd, bestT);
        if (a > 0f) bestT = a;
        float b = hitNode(right[node], ro, rd, bestT);
        if (a < 0f) return b;
        if (b < 0f) return a;
        return Math.min(a, b);
    }

    /** slab 法射线-AABB 求交。 */
    private boolean hitBox(int node, float[] ro, float[] rd, float maxT) {
        int o = node * 3;
        float tmin = 1e-6f, tmax = maxT;
        for (int a = 0; a < 3; a++) {
            float d = rd[a];
            if (d > -1e-12f && d < 1e-12f) {
                // 射线平行于该轴：起点必须在 slab 内
                if (ro[a] < bmin[o + a] || ro[a] > bmax[o + a]) return false;
                continue;
            }
            float inv = 1f / d;
            float t1 = (bmin[o + a] - ro[a]) * inv;
            float t2 = (bmax[o + a] - ro[a]) * inv;
            if (t1 > t2) { float t = t1; t1 = t2; t2 = t; }
            if (t1 > tmin) tmin = t1;
            if (t2 < tmax) tmax = t2;
            if (tmin > tmax) return false;
        }
        return true;
    }
}
