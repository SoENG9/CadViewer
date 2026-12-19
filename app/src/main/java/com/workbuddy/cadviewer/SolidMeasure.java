package com.workbuddy.cadviewer;

/**
 * 实体测量：圆柱 / 孔径拟合、面到面距离、壁厚（射线法）。
 *
 * <p>全部只依赖三角网格（顶点 + 顶点法线），不依赖 Android，可在桌面 JVM 回归。
 * 坐标约定与 {@link PickFeature} 一致：模型局部坐标（已按包围盒居中）。
 *
 * <p>为什么不用包围盒估半径：孔的包围盒在斜视 / 偏心时并不以圆心对称，
 * 用它会系统性偏大。这里对选中点附近的三角面片做**法线协方差主轴分析**：
 * 圆柱面的法线都垂直于轴线，于是法线协方差的最小特征向量就是轴向；
 * 再把邻域顶点投到垂直于轴的平面上做 Kåsa 最小二乘圆拟合，得到半径与圆心。
 */
public final class SolidMeasure {

    private SolidMeasure() {}

    // ================= 圆柱 / 孔径 =================

    public static final class Cylinder {
        /** 拟合圆心（轴向取邻域均值处）。 */
        public float cx, cy, cz;
        /** 轴向单位向量。 */
        public float ax, ay, az;
        public float radius;
        /** 轴向覆盖长度，近似孔深 / 圆柱段长度。 */
        public float length;
        public int inliers;
        /** 半径残差 RMS，用于判断「这个面到底像不像圆柱」。 */
        public float rms;
        /** v1.6.5：环带角度覆盖（度）；< 300 表示只拟合到局部弧段（半圆孔 / 破碎网格 / 多段圆柱）。 */
        public float arcDeg = 360f;

        public float diameter() { return radius * 2f; }

        /** 「X / Y / Z」主轴名，便于读数时直接看出孔朝哪。 */
        public String axisName() {
            float x = Math.abs(ax), y = Math.abs(ay), z = Math.abs(az);
            if (x >= y && x >= z) return "X";
            if (y >= z) return "Y";
            return "Z";
        }
    }

    /**
     * 在拾取点附近拟合圆柱面。
     *
     * @param pos     顶点数组（xyz 连续，3 的倍数）
     * @param nor     顶点法线数组，与 pos 等长；为 null 时只用位置无法定轴，直接返回 null
     * @param px,py,pz 拾取点（应在圆柱壁上）
     * @param searchR  邻域半径，建议取模型半径的 0.1~0.25 倍
     * @return 拟合结果；邻域点不足、面片不像圆柱（平面 / 球面 / 自由曲面）时返回 null
     */
    public static Cylinder fitCylinder(float[] pos, float[] nor,
                                       float px, float py, float pz, float searchR) {
        if (pos == null || nor == null || pos.length < 36 || nor.length < pos.length) return null;
        if (!(searchR > 0)) return null;
        // 邻域尺度 × 法线同向度两维试：
        //  - 尺度太小：孔壁上只能取到一条窄弧，定轴不稳；
        //  - 尺度太大：邻域越过孔口端面、甚至够到对面孔壁，圆心被拉偏。
        // 所以先按「局部尺度」试，再放大；法线同向度先 0.5（宽松），
        // 失败后收紧到 0.88（只留拾取点同一侧的弧段），排除对面壁的干扰。
        float[] scales = {1f, 0.62f, 1.7f, 0.42f, 2.8f};
        float[] aligns = {0.5f, 0.88f};
        lastReject = "";
        String first = null;
        for (float k : scales) {
            for (float al : aligns) {
                Cylinder c = attempt(pos, nor, px, py, pz, searchR * k, al);
                if (c != null) return c;
                if (first == null) first = lastReject;
            }
        }
        lastReject = "first[" + first + "] last[" + lastReject + "]";
        return null;
    }

    /** 最近一次失败原因（诊断用，正常流程不读）。 */
    private static String lastReject = "";

    /** 供测试/日志读取最近一次拟合失败的原因。 */
    public static String lastRejectReason() { return lastReject; }

    /** 最近一次全局精修的中间量（诊断用）。 */
    public static String lastFitDetail = "";

    private static Cylinder attempt(float[] pos, float[] nor,
                                    float px, float py, float pz, float searchR,
                                    float alignFilter) {
        int n = pos.length / 3;

        // 参考法线：最近一圈顶点法线的平均。STL 是非索引网格，同一位置会因相邻
        // 三角形重复出现、法线各不相同，只取最近那个顶点很容易拿到端面法线。
        double rx = 0, ry = 0, rz = 0;
        double nearR2 = (searchR * 0.15) * (searchR * 0.15);
        for (int i = 0; i < n; i++) {
            double dx = pos[3 * i] - px, dy = pos[3 * i + 1] - py, dz = pos[3 * i + 2] - pz;
            if (dx * dx + dy * dy + dz * dz > nearR2) continue;
            double nl = Math.sqrt(nor[3 * i] * nor[3 * i] + nor[3 * i + 1] * nor[3 * i + 1]
                    + nor[3 * i + 2] * nor[3 * i + 2]);
            if (nl < 1e-9) continue;
            rx += nor[3 * i] / nl; ry += nor[3 * i + 1] / nl; rz += nor[3 * i + 2] / nl;
        }
        if (Math.abs(rx) + Math.abs(ry) + Math.abs(rz) < 1e-6) {
            double bestD = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                double dx = pos[3 * i] - px, dy = pos[3 * i + 1] - py, dz = pos[3 * i + 2] - pz;
                double d = dx * dx + dy * dy + dz * dz;
                if (d < bestD) { bestD = d; rx = nor[3 * i]; ry = nor[3 * i + 1]; rz = nor[3 * i + 2]; }
            }
        }
        double rl = Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rl < 1e-9) { rx = 0; ry = 0; rz = 1; rl = 1; }
        rx /= rl; ry /= rl; rz /= rl;

        int m = 0;
        int cap = 2048;
        float[] q = new float[Math.min(n, cap) * 3];
        float[] qn = new float[Math.min(n, cap) * 3];   // 邻域法线：q 与 nor 的下标未必对齐（有筛选），单独存
        double[][] covN = new double[3][3];
        double[] mean = new double[3];
        double r2 = (double) searchR * searchR;
        double maxAlign = -1, minAlign = 1;
        for (int i = 0; i < n; i++) {
            float dx = pos[3 * i] - px, dy = pos[3 * i + 1] - py, dz = pos[3 * i + 2] - pz;
            if (dx * dx + dy * dy + dz * dz > r2) continue;
            if (m >= q.length / 3) break;              // 邻域点数封顶，避免超大网格拖慢
            if (alignFilter > 0) {
                double nx0 = nor[3 * i], ny0 = nor[3 * i + 1], nz0 = nor[3 * i + 2];
                double nl = Math.sqrt(nx0 * nx0 + ny0 * ny0 + nz0 * nz0);
                if (nl > 1e-9 && Math.abs((nx0 * rx + ny0 * ry + nz0 * rz) / nl) < alignFilter) continue;
            }
            q[3 * m] = pos[3 * i];
            q[3 * m + 1] = pos[3 * i + 1];
            q[3 * m + 2] = pos[3 * i + 2];
            qn[3 * m] = nor[3 * i];
            qn[3 * m + 1] = nor[3 * i + 1];
            qn[3 * m + 2] = nor[3 * i + 2];
            mean[0] += q[3 * m]; mean[1] += q[3 * m + 1]; mean[2] += q[3 * m + 2];
            double nx = nor[3 * i], ny = nor[3 * i + 1], nz = nor[3 * i + 2];
            double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            m++;
            if (len < 1e-9) continue;
            nx /= len; ny /= len; nz /= len;
            double al0 = nx * rx + ny * ry + nz * rz;
            if (al0 > maxAlign) maxAlign = al0;
            if (al0 < minAlign) minAlign = al0;
            covN[0][0] += nx * nx; covN[0][1] += nx * ny; covN[0][2] += nx * nz;
            covN[1][1] += ny * ny; covN[1][2] += ny * nz;
            covN[2][2] += nz * nz;
        }
        if (m < 12) { lastReject = "m<12"; return null; }
        // 平面判据：一个平面邻域里的法线方向完全相同（彼此夹角 < 1°），
        // 而圆柱面的法线必然沿圆周逐渐转向（整圈时甚至反向）。
        // 平面上「过一点能画无数个零残差圆」，只靠残差 / 径向分量都容易漏，
        // 看邻域法线方向的「张角」是最直接的判据。
        if (maxAlign - minAlign < 0.02) { lastReject += "flat"; return null; }
        mean[0] /= m; mean[1] /= m; mean[2] /= m;
        covN[1][0] = covN[0][1]; covN[2][0] = covN[0][2]; covN[2][1] = covN[1][2];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++) covN[i][j] /= m;

        // 位置协方差：圆柱带上「沿轴」的分布可能是最长方向（长圆柱）也可能是
        // 最短方向（只有一圈顶点的孔），单看它无法定轴，但作为候选轴很有价值。
        double[][] covP = new double[3][3];
        for (int i = 0; i < m; i++) {
            double dx = q[3 * i] - mean[0], dy = q[3 * i + 1] - mean[1], dz = q[3 * i + 2] - mean[2];
            covP[0][0] += dx * dx; covP[0][1] += dx * dy; covP[0][2] += dx * dz;
            covP[1][1] += dy * dy; covP[1][2] += dy * dz;
            covP[2][2] += dz * dz;
        }
        covP[1][0] = covP[0][1]; covP[2][0] = covP[0][2]; covP[2][1] = covP[1][2];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++) covP[i][j] /= m;

        double[][] vecN = new double[3][3], vecP = new double[3][3];
        jacobi3(covN, vecN);
        jacobi3(covP, vecP);

        Cylinder best = null;
        double bestScore = Double.MAX_VALUE;
        for (int src = 0; src < 2; src++) {
            double[][] vec = src == 0 ? vecN : vecP;
            for (int col = 0; col < 3; col++) {
                double ax0 = vec[0][col], ay0 = vec[1][col], az0 = vec[2][col];
                double al = Math.sqrt(ax0 * ax0 + ay0 * ay0 + az0 * az0);
                if (al < 1e-9) continue;
                ax0 /= al; ay0 /= al; az0 /= al;
                if (best != null && sameAxis(best, ax0, ay0, az0)) continue;
                Cylinder c = fitOnAxis(q, qn, m, px, py, pz, searchR, ax0, ay0, az0, rx, ry, rz);
                if (c == null) continue;
                double score = c.rms / Math.max(c.radius, 1e-6);
                if (score < bestScore) { bestScore = score; best = c; }
            }
        }
        if (best == null) return null;

        // ---- 全局支持度校验 ----
        // 局部邻域只负责定「轴 + 半径」；它到底是不是一个真实的圆柱段，回全网格验证：
        // 半径落在 r±8% 且法线垂直于轴的点，必须在圆周上铺开足够大的角度。
        //  - 在外圆 / 倒角上凑出来的假圆柱：全网格找不到同半径的点，覆盖接近 0；
        //  - 真正的孔：整圈孔壁都在，覆盖接近 360°，即使拾取点只看到一小段弧也成立。
        // 这样既不再要求「邻域覆盖 70°」（点靠近孔口时做不到），又能挡住假圆。
        double[] uu = ortho(best.ax, best.ay, best.az);
        double vvx = best.ay * uu[2] - best.az * uu[1];
        double vvy = best.az * uu[0] - best.ax * uu[2];
        double vvz = best.ax * uu[1] - best.ay * uu[0];
        // 容差这里放宽到 15%：局部半径本来就可能偏一两毫米，收太紧会把真正的
        // 孔壁点漏掉；精度由下面的全局最小二乘兜底。
        double tolR = Math.max(best.radius * 0.15, 1e-6);
        boolean[] bin = new boolean[72];
        int bins = 0, support = 0;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        int gCap = 4096;
        double[] ga = new double[gCap], gb = new double[gCap];
        int gCnt = 0;
        for (int i = 0; i < n; i++) {
            double dx = pos[3 * i] - best.cx, dy = pos[3 * i + 1] - best.cy, dz = pos[3 * i + 2] - best.cz;
            double t = dx * best.ax + dy * best.ay + dz * best.az;
            double qx = dx - t * best.ax, qy = dy - t * best.ay, qz = dz - t * best.az;
            double rad = Math.sqrt(qx * qx + qy * qy + qz * qz);
            if (Math.abs(rad - best.radius) > tolR) continue;
            double nx = nor[3 * i], ny = nor[3 * i + 1], nz = nor[3 * i + 2];
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl < 1e-9) continue;
            if (Math.abs((nx * best.ax + ny * best.ay + nz * best.az) / nl) > 0.35) continue;
            support++;
            double qa = qx * uu[0] + qy * uu[1] + qz * uu[2];
            double qb = qx * vvx + qy * vvy + qz * vvz;
            int b = (int) Math.floor((Math.atan2(qb, qa) + Math.PI) / (2 * Math.PI) * 72.0);
            if (b < 0) b = 0;
            if (b >= 72) b = 71;
            if (!bin[b]) { bin[b] = true; bins++; }
            if (t < lo) lo = t;
            if (t > hi) hi = t;
            if (gCnt < gCap) { ga[gCnt] = qa; gb[gCnt] = qb; gCnt++; }
        }
        best.length = (hi > lo) ? (float) (hi - lo) : 0f;
        if (support < 18 || bins < 12) {
            lastReject += "support " + support + "/" + bins;
            return null;
        }
        // ---- 全局精修 ----
        // 局部邻域只能把半径定到「差不多」（Ø40 常读成 Ø44），因为邻域里混着
        // 端面点和相邻圆角。全网格上属于这根圆柱的点收集齐了，按重心坐标做一次
        // 自由圆最小二乘（Kåsa）：圆心和半径一起解，不再锚定拾取点。
        // 残差大 / 半径和局部值差太多，说明这些点根本不在同一个圆柱面上。
        double ma = 0, mb = 0;
        for (int i = 0; i < gCnt; i++) { ma += ga[i]; mb += gb[i]; }
        ma /= gCnt;
        mb /= gCnt;
        double saa = 0, sab = 0, sbb = 0, saz = 0, sbz = 0, szz = 0;
        for (int i = 0; i < gCnt; i++) {
            double a = ga[i] - ma, b = gb[i] - mb;
            double z = a * a + b * b;
            saa += a * a; sab += a * b; sbb += b * b;
            saz += z * a; sbz += z * b; szz += z;
        }
        double det = saa * sbb - sab * sab;
        if (gCnt >= 24 && Math.abs(det) > 1e-12) {
            double dCoef = (saz * sbb - sbz * sab) / det;
            double eCoef = (sbz * saa - saz * sab) / det;
            double fConst = szz / gCnt;
            double rf2 = dCoef * dCoef / 4 + eCoef * eCoef / 4 + fConst;
            double rf = rf2 > 0 ? Math.sqrt(rf2) : -1;
            double ccx = ma + dCoef / 2;
            double ccy = mb + eCoef / 2;
            double s2 = 0;
            for (int i = 0; i < gCnt; i++) {
                double d = Math.hypot(ga[i] - ccx, gb[i] - ccy) - rf;
                s2 += d * d;
            }
            double rmsF = rf > 0 ? Math.sqrt(s2 / gCnt) : 0;
            lastFitDetail = String.format("local=%.2f global=%.2f rms=%.3f/%.3f sup=%d bin=%d",
                    best.radius, rf, rmsF, rf * 0.05, support, bins);
            if (!(rf > 0) || rmsF > rf * 0.05 || Math.abs(rf - best.radius) > best.radius * 0.18) {
                lastReject += "global fit";
                return null;
            }
            best.radius = (float) rf;
            best.cx = (float) (px + ccx * uu[0] + ccy * vvx);
            best.cy = (float) (py + ccx * uu[1] + ccy * vvy);
            best.cz = (float) (pz + ccx * uu[2] + ccy * vvz);
        }
        // 合理性检查：孔 / 圆柱段的长度一般不会超过直径的 4 倍。超了多半是
        // 轴向扫到了整个零件——在曲面棱边（倒角、外圆）上凑出来的假圆柱。
        if (best.length > best.radius * 8f) return null;
        return best;
    }

    private static boolean sameAxis(Cylinder c, double ax, double ay, double az) {
        double d = Math.abs(c.ax * ax + c.ay * ay + c.az * az);
        return d > 0.985;
    }

    /** 在给定轴向下拟合圆（以拾取点为定点），失败返回 null。 */
    private static Cylinder fitOnAxis(float[] q, float[] qn, int m,
                                      float px, float py, float pz, float searchR,
                                      double axx, double axy, double axz,
                                      double rx, double ry, double rz) {
        int perp = 0, cntAx = 0;
        for (int i = 0; i < m; i++) {
            double nx = qn[3 * i], ny = qn[3 * i + 1], nz = qn[3 * i + 2];
            double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-9) continue;
            cntAx++;
            if (Math.abs((nx * axx + ny * axy + nz * axz) / len) < 0.3) perp++;
        }
        // 圆柱面的法线必须基本垂直于轴；球面 / 圆锥 / 端面在这里被排除
        if (cntAx < 12 || perp < Math.max(12, cntAx * 0.2)) { lastReject += "perp " + perp + "/" + cntAx; return null; }

        double[] u = ortho(axx, axy, axz);
        double vx = axy * u[2] - axz * u[1];
        double vy = axz * u[0] - axx * u[2];
        double vz = axx * u[1] - axy * u[0];

        double[] pa = new double[m], pb = new double[m];
        for (int i = 0; i < m; i++) {
            double dx = q[3 * i] - px, dy = q[3 * i + 1] - py, dz = q[3 * i + 2] - pz;
            pa[i] = dx * u[0] + dy * u[1] + dz * u[2];
            pb[i] = dx * vx + dy * vy + dz * vz;
        }

        // ---- 壁点筛选：只留法线垂直于轴、且与拾取点法线同向的一侧 ----
        // 孔壁法线指向轴线；孔口端面法线沿轴（0.35 以上直接排除）。
        boolean[] wall = new boolean[m];
        int wallCnt = 0;
        for (int pass = 0; pass < 3; pass++) {
            wallCnt = 0;
            // 先只留「和拾取点同一侧、且绕轴转向一致」的壁点（孔口附近常混进
            // 端面点和对面壁点，宽松筛选会把半径拉大）；不够再逐级放开。
            double minAlign = pass == 0 ? 0.8 : pass == 1 ? 0.45 : -1.0;
            for (int i = 0; i < m; i++) {
                double nx = qn[3 * i], ny = qn[3 * i + 1], nz = qn[3 * i + 2];
                double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
                wall[i] = false;
                if (nl < 1e-9) continue;
                nx /= nl; ny /= nl; nz /= nl;
                if (Math.abs(nx * axx + ny * axy + nz * axz) > 0.35) continue;
                if (nx * rx + ny * ry + nz * rz < minAlign) continue;
                wall[i] = true;
                wallCnt++;
            }
            if (wallCnt >= 10) break;
        }
        if (wallCnt < 8) { lastReject += "wall " + wallCnt; return null; }

        // ---- 一维搜索半径：圆柱面的圆心一定落在「拾取点 + 法线方向 × r」上 ----
        // 这把 2 自由度的圆心 + 1 自由度的半径压成只剩半径一个未知量，比直接做
        // 圆拟合稳得多；同轴的其他圆柱半径不同，在这一步就会被自然排除。
        double na = rx * u[0] + ry * u[1] + rz * u[2];
        double nb = rx * vx + ry * vy + rz * vz;
        double nl2 = Math.hypot(na, nb);
        if (nl2 < 1e-6) { lastReject += "normal parallel axis"; return null; }
        na /= nl2; nb /= nl2;

        double rr = 0, ca = 0, cb = 0;
        int bestIn = -1;
        double bestErr = Double.MAX_VALUE;
        // 半径可能远大于邻域半径（大孔只点到一小段弧），扫到 4×。
        // 用几何级数扫（每步固定 5%），保证小半径处也不会跨过圆；
        // 再在最优值附近线性细化，把精度拉到 0.6%。
        double rLo = searchR * 0.03, rHi = searchR * 4.03;
        double ratio = rHi / rLo;
        for (int sign = 0; sign < 2; sign++) {
            double sg = sign == 0 ? 1 : -1;
            double bestR = -1;
            int sIn = -1;
            double sErr = Double.MAX_VALUE;
            for (int k = 0; k <= 96; k++) {
                double r = rLo * Math.pow(ratio, k / 96.0);
                double cx = sg * na * r, cy = sg * nb * r;
                double tol = Math.max(r * 0.08, searchR * 0.008);
                int in = 0;
                double err = 0;
                for (int i = 0; i < m; i++) {
                    if (!wall[i]) continue;
                    double d = Math.hypot(pa[i] - cx, pb[i] - cy) - r;
                    if (Math.abs(d) <= tol) { in++; err += Math.abs(d); }
                }
                if (in > sIn || (in == sIn && in > 0 && err / in < sErr)) {
                    sIn = in; sErr = in == 0 ? 0 : err / in; bestR = r;
                }
            }
            if (sIn > 0) {
                double l2 = bestR / 1.06, h2 = bestR * 1.06;
                for (int k = 0; k <= 16; k++) {
                    double r = l2 + (h2 - l2) * k / 16.0;
                    double cx = sg * na * r, cy = sg * nb * r;
                    double tol = Math.max(r * 0.08, searchR * 0.008);
                    int in = 0;
                    double err = 0;
                    for (int i = 0; i < m; i++) {
                        if (!wall[i]) continue;
                        double d = Math.hypot(pa[i] - cx, pb[i] - cy) - r;
                        if (Math.abs(d) <= tol) { in++; err += Math.abs(d); }
                    }
                    if (in > sIn || (in == sIn && in > 0 && err / in < sErr)) {
                        sIn = in; sErr = in == 0 ? 0 : err / in; bestR = r;
                    }
                }
            }
            if (sIn > bestIn || (sIn == bestIn && sIn > 0 && sErr < bestErr)) {
                bestIn = sIn; bestErr = sErr;
                rr = bestR;
                ca = sg * na * bestR;
                cb = sg * nb * bestR;
            }
        }
        if (bestIn < 8) { lastReject += "seed inliers " + bestIn; return null; }

        // ---- 以种子为中心做几轮最小二乘（圆心 2 自由度，半径仍取 |c| 锚定） ----
        boolean[] keep = new boolean[m];
        for (int i = 0; i < m; i++) keep[i] = wall[i];
        for (int iter = 0; iter < 4; iter++) {
            double saa = 0, sab = 0, sbb = 0, saz = 0, sbz = 0;
            int cnt = 0;
            for (int i = 0; i < m; i++) {
                if (!keep[i]) continue;
                double a = pa[i], b = pb[i];
                double z = a * a + b * b;
                saa += a * a; sab += a * b; sbb += b * b;
                saz += z * a; sbz += z * b;
                cnt++;
            }
            if (cnt < 8) break;
            double det = saa * sbb - sab * sab;
            if (Math.abs(det) < 1e-12) break;
            double ca2 = (0.5 * saz * sbb - 0.5 * sbz * sab) / det;
            double cb2 = (0.5 * sbz * saa - 0.5 * saz * sab) / det;
            double r2v = Math.hypot(ca2, cb2);
            if (!(r2v > 0) || r2v > searchR * 3) break;
            ca = ca2; cb = cb2; rr = r2v;
            double tol = Math.max(rr * 0.08, searchR * 0.008);
            for (int i = 0; i < m; i++) {
                if (!keep[i]) continue;
                if (Math.abs(Math.hypot(pa[i] - ca, pb[i] - cb) - rr) > tol) keep[i] = false;
            }
        }
        if (!(rr > 0) || rr > searchR * 40 || rr < searchR * 0.005) return null;
        // 剔除后必须还剩足够多的点，并且不能塌成一小段：塌缩后的「小圆」残差也很小，
        // 但角度覆盖极窄，这是判断假拟合的关键。
        int kept = 0;
        for (int i = 0; i < m; i++) if (keep[i]) kept++;
        if (kept < 8) return null;
        // 留下来的点必须真的「沿轴没有法线变化」：圆柱面沿轴方向是直的，
        // 球面 / 圆锥沿轴会持续偏转，这是区分二者最直接的判据。
        double axialN = 0;
        int axialCnt = 0;
        for (int i = 0; i < m; i++) {
            if (!keep[i]) continue;
            double nx = qn[3 * i], ny = qn[3 * i + 1], nz = qn[3 * i + 2];
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl < 1e-9) continue;
            axialN += Math.abs((nx * axx + ny * axy + nz * axz) / nl);
            axialCnt++;
        }
        if (axialCnt < 8 || axialN / axialCnt > 0.16) {
            lastReject += "axial " + (axialCnt == 0 ? 0 : axialN / axialCnt);
            return null;
        }
        // 圆周覆盖不在这里判：邻域只看到孔壁的一小段弧是常态（点靠近孔口、
        // 孔很深、模型分段很粗），改成回全网格做「全局支持度」校验。

        // 法线必须沿「径向」：圆柱面的法线指向轴线（或背离），平面上的任意圆拟合
        // 都不满足这一条——平面上过一点能画出无数个「残差为零」的圆，这是最容易被
        // 误判成小孔的情形，用径向一致性直接排除。
        double radialSum = 0;
        int radialCnt = 0;
        for (int i = 0; i < m; i++) {
            if (!keep[i]) continue;
            double da = pa[i] - ca, db = pb[i] - cb;
            double dl = Math.hypot(da, db);
            if (dl < 1e-9) continue;
            double nx = qn[3 * i], ny = qn[3 * i + 1], nz = qn[3 * i + 2];
            double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl < 1e-9) continue;
            // 法线在投影平面内的分量（去掉轴向分量后）与径向方向比较
            double nxp = nx - (nx * axx + ny * axy + nz * axz) * axx;
            double nyp = ny - (nx * axx + ny * axy + nz * axz) * axy;
            double nzp = nz - (nx * axx + ny * axy + nz * axz) * axz;
            double npl = Math.sqrt(nxp * nxp + nyp * nyp + nzp * nzp);
            if (npl < 1e-9) continue;
            double ux = (da * u[0] + db * vx), uy = (da * u[1] + db * vy), uz = (da * u[2] + db * vz);
            double ul = Math.sqrt(ux * ux + uy * uy + uz * uz);
            if (ul < 1e-9) continue;
            radialSum += Math.abs((nxp * ux + nyp * uy + nzp * uz) / (npl * ul));
            radialCnt++;
        }
        if (radialCnt < 12 || radialSum / radialCnt < 0.75) {
            lastReject += "radial " + (radialCnt == 0 ? 0 : radialSum / radialCnt);
            return null;
        }

        double sum2 = 0;
        int inl = 0;
        for (int i = 0; i < m; i++) {
            if (!keep[i]) continue;
            double da = pa[i] - ca, db = pb[i] - cb;
            double d = Math.sqrt(da * da + db * db) - rr;
            sum2 += d * d;
            inl++;
        }
        if (inl < 12) return null;
        double rms = Math.sqrt(sum2 / inl);
        if (rms > rr * 0.06) return null;

        // 圆心必须落在拾取点的法线方向上：圆柱面的圆心正是「从表面沿法线往里走 r」，
        // 这条约束能挡掉在曲面上偶然拟合出来的假圆（残差不大但方向完全不对）。
        double dirDot = Math.abs((ca * na + cb * nb) / Math.max(rr, 1e-9));
        if (dirDot < 0.9) { lastReject += "dir " + dirDot; return null; }

        Cylinder c = new Cylinder();
        c.radius = (float) rr;
        c.ax = (float) axx; c.ay = (float) axy; c.az = (float) axz;
        c.cx = (float) (px + u[0] * ca + vx * cb);
        c.cy = (float) (py + u[1] * ca + vy * cb);
        c.cz = (float) (pz + u[2] * ca + vz * cb);
        c.inliers = inl;
        c.rms = (float) rms;
        return c;
    }

    /** 参与拟合的点在圆周上的角度覆盖（度）：最大空档对应的补角。 */
    private static double angularSpan(double[] pa, double[] pb, boolean[] keep,
                                      int m, double ca, double cb) {
        int cnt = 0;
        for (int i = 0; i < m; i++) if (keep[i]) cnt++;
        if (cnt < 3) return 0;
        double[] ang = new double[cnt];
        int k = 0;
        for (int i = 0; i < m; i++) {
            if (!keep[i]) continue;
            double a = Math.atan2(pb[i] - cb, pa[i] - ca);
            ang[k++] = a;
        }
        java.util.Arrays.sort(ang);
        double maxGap = ang[0] + 2 * Math.PI - ang[cnt - 1];
        for (int i = 1; i < cnt; i++) {
            double g = ang[i] - ang[i - 1];
            if (g > maxGap) maxGap = g;
        }
        return 360.0 - Math.toDegrees(maxGap);
    }

    /** 与给定单位向量正交的任意单位向量（取绝对值最小的坐标轴叉乘，数值稳定）。 */
    private static double[] ortho(double x, double y, double z) {
        double ax = Math.abs(x), ay = Math.abs(y), az = Math.abs(z);
        double tx = 0, ty = 0, tz = 0;
        if (ax <= ay && ax <= az) tx = 1;
        else if (ay <= az) ty = 1;
        else tz = 1;
        double ux = y * tz - z * ty, uy = z * tx - x * tz, uz = x * ty - y * tx;
        double l = Math.sqrt(ux * ux + uy * uy + uz * uz);
        if (l < 1e-9) return new double[]{1, 0, 0};
        return new double[]{ux / l, uy / l, uz / l};
    }

    // ================= 面到面 / 点到面 =================

    public static final class Gap {
        public float dist;
        /** 两面法线夹角（度，取 0~90）。 */
        public float angleDeg;
        public boolean parallel;
        public float depth;      // 沿 n1 的有符号距离（正 = 第二面在法线正向）
    }

    /** 两面（用点 + 法线表示）之间的距离；平行时取垂直距离，不平行时同时给夹角。 */
    public static Gap faceGap(float[] p1, float[] n1, float[] p2, float[] n2) {
        if (p1 == null || n1 == null || p2 == null || n2 == null) return null;
        double l1 = Math.sqrt(n1[0] * n1[0] + n1[1] * n1[1] + n1[2] * n1[2]);
        double l2 = Math.sqrt(n2[0] * n2[0] + n2[1] * n2[1] + n2[2] * n2[2]);
        if (l1 < 1e-9 || l2 < 1e-9) return null;
        double dot = (n1[0] * n2[0] + n1[1] * n2[1] + n1[2] * n2[2]) / (l1 * l2);
        dot = Math.max(-1, Math.min(1, dot));
        double ang = Math.toDegrees(Math.acos(Math.abs(dot)));
        double dx = p2[0] - p1[0], dy = p2[1] - p1[1], dz = p2[2] - p1[2];
        double signed = (dx * n1[0] + dy * n1[1] + dz * n1[2]) / l1;
        Gap g = new Gap();
        g.angleDeg = (float) ang;
        g.parallel = ang <= 8.0;
        g.depth = (float) signed;
        g.dist = (float) Math.abs(signed);
        return g;
    }

    /** 点到面（点 + 法线）的垂直距离。 */
    public static float pointToPlane(float[] p, float[] planeP, float[] planeN) {
        if (p == null || planeP == null || planeN == null) return Float.NaN;
        double l = Math.sqrt(planeN[0] * planeN[0] + planeN[1] * planeN[1] + planeN[2] * planeN[2]);
        if (l < 1e-9) return Float.NaN;
        double d = ((p[0] - planeP[0]) * planeN[0] + (p[1] - planeP[1]) * planeN[1]
                + (p[2] - planeP[2]) * planeN[2]) / l;
        return (float) Math.abs(d);
    }

    // ================= 孔距 / 轴面距 / 体积 =================

    /** 两条轴线的关系：公垂线距离、夹角、是否平行。 */
    public static class AxesGap {
        public double dist;
        public double angleDeg;
        public boolean parallel;
    }

    /**
     * 两条圆柱轴线的距离。不平行时取公垂线段长度（两轴之间的最短距离）；
     * 平行时取垂直于轴方向的最小间距。角度取轴与轴的夹角（0~90°）。
     */
    public static AxesGap axesGap(Cylinder c1, Cylinder c2) {
        if (c1 == null || c2 == null) return null;
        double dx = c2.cx - c1.cx, dy = c2.cy - c1.cy, dz = c2.cz - c1.cz;
        double a1x = c1.ax, a1y = c1.ay, a1z = c1.az;
        double a2x = c2.ax, a2y = c2.ay, a2z = c2.az;
        double nx = a1y * a2z - a1z * a2y, ny = a1z * a2x - a1x * a2z, nz = a1x * a2y - a1y * a2x;
        double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
        AxesGap g = new AxesGap();
        double dot = Math.max(-1, Math.min(1, a1x * a2x + a1y * a2y + a1z * a2z));
        g.angleDeg = Math.toDegrees(Math.acos(dot));
        if (nl > 1e-4) {                          // 不平行：公垂线距离
            g.parallel = false;
            g.dist = Math.abs(dx * nx + dy * ny + dz * nz) / nl;
        } else {                                  // 平行 / 共线：垂直于轴的分量
            g.parallel = true;
            double t = dx * a1x + dy * a1y + dz * a1z;
            double px = dx - t * a1x, py = dy - t * a1y, pz = dz - t * a1z;
            g.dist = Math.sqrt(px * px + py * py + pz * pz);
        }
        return g;
    }

    /**
     * 轴线到点的距离：[0] = 垂距（点到轴线的最短距离），
     * [1] = 轴向坐标（点相对轴上参考点的有符号轴向投影，孔深定位用）。
     */
    public static double[] axisPoint(Cylinder c, float[] p) {
        if (c == null || p == null) return null;
        double vx = p[0] - c.cx, vy = p[1] - c.cy, vz = p[2] - c.cz;
        double t = vx * c.ax + vy * c.ay + vz * c.az;
        double px = vx - t * c.ax, py = vy - t * c.ay, pz = vz - t * c.az;
        return new double[]{Math.sqrt(px * px + py * py + pz * pz), t};
    }

    // ================= 平面聚合（面距 / 点面距的精确化） =================

    /** 聚合出的平面：面积加权平均法线与中心。 */
    public static final class Plane {
        public float nx, ny, nz;    // 单位法线
        public float cx, cy, cz;    // 面积加权中心
        public float area;          // 参与面片总面积
        public int tris;            // 参与面片数
        public boolean ok() { return tris > 0; }
    }

    /**
     * 以拾取点 + 面片法线为种子，把网格上所有「同向且共面」的三角形聚合成一个平面。
     * 单个三角形面心可能偏在棱边附近，聚合后法线与中心都稳定得多——
     * 面距读 0.44 而不是 3 的根因就是用了棱边附近的单面片法线 / 特征点。
     *
     * @param tol 共面容差（沿法线的偏移），一般取模型尺寸的 0.5%~1%
     */
    public static Plane planeAt(float[] pos, float px, float py, float pz,
                                float nx, float ny, float nz, float tol) {
        if (pos == null || pos.length < 9) return null;
        double l = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (l < 1e-9) return null;
        double sx = nx / l, sy = ny / l, sz = nz / l;
        double wnx = 0, wny = 0, wnz = 0, wcx = 0, wcy = 0, wcz = 0, area = 0;
        int tris = 0;
        for (int o = 0; o + 8 < pos.length; o += 9) {
            double ux = pos[o + 3] - pos[o], uy = pos[o + 4] - pos[o + 1], uz = pos[o + 5] - pos[o + 2];
            double vx = pos[o + 6] - pos[o], vy = pos[o + 7] - pos[o + 1], vz = pos[o + 8] - pos[o + 2];
            double mx = uy * vz - uz * vy, my = uz * vx - ux * vz, mz = ux * vy - uy * vx;
            double ml = Math.sqrt(mx * mx + my * my + mz * mz);
            if (ml < 1e-12) continue;
            double tx = mx / ml, ty = my / ml, tz = mz / ml;
            double d = tx * sx + ty * sy + tz * sz;
            if (Math.abs(d) < 0.995) continue;          // 方向不同的面不要
            double gx = (pos[o] + pos[o + 3] + pos[o + 6]) / 3.0 - px;
            double gy = (pos[o + 1] + pos[o + 4] + pos[o + 7]) / 3.0 - py;
            double gz = (pos[o + 2] + pos[o + 5] + pos[o + 8]) / 3.0 - pz;
            if (Math.abs(gx * sx + gy * sy + gz * sz) > tol) continue;   // 不共面的不要
            double a = ml * 0.5;
            double sg = d > 0 ? 1 : -1;                 // 统一朝种子方向的符号
            wnx += tx * sg * a; wny += ty * sg * a; wnz += tz * sg * a;
            wcx += (pos[o] + pos[o + 3] + pos[o + 6]) / 3.0 * a;
            wcy += (pos[o + 1] + pos[o + 4] + pos[o + 7]) / 3.0 * a;
            wcz += (pos[o + 2] + pos[o + 5] + pos[o + 8]) / 3.0 * a;
            area += a;
            tris++;
        }
        if (tris == 0 || area < 1e-12) return null;
        Plane r = new Plane();
        double nl = Math.sqrt(wnx * wnx + wny * wny + wnz * wnz);
        r.nx = (float) (wnx / nl); r.ny = (float) (wny / nl); r.nz = (float) (wnz / nl);
        r.cx = (float) (wcx / area); r.cy = (float) (wcy / area); r.cz = (float) (wcz / area);
        r.area = (float) area;
        r.tris = tris;
        return r;
    }

    /** 点到三角形最近点（Real-Time Collision Detection 5.1.5）。 */
    public static float[] closestOnTri(float px, float py, float pz,
                                       float ax, float ay, float az,
                                       float bx, float by, float bz,
                                       float cx, float cy, float cz) {
        double abx = bx - ax, aby = by - ay, abz = bz - az;
        double acx = cx - ax, acy = cy - ay, acz = cz - az;
        double apx = px - ax, apy = py - ay, apz = pz - az;
        double d1 = abx * apx + aby * apy + abz * apz;
        double d2 = acx * apx + acy * apy + acz * apz;
        if (d1 <= 0 && d2 <= 0) return new float[]{ax, ay, az};
        double bpx = px - bx, bpy = py - by, bpz = pz - bz;
        double d3 = abx * bpx + aby * bpy + abz * bpz;
        double d4 = acx * bpx + acy * bpy + acz * bpz;
        if (d3 >= 0 && d4 <= d3) return new float[]{bx, by, bz};
        double vc = d1 * d4 - d3 * d2;
        if (vc <= 0 && d1 >= 0 && d3 <= 0) {
            double v = d1 / (d1 - d3);
            return new float[]{(float) (ax + v * abx), (float) (ay + v * aby), (float) (az + v * abz)};
        }
        double cpx = px - cx, cpy = py - cy, cpz = pz - cz;
        double d5 = abx * cpx + aby * cpy + abz * cpz;
        double d6 = acx * cpx + acy * cpy + acz * cpz;
        if (d6 >= 0 && d5 <= d6) return new float[]{cx, cy, cz};
        double vb = d5 * d2 - d1 * d6;
        if (vb <= 0 && d2 >= 0 && d6 <= 0) {
            double w = d2 / (d2 - d6);
            return new float[]{(float) (ax + w * acx), (float) (ay + w * acy), (float) (az + w * acz)};
        }
        double va = d3 * d6 - d5 * d4;
        if (va <= 0 && (d4 - d3) >= 0 && (d5 - d6) >= 0) {
            double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            return new float[]{(float) (bx + w * (cx - bx)), (float) (by + w * (cy - by)),
                    (float) (bz + w * (cz - bz))};
        }
        double den = 1.0 / (va + vb + vc);
        double v = vb * den, w = vc * den;
        return new float[]{(float) (ax + v * abx + w * acx),
                (float) (ay + v * aby + w * acy), (float) (az + v * abz + w * acz)};
    }

    /**
     * 把一点截断到平面所在的面片集合上（「投影落在实体范围内」）：
     * 在与 plane 共面的三角形中找离 q 最近的位置。
     *
     * @return 最近点坐标；没有共面面片时返回 null
     */
    public static float[] clampToPlane(float[] pos, Plane plane,
                                       float qx, float qy, float qz, float tol) {
        if (pos == null || plane == null || !plane.ok()) return null;
        double best = Double.MAX_VALUE;
        float[] out = null;
        for (int o = 0; o + 8 < pos.length; o += 9) {
            double ux = pos[o + 3] - pos[o], uy = pos[o + 4] - pos[o + 1], uz = pos[o + 5] - pos[o + 2];
            double vx = pos[o + 6] - pos[o], vy = pos[o + 7] - pos[o + 1], vz = pos[o + 8] - pos[o + 2];
            double mx = uy * vz - uz * vy, my = uz * vx - ux * vz, mz = ux * vy - uy * vx;
            double ml = Math.sqrt(mx * mx + my * my + mz * mz);
            if (ml < 1e-12) continue;
            double tx = mx / ml, ty = my / ml, tz = mz / ml;
            double d = tx * plane.nx + ty * plane.ny + tz * plane.nz;
            if (Math.abs(d) < 0.995) continue;
            double gx = (pos[o] + pos[o + 3] + pos[o + 6]) / 3.0 - plane.cx;
            double gy = (pos[o + 1] + pos[o + 4] + pos[o + 7]) / 3.0 - plane.cy;
            double gz = (pos[o + 2] + pos[o + 5] + pos[o + 8]) / 3.0 - plane.cz;
            if (Math.abs(gx * plane.nx + gy * plane.ny + gz * plane.nz) > tol) continue;
            float[] c = closestOnTri(qx, qy, qz,
                    pos[o], pos[o + 1], pos[o + 2],
                    pos[o + 3], pos[o + 4], pos[o + 5],
                    pos[o + 6], pos[o + 7], pos[o + 8]);
            double dx = c[0] - qx, dy = c[1] - qy, dz = c[2] - qz;
            double dd = dx * dx + dy * dy + dz * dz;
            if (dd < best) { best = dd; out = c; }
        }
        return out;
    }

    /**
     * 闭合网格的体积与表面积：体积按散度定理累加四面体有向体积，
     * 面向反了不影响读数（取绝对值）；网格不闭合 / 开壳时体积只是近似。
     * 返回 [体积, 表面积]，模型单位。
     */
    public static double[] volumeArea(float[] pos) {
        if (pos == null || pos.length < 9) return new double[]{0, 0};
        double vol = 0, area = 0;
        for (int o = 0; o + 8 < pos.length; o += 9) {
            double ax = pos[o], ay = pos[o + 1], az = pos[o + 2];
            double bx = pos[o + 3], by = pos[o + 4], bz = pos[o + 5];
            double cx = pos[o + 6], cy = pos[o + 7], cz = pos[o + 8];
            vol += (ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz)
                    + az * (bx * cy - by * cx)) / 6.0;
            double ux = bx - ax, uy = by - ay, uz = bz - az;
            double vx = cx - ax, vy = cy - ay, vz = cz - az;
            double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            area += Math.sqrt(nx * nx + ny * ny + nz * nz) * 0.5;
        }
        if (vol < 0) vol = -vol;
        return new double[]{vol, area};
    }

    // ================= 确定性几何测量（v1.6.3） =================
    //
    // 之前 fitCylinder 依赖「拾取点附近的顶点法线」作参考方向，而智能拾取经常把
    // 长按吸附到顶点 / 边中点 / 面中心：这些特征点的法线要么为 0（回退取最近顶点，
    // 可能拿到相邻端面的法线），要么落在棱边上。于是邻域被 alignFilter 全部过滤，
    // 十组参数全试完仍返回 null —— 真机上就是「此处不像圆柱孔」。
    // 面距同理：用棱边附近的单点法线做种子，聚合出的两个「平面」几乎重合，
    // 厚度 3mm 读成 0.21。
    //
    // 这一组新 API 全部只用三角形的**几何法线**（由顶点坐标直接算），
    // 不碰顶点法线数组，也不假设拾取点一定在面内部，因此对任意 STL/STEP 网格都成立。

    /** 三角形几何法线（单位向量）。 */
    public static float[] triNormal(float[] pos, int tri) {
        int o = tri * 9;
        double ux = pos[o + 3] - pos[o], uy = pos[o + 4] - pos[o + 1], uz = pos[o + 5] - pos[o + 2];
        double vx = pos[o + 6] - pos[o], vy = pos[o + 7] - pos[o + 1], vz = pos[o + 8] - pos[o + 2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        double l = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (l < 1e-12) return new float[]{0, 0, 1};
        return new float[]{(float) (nx / l), (float) (ny / l), (float) (nz / l)};
    }

    /** 三角形质心。 */
    public static float[] triCenter(float[] pos, int tri) {
        int o = tri * 9;
        return new float[]{
                (pos[o] + pos[o + 3] + pos[o + 6]) / 3f,
                (pos[o + 1] + pos[o + 4] + pos[o + 7]) / 3f,
                (pos[o + 2] + pos[o + 5] + pos[o + 8]) / 3f};
    }

    /** 三角形面积。 */
    public static double triArea(float[] pos, int tri) {
        int o = tri * 9;
        double ux = pos[o + 3] - pos[o], uy = pos[o + 4] - pos[o + 1], uz = pos[o + 5] - pos[o + 2];
        double vx = pos[o + 6] - pos[o], vy = pos[o + 7] - pos[o + 1], vz = pos[o + 8] - pos[o + 2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        return Math.sqrt(nx * nx + ny * ny + nz * nz) * 0.5;
    }

    /** 离给定点最近的三角形（用点在三角形上的最近点判定，棱边处也稳定）。 */
    public static int nearestTri(float[] pos, float px, float py, float pz) {
        if (pos == null || pos.length < 9) return -1;
        int best = -1;
        double bd = Double.MAX_VALUE;
        for (int o = 0; o + 8 < pos.length; o += 9) {
            float[] c = closestOnTri(px, py, pz,
                    pos[o], pos[o + 1], pos[o + 2],
                    pos[o + 3], pos[o + 4], pos[o + 5],
                    pos[o + 6], pos[o + 7], pos[o + 8]);
            double dx = c[0] - px, dy = c[1] - py, dz = c[2] - pz;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bd) { bd = d; best = o / 9; }
        }
        return best;
    }

    /**
     * 自适应共面容差：按网格自身的三角形边长取，而不是按整个模型的尺寸。
     * 老代码用 modelRadius*1%，大直径薄板上 tol 可能比板厚还大，把上下表面
     * 直接合并成一个平面（这就是 3mm 读成 0.21 的另一半原因）。
     */
    public static float planeTol(float[] pos) {
        if (pos == null || pos.length < 9) return 1e-4f;
        int nt = pos.length / 9;
        int step = Math.max(1, nt / 256);
        double sum = 0;
        int cnt = 0;
        for (int t = 0; t < nt; t += step) {
            int o = t * 9;
            double e1 = Math.sqrt(sq(pos[o + 3] - pos[o]) + sq(pos[o + 4] - pos[o + 1])
                    + sq(pos[o + 5] - pos[o + 2]));
            double e2 = Math.sqrt(sq(pos[o + 6] - pos[o + 3]) + sq(pos[o + 7] - pos[o + 4])
                    + sq(pos[o + 8] - pos[o + 5]));
            sum += (e1 + e2) * 0.5;
            cnt++;
        }
        double avg = cnt > 0 ? sum / cnt : 1;
        return (float) Math.max(avg * 0.06, 1e-6);
    }

    private static double sq(double v) { return v * v; }

    /**
     * 以「命中的那个三角形」为种子聚合平面：只收同向（dot>0.995）且共面的面片。
     * 用 dot 而不是 |dot|，上表面(+Z)与下表面(-Z)不会被混成一张平面。
     */
    public static Plane planeFromTri(float[] pos, int seedTri, float tol) {
        int nt = pos == null ? 0 : pos.length / 9;
        if (seedTri < 0 || seedTri >= nt) return null;
        float[] n0 = triNormal(pos, seedTri);
        float[] c0 = triCenter(pos, seedTri);
        double wnx = 0, wny = 0, wnz = 0, wcx = 0, wcy = 0, wcz = 0, area = 0;
        int tris = 0;
        for (int t = 0; t < nt; t++) {
            float[] n = triNormal(pos, t);
            double dot = n[0] * n0[0] + n[1] * n0[1] + n[2] * n0[2];
            if (dot < 0.995) continue;
            float[] g = triCenter(pos, t);
            double d = (g[0] - c0[0]) * n0[0] + (g[1] - c0[1]) * n0[1] + (g[2] - c0[2]) * n0[2];
            if (Math.abs(d) > tol) continue;
            double a = triArea(pos, t);
            wnx += n[0] * a; wny += n[1] * a; wnz += n[2] * a;
            wcx += g[0] * a; wcy += g[1] * a; wcz += g[2] * a;
            area += a; tris++;
        }
        if (tris == 0 || area < 1e-12) return null;
        Plane r = new Plane();
        double l = Math.sqrt(wnx * wnx + wny * wny + wnz * wnz);
        r.nx = (float) (wnx / l); r.ny = (float) (wny / l); r.nz = (float) (wnz / l);
        r.cx = (float) (wcx / area); r.cy = (float) (wcy / area); r.cz = (float) (wcz / area);
        r.area = (float) area; r.tris = tris;
        return r;
    }

    /** 种子处是不是一张平面（邻域内同向法线的面积占比）。 */
    public static boolean planarAt(float[] pos, int seedTri, float searchR) {
        int nt = pos == null ? 0 : pos.length / 9;
        if (seedTri < 0 || seedTri >= nt) return false;
        float[] n0 = triNormal(pos, seedTri);
        float[] c0 = triCenter(pos, seedTri);
        double r2 = (double) searchR * searchR;
        double same = 0, all = 0;
        for (int t = 0; t < nt; t++) {
            float[] g = triCenter(pos, t);
            double dx = g[0] - c0[0], dy = g[1] - c0[1], dz = g[2] - c0[2];
            if (dx * dx + dy * dy + dz * dz > r2) continue;
            double a = triArea(pos, t);
            all += a;
            float[] n = triNormal(pos, t);
            if (n[0] * n0[0] + n[1] * n0[1] + n[2] * n0[2] > 0.995) same += a;
        }
        return all > 0 && same / all > 0.6;
    }

    /**
     * 「自动测厚」：沿参考面法线正反两侧，各找**最近的一张显著平行平面**，
     * 返回距离较小的那张。用户点到看得见的上表面就够了，不必去点被挡住的下表面。
     * 台阶件会返回最近那层台阶，符合「当前这一片的厚度」的直觉。
     */
    public static Plane oppositePlane(float[] pos, Plane ref, float tol, float maxDist) {
        if (pos == null || ref == null || !ref.ok()) return null;
        int nt = pos.length / 9;
        double step = Math.max(tol * 2, maxDist * 0.001);
        // 按 d 分箱：同一次料厚的所有面片落在同一个箱里
        java.util.HashMap<Long, double[]> bins = new java.util.HashMap<>();
        for (int t = 0; t < nt; t++) {
            float[] n = triNormal(pos, t);
            double dot = n[0] * ref.nx + n[1] * ref.ny + n[2] * ref.nz;
            if (Math.abs(dot) < 0.98) continue;
            float[] g = triCenter(pos, t);
            double d = (g[0] - ref.cx) * ref.nx + (g[1] - ref.cy) * ref.ny
                    + (g[2] - ref.cz) * ref.nz;
            if (Math.abs(d) < tol * 2 || Math.abs(d) > maxDist) continue;
            long key = Math.round(d / step);
            double[] acc = bins.get(key);
            if (acc == null) { acc = new double[6]; bins.put(key, acc); } // cx,cy,cz,d,area,tris
            double a = triArea(pos, t);
            acc[0] += g[0] * a; acc[1] += g[1] * a; acc[2] += g[2] * a;
            acc[3] += d * a; acc[4] += a; acc[5] += 1;
        }
        // 显著簇：面积至少是参考面的 8%，且不少于 3 个面片
        double minArea = Math.max(ref.area * 0.08, 1e-9);
        double bestAbs = Double.MAX_VALUE;
        double[] chosen = null;
        for (double[] acc : bins.values()) {
            if (acc[4] < minArea || acc[5] < 3) continue;
            double d = acc[3] / acc[4];
            if (Math.abs(d) < bestAbs) { bestAbs = Math.abs(d); chosen = acc; }
        }
        if (chosen == null) return null;
        Plane r = new Plane();
        r.nx = ref.nx; r.ny = ref.ny; r.nz = ref.nz;
        r.cx = (float) (chosen[0] / chosen[4]);
        r.cy = (float) (chosen[1] / chosen[4]);
        r.cz = (float) (chosen[2] / chosen[4]);
        r.area = (float) chosen[4];
        r.tris = (int) chosen[5];
        return r;
    }

    /** 自由圆最小二乘（Kåsa）：输入投影平面上的点，返回 {cx, cy, r, rms}；失败返回 null。 */
    private static double[] fitCircleFree(double[] x, double[] y, double[] w, int n) {
        if (n < 6) return null;
        double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0, sxz = 0, syz = 0, sz = 0, sw = 0;
        for (int i = 0; i < n; i++) {
            double xi = x[i], yi = y[i], wi = w[i];
            double z = xi * xi + yi * yi;
            sx += wi * xi; sy += wi * yi; sxx += wi * xi * xi; sxy += wi * xi * yi;
            syy += wi * yi * yi; sxz += wi * xi * z; syz += wi * yi * z;
            sz += wi * z; sw += wi;
        }
        // 解 [Σx² Σxy Σx; Σxy Σy² Σy; Σx Σy Σw] · [d,e,f] = -[Σxz, Σyz, Σz]
        double[][] a = {{sxx, sxy, sx}, {sxy, syy, sy}, {sx, sy, sw}};
        double[] b = {-sxz, -syz, -sz};
        double[] sol = solve3(a, b);
        if (sol == null) return null;
        double d = sol[0], e = sol[1], f = sol[2];
        double r2 = d * d / 4 + e * e / 4 - f;
        if (!(r2 > 0)) return null;
        double r = Math.sqrt(r2), cx = -d / 2, cy = -e / 2;
        double err = 0;
        for (int i = 0; i < n; i++) {
            double dd = Math.hypot(x[i] - cx, y[i] - cy) - r;
            err += w[i] * dd * dd;
        }
        return new double[]{cx, cy, r, Math.sqrt(err / sw)};
    }

    private static double[] cross(double ax, double ay, double az,
                                  double bx, double by, double bz) {
        return new double[]{ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx};
    }

    /**
     * 鲁棒圆柱拟合：只用几何法线。
     * 1) 邻域三角形法线做面积加权协方差 → 最小特征向量即轴向（圆柱面法线共面）；
     * 2) 邻域面心投到垂直于轴的平面 → 自由圆拟合（圆心、半径一起解）；
     * 3) 全网格验证同半径、法线垂直轴的环带覆盖；
     * 4) 无「参考法线」「定点圆」「半径差 18%」之类的硬门槛。
     */
    public static Cylinder fitCylinderRobust(float[] pos, int seedTri, float searchR) {
        int nt = pos == null ? 0 : pos.length / 9;
        if (seedTri < 0 || seedTri >= nt || nt < 12) return null;
        lastRobustReject = "";
        // 多尺度：小邻域只含一段干净的孔壁弧，大邻域能覆盖整圈。
        // 每级都是「局部定轴/粗半径 → 全网格同半径环带精修 → 残差验证」，
        // 任一级通过即返回，避免把邻近的其它圆柱面（台阶/外圆）混进拟合。
        float[] scales = {0.75f, 1.25f, 2.0f, 3.2f, 0.45f};
        for (float k : scales) {
            Cylinder c = tryCylinderScale(pos, seedTri, Math.max(searchR * k, 1e-5), false);
            if (c != null) return c;
        }
        // v1.6.5 清单3：严格路径（要求近似整圈覆盖）全部失败后，追加「局部弧段」轮次。
        // 真机上的半圆孔、网格被切碎、同轴圆柱被切成互不相连的多段时，环带只覆盖
        // 一小段圆弧，严格判据 bins<8 / sup<12 会误杀。这里放宽覆盖要求但仍保留
        // 半径一致性与残差判据，避免把平面 / 非圆孔硬凑成一个圆。
        String strictReject = lastRobustReject;
        float[] arcScales = {1.25f, 2.0f, 0.75f};
        for (float k : arcScales) {
            Cylinder c = tryCylinderScale(pos, seedTri, Math.max(searchR * k, 1e-5), true);
            if (c != null) return c;
       
        }
        lastRobustReject = strictReject.isEmpty() ? lastRobustReject : strictReject;
        return null;
    }

    /**
     * @param relaxed false=严格（需近似整圈环带）；true=局部弧段（半圆孔 / 破碎网格 / 多段圆柱）。
     */
    private static Cylinder tryCylinderScale(float[] pos, int seedTri, double R, boolean relaxed) {
        int nt = pos.length / 9;
        float[] n0 = triNormal(pos, seedTri);
        float[] c0 = triCenter(pos, seedTri);
        double R2 = R * R;
        double[][] cov = new double[3][3];
        int[] near = new int[nt];
        int nc = 0;
        double nearArea = 0;
        for (int t = 0; t < nt; t++) {
            float[] g = triCenter(pos, t);
            double dx = g[0] - c0[0], dy = g[1] - c0[1], dz = g[2] - c0[2];
            if (dx * dx + dy * dy + dz * dz > R2) continue;
            float[] n = triNormal(pos, t);
            // 排除端面（法线与种子接近垂直），保留同侧 / 邻侧的圆柱弧
            if (n[0] * n0[0] + n[1] * n0[1] + n[2] * n0[2] < 0.20) continue;
            double a = triArea(pos, t);
            cov[0][0] += a * n[0] * n[0]; cov[0][1] += a * n[0] * n[1]; cov[0][2] += a * n[0] * n[2];
            cov[1][1] += a * n[1] * n[1]; cov[1][2] += a * n[1] * n[2];
            cov[2][2] += a * n[2] * n[2];
            nearArea += a;
            near[nc++] = t;
        }
        int minNear = relaxed ? 4 : 6;
        if (nc < minNear || nearArea < 1e-12) { lastRobustReject = "邻域面片不足"; return null; }
        cov[1][0] = cov[0][1]; cov[2][0] = cov[0][2]; cov[2][1] = cov[1][2];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) cov[i][j] /= nearArea;
        double[][] vec = new double[3][3];
        double[] eig = jacobi3(cov, vec);
        int minCol = 0;
        if (eig[1] < eig[minCol]) minCol = 1;
        if (eig[2] < eig[minCol]) minCol = 2;
        double ax = vec[0][minCol], ay = vec[1][minCol], az = vec[2][minCol];
        double al = Math.sqrt(ax * ax + ay * ay + az * az);
        if (al < 1e-9) { lastRobustReject = "轴向退化"; return null; }
        ax /= al; ay /= al; az /= al;
        // 平面判据：法线只集中在一个方向上时，另外两个特征值都接近 0
        double maxEig = Math.max(eig[0], Math.max(eig[1], eig[2]));
        double midEig = eig[0] + eig[1] + eig[2] - maxEig - eig[minCol];
        if (midEig < maxEig * 0.01) { lastRobustReject = "该处是平面，不是圆柱面"; return null; }

        double[] u = ortho(ax, ay, az);
        double[] v = cross(ax, ay, az, u[0], u[1], u[2]);
        // 用三角形的**顶点**投影拟合：顶点落在真圆上，面心落在弦中点会系统性偏小
        // （N=16 的多边形会把 Ø20 读成 Ø19.66）。
        double[] xs = new double[nc * 3], ys = new double[nc * 3], ws = new double[nc * 3];
        int m = 0;
        for (int i = 0; i < nc; i++) {
            int o = near[i] * 9;
            double w = Math.max(triArea(pos, near[i]) / 3.0, 1e-9);
            for (int k = 0; k < 3; k++) {
                float x = pos[o + k * 3], y = pos[o + k * 3 + 1], z = pos[o + k * 3 + 2];
                xs[m] = x * u[0] + y * u[1] + z * u[2];
                ys[m] = x * v[0] + y * v[1] + z * v[2];
                ws[m] = w; m++;
            }
        }
        double[] fit = fitCircleFree(xs, ys, ws, m);
        if (fit == null) { lastRobustReject = "局部圆拟合无解"; return null; }
        double rad0 = fit[2];
        if (!(rad0 > 0) || fit[3] > rad0 * 0.10) {
            lastRobustReject = String.format(java.util.Locale.US,
                    "局部圆残差过大 r=%.3f rms=%.3f", rad0, fit[3]);
            return null;
        }

        // ---- 全网格同半径环带精修：轴不变，把所有同半径的圆柱点收齐再解自由圆 ----
        double gx = fit[0], gy = fit[1];
        double cx0 = gx * u[0] + gy * v[0], cy0 = gx * u[1] + gy * v[1], cz0 = gx * u[2] + gy * v[2];
        // 局部弧段轮次稍放宽同半径环带容差，把被切碎 / 断开的孔壁片段收齐
        double pickR = Math.max(rad0 * (relaxed ? 0.30 : 0.22), planeTol(pos) * 2);
        boolean[] ab = new boolean[72];
        int bins = 0, sup = 0;
        double supArea = 0, lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE, tAcc = 0;
        int cap = Math.min(nt * 3, 60000);
        double[] rx = new double[cap], ry = new double[cap], rw = new double[cap];
        int rm = 0;
        for (int t = 0; t < nt; t++) {
            float[] n = triNormal(pos, t);
            if (Math.abs(n[0] * ax + n[1] * ay + n[2] * az) > 0.40) continue;
            int o = t * 9;
            double area = triArea(pos, t);
            boolean hit = false;
            double qa = 0, qb = 0;
            for (int k = 0; k < 3; k++) {
                float x = pos[o + k * 3], y = pos[o + k * 3 + 1], z = pos[o + k * 3 + 2];
                double tt = (x - cx0) * ax + (y - cy0) * ay + (z - cz0) * az;
                double qx = x - cx0 - tt * ax, qy = y - cy0 - tt * ay, qz = z - cz0 - tt * az;
                double rr = Math.sqrt(qx * qx + qy * qy + qz * qz);
                if (Math.abs(rr - rad0) > pickR) continue;
                hit = true;
                qa = qx * u[0] + qy * u[1] + qz * u[2];
                qb = qx * v[0] + qy * v[1] + qz * v[2];
                if (rm < cap) { rx[rm] = qa; ry[rm] = qb; rw[rm] = area / 3.0; rm++; }
                if (tt < lo) lo = tt; if (tt > hi) hi = tt;
            }
            if (!hit) continue;
            sup++; supArea += area; tAcc += 0;
            int b = (int) Math.floor((Math.atan2(qb, qa) + Math.PI) / (2 * Math.PI) * 72.0);
            if (b < 0) b = 0; if (b > 71) b = 71;
            if (!ab[b]) { ab[b] = true; bins++; }
        }
        int minSup = relaxed ? 5 : 12, minBins = relaxed ? 3 : 8, minPts = relaxed ? 12 : 24;
        if (sup < minSup || bins < minBins || rm < minPts) {
            lastRobustReject = String.format(java.util.Locale.US,
                    "支撑不足 sup=%d bins=%d pts=%d", sup, bins, rm);
            return null;
        }
        double[] refit = fitCircleFree(rx, ry, rw, rm);
        if (refit == null) { lastRobustReject = "全局精修无解"; return null; }
        double rad = refit[2], rms = refit[3];
        // 局部弧段轮次：残差判据收紧，避免「只覆盖一小段圆弧」时把非圆轮廓硬凑成圆
        double rmsLimit = relaxed ? rad * 0.035 : rad * 0.05;
        if (!(rad > 0) || rms > rmsLimit) {
            lastRobustReject = String.format(java.util.Locale.US,
                    "全局圆残差过大 r=%.3f rms=%.3f", rad, rms);
            return null;
        }
        double consistency = relaxed ? rad0 * 0.20 : rad0 * 0.35;
        if (Math.abs(rad - rad0) > consistency) {
            lastRobustReject = "局部与全局半径不一致（可能不是圆柱面）";
            return null;
        }
        Cylinder c = new Cylinder();
        c.arcDeg = Math.min(360f, (float) bins * 5f);   // 72 格 × 5° = 360°
        double cu = refit[0], cv = refit[1];
        c.cx = (float) (cx0 + cu * u[0] + cv * v[0]);
        c.cy = (float) (cy0 + cu * u[1] + cv * v[1]);
        c.cz = (float) (cz0 + cu * u[2] + cv * v[2]);
        c.ax = (float) ax; c.ay = (float) ay; c.az = (float) az;
        c.radius = (float) rad;
        c.rms = (float) rms;
        c.length = hi > lo ? (float) (hi - lo) : 0f;
        c.inliers = sup;
        lastRobustReject = "";
        return c;
    }

    private static String lastRobustReject = "";
    public static String lastRobustRejectReason() { return lastRobustReject; }

    /**
     * 点在端面上时，反推同轴圆柱面（孔壁 / 外圆）的直径。
     * 端面法线就是轴；所有法线垂直于该轴的三角形面心构成一个或几个环带，
     * 用直方图找出离种子最近的环带，再做自由圆精修。
     */
    public static Cylinder circleFromPlaneSeed(float[] pos, int seedTri, float searchR) {
        return circleFromPlaneSeed(pos, seedTri, searchR, false);
    }

    /** v1.6.5：relaxed=true 时放宽角度覆盖，用于半圆孔 / 破碎网格 / 多段圆柱的端面反推。 */
    public static Cylinder circleFromPlaneSeed(float[] pos, int seedTri, float searchR,
                                               boolean relaxed) {
        int nt = pos == null ? 0 : pos.length / 9;
        if (seedTri < 0 || seedTri >= nt || nt < 12) return null;
        float[] a = triNormal(pos, seedTri);
        float[] c0 = triCenter(pos, seedTri);
        double[] u = ortho(a[0], a[1], a[2]);
        double[] v = cross(a[0], a[1], a[2], u[0], u[1], u[2]);
        double maxDist = Math.max(searchR * 6, 1e-5);
        // 收集环带候选点
        int cap = Math.min(nt, 20000);
        double[] px = new double[cap], py = new double[cap], pw = new double[cap], pr = new double[cap];
        int m = 0;
        double seedR = Math.hypot(c0[0] * u[0] + c0[1] * u[1] + c0[2] * u[2],
                c0[0] * v[0] + c0[1] * v[1] + c0[2] * v[2]);
        for (int t = 0; t < nt && m < cap; t++) {
            float[] n = triNormal(pos, t);
            if (Math.abs(n[0] * a[0] + n[1] * a[1] + n[2] * a[2]) > 0.35) continue;
            float[] g = triCenter(pos, t);
            double x = g[0] * u[0] + g[1] * u[1] + g[2] * u[2];
            double y = g[0] * v[0] + g[1] * v[1] + g[2] * v[2];
            double r = Math.hypot(x, y);
            if (r > maxDist) continue;
            px[m] = x; py[m] = y; pw[m] = Math.max(triArea(pos, t), 1e-9); pr[m] = r; m++;
        }
        if (m < (relaxed ? 8 : 12)) return null;
        // 直方图找环带峰值（以种子半径附近的峰优先，避免选到远处的大外圆）
        double bin = Math.max(planeTol(pos) * 4, maxDist * 0.002);
        java.util.HashMap<Long, int[]> hist = new java.util.HashMap<>();
        for (int i = 0; i < m; i++) {
            long k = Math.round(pr[i] / bin);
            int[] acc = hist.get(k);
            if (acc == null) { acc = new int[1]; hist.put(k, acc); }
            acc[0]++;
        }
        double bestKey = -1, bestR = Double.MAX_VALUE;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (java.util.Map.Entry<Long, int[]> en : hist.entrySet()) {
            int cnt = en.getValue()[0];
            if (cnt < 8) continue;
            double rr = en.getKey() * bin;
            if (rr < maxDist * 0.02) continue;          // 排除中心噪声点凑出的极小环
            // 「孔径」指内孔：同轴有多个环带（内孔 / 凸台 / 外圆）时取半径最小的
            // 那个显著环带。种子点靠近内圈时仍然优先内孔，符合工程图读数习惯。
            double score = -rr;
            if (score > bestScore + 1e-9
                    || (Math.abs(score - bestScore) < 1e-9 && rr < bestR)) {
                bestScore = score; bestKey = en.getKey(); bestR = rr;
            }
        }
        if (bestKey < 0) return null;
        double targetR = bestKey * bin;
        double selTol = Math.max(targetR * 0.09, bin * 2);
        // 用三角形顶点拟合（顶点在真圆上，比面心准），同时记录轴向范围
        int cap2 = Math.min(nt * 3, 60000);
        double[] xs = new double[cap2], ys = new double[cap2], ws = new double[cap2];
        int k = 0;
        double lo = Double.MAX_VALUE, hi = -Double.MAX_VALUE;
        for (int t = 0; t < nt && k < cap2 - 3; t++) {
            float[] n = triNormal(pos, t);
            if (Math.abs(n[0] * a[0] + n[1] * a[1] + n[2] * a[2]) > 0.35) continue;
            float[] g = triCenter(pos, t);
            double xg = g[0] * u[0] + g[1] * u[1] + g[2] * u[2];
            double yg = g[0] * v[0] + g[1] * v[1] + g[2] * v[2];
            if (Math.abs(Math.hypot(xg, yg) - targetR) > selTol) continue;
            int o = t * 9;
            double w = Math.max(triArea(pos, t) / 3.0, 1e-9);
            for (int j = 0; j < 3; j++) {
                float x = pos[o + j * 3], y = pos[o + j * 3 + 1], z = pos[o + j * 3 + 2];
                xs[k] = x * u[0] + y * u[1] + z * u[2];
                ys[k] = x * v[0] + y * v[1] + z * v[2];
                ws[k] = w; k++;
                double tt = x * a[0] + y * a[1] + z * a[2];
                if (tt < lo) lo = tt; if (tt > hi) hi = tt;
            }
        }
        if (k < (relaxed ? 8 : 12)) return null;
        double[] fit = fitCircleFree(xs, ys, ws, k);
        if (fit == null) return null;
        double rad = fit[2], rms = fit[3];
        if (!(rad > 0) || rms > rad * (relaxed ? 0.035 : 0.05)) return null;
        // 角度覆盖
        boolean[] ab = new boolean[72];
        int bins = 0;
        for (int i = 0; i < k; i++) {
            int b = (int) Math.floor((Math.atan2(ys[i] - fit[1], xs[i] - fit[0]) + Math.PI)
                    / (2 * Math.PI) * 72.0);
            if (b < 0) b = 0; if (b > 71) b = 71;
            if (!ab[b]) { ab[b] = true; bins++; }
        }
        if (bins < (relaxed ? 3 : 8)) return null;
        Cylinder c = new Cylinder();
        c.arcDeg = Math.min(360f, (float) bins * 5f);
        c.cx = (float) (fit[0] * u[0] + fit[1] * v[0]);
        c.cy = (float) (fit[0] * u[1] + fit[1] * v[1]);
        c.cz = (float) (fit[0] * u[2] + fit[1] * v[2]);
        c.ax = a[0]; c.ay = a[1]; c.az = a[2];
        c.radius = (float) rad; c.rms = (float) rms;
        c.inliers = k / 3;
        c.length = hi > lo ? (float) (hi - lo) : 0f;
        return c;
    }

    // ================= 壁厚（射线法） =================

    /**
     * 壁厚：从表面点沿「材料内部」（-法线）方向打一条射线，取最近的对侧交点距离。
     *
     * @param pos  三角形顶点数组（每 9 个数一个三角形）
     * @param maxT 最大搜索距离，超过即认为不是实体壁（返回 NaN）
     */
    public static float thickness(float[] pos, float px, float py, float pz,
                                  float nx, float ny, float nz, float maxT) {
        if (pos == null || pos.length < 9) return Float.NaN;
        double l = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (l < 1e-9 || !(maxT > 0)) return Float.NaN;
        double dx = -nx / l, dy = -ny / l, dz = -nz / l;
        double eps = Math.max(maxT * 1e-4, 1e-6);
        // 起点就取表面点本身：沿射线平移会让读数系统性少掉那一点点（壁厚 5 读成 4.99）
        double ox = px, oy = py, oz = pz;
        double best = Double.MAX_VALUE;
        for (int i = 0; i + 8 < pos.length; i += 9) {
            double t = rayTri(ox, oy, oz, dx, dy, dz,
                    pos[i], pos[i + 1], pos[i + 2],
                    pos[i + 3], pos[i + 4], pos[i + 5],
                    pos[i + 6], pos[i + 7], pos[i + 8]);
            if (t > eps && t < best && t <= maxT) best = t;
        }
        return best == Double.MAX_VALUE ? Float.NaN : (float) best;
    }

    /** Möller–Trumbore；返回 t（沿射线距离），未命中返回 -1。 */
    private static double rayTri(double ox, double oy, double oz,
                                 double dx, double dy, double dz,
                                 double ax, double ay, double az,
                                 double bx, double by, double bz,
                                 double cx, double cy, double cz) {
        double e1x = bx - ax, e1y = by - ay, e1z = bz - az;
        double e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
        double px = dy * e2z - dz * e2y;
        double py = dz * e2x - dx * e2z;
        double pz = dx * e2y - dy * e2x;
        double det = e1x * px + e1y * py + e1z * pz;
        if (Math.abs(det) < 1e-12) return -1;
        double inv = 1.0 / det;
        double tx = ox - ax, ty = oy - ay, tz = oz - az;
        double u = (tx * px + ty * py + tz * pz) * inv;
        if (u < -1e-6 || u > 1 + 1e-6) return -1;
        double qx = ty * e1z - tz * e1y;
        double qy = tz * e1x - tx * e1z;
        double qz = tx * e1y - ty * e1x;
        double v = (dx * qx + dy * qy + dz * qz) * inv;
        if (v < -1e-6 || u + v > 1 + 1e-6) return -1;
        return (e2x * qx + e2y * qy + e2z * qz) * inv;
    }

    // ================= 3×3 对称矩阵 =================

    /** Jacobi 特征分解：a 原地对角化，vec 返回按列排列的特征向量；返回特征值。 */
    public static double[] jacobi3(double[][] a, double[][] vec) {
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) vec[i][j] = (i == j) ? 1 : 0;
        }
        for (int sweep = 0; sweep < 50; sweep++) {
            double off = Math.abs(a[0][1]) + Math.abs(a[0][2]) + Math.abs(a[1][2]);
            if (off < 1e-14) break;
            for (int p = 0; p < 2; p++) {
                for (int q = p + 1; q < 3; q++) {
                    if (Math.abs(a[p][q]) < 1e-18) continue;
                    double app = a[p][p], aqq = a[q][q], apq = a[p][q];
                    double theta = (aqq - app) / (2 * apq);
                    double t = (theta >= 0 ? 1 : -1) / (Math.abs(theta) + Math.sqrt(theta * theta + 1));
                    double c = 1 / Math.sqrt(t * t + 1);
                    double s = t * c;
                    // A <- Jᵀ A J：p/q 对角元与其余行列精确更新，不依赖更新顺序
                    a[p][p] = c * c * app - 2 * s * c * apq + s * s * aqq;
                    a[q][q] = s * s * app + 2 * s * c * apq + c * c * aqq;
                    a[p][q] = 0;
                    a[q][p] = 0;
                    for (int k = 0; k < 3; k++) {
                        if (k == p || k == q) continue;
                        double akp = a[k][p], akq = a[k][q];
                        a[k][p] = c * akp - s * akq;
                        a[p][k] = a[k][p];
                        a[k][q] = s * akp + c * akq;
                        a[q][k] = a[k][q];
                    }
                    for (int k = 0; k < 3; k++) {
                        double vkp = vec[k][p], vkq = vec[k][q];
                        vec[k][p] = c * vkp - s * vkq;
                        vec[k][q] = s * vkp + c * vkq;
                    }
                }
            }
        }
        return new double[]{a[0][0], a[1][1], a[2][2]};
    }

    /** 3×3 线性方程组（Cramer）；奇异返回 null。 */
    static double[] solve3(double[][] a, double[] b) {
        double det = det3(a);
        if (Math.abs(det) < 1e-18) return null;
        double[] out = new double[3];
        for (int k = 0; k < 3; k++) {
            double[][] m = new double[3][3];
            for (int i = 0; i < 3; i++) {
                for (int j = 0; j < 3; j++) m[i][j] = (j == k) ? b[i] : a[i][j];
            }
            out[k] = det3(m) / det;
        }
        return out;
    }

    private static double det3(double[][] m) {
        return m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
    }

    // ================= 垂直距离（v1.6.4） =================

    /**
     * 「垂直距离」结果：两点连线沿模型竖直轴（up）的投影距离，
     * 另给垂直于 up 的水平投影、空间直线距离与三轴分量。
     *
     * <p>刻意不依赖任何法线 / 平面 / 圆柱拟合——纯坐标差，只要两点分别取自
     * 上下两个面，就必定读出真实板厚，不会出现「拟合失败 / 读成 0.21」的情况。
     */
    public static final class Vertical {
        public double vertical;      // |Δup|：垂直（高度）距离
        public double horizontal;    // 水平投影距离
        public double straight;      // 空间直线距离
        public double dx, dy, dz;    // 三轴分量
    }

    /** 竖直轴索引：STL / STEP / AMF 为 Z-up(2)，glTF / OBJ / VRML / X3D / Collada 为 Y-up(1)。 */
    public static int upAxis(boolean zUp) { return zUp ? 2 : 1; }

    /** 两点垂直距离与参考分量（upAxis 由 {@link #upAxis(boolean)} 得到）。 */
    public static Vertical verticalDistance(float[] a, float[] b, int upAxis) {
        if (a == null || b == null || a.length < 3 || b.length < 3) return null;
        int u = (upAxis < 0 || upAxis > 2) ? 2 : upAxis;
        Vertical r = new Vertical();
        r.dx = b[0] - a[0];
        r.dy = b[1] - a[1];
        r.dz = b[2] - a[2];
        double d2 = r.dx * r.dx + r.dy * r.dy + r.dz * r.dz;
        r.straight = Math.sqrt(d2);
        double up = u == 0 ? r.dx : u == 1 ? r.dy : r.dz;
        r.vertical = Math.abs(up);
        r.horizontal = Math.sqrt(Math.max(0.0, d2 - up * up));
        return r;
    }

    /**
     * 竖直尺寸线两端点（模型坐标）：从 a 出发沿 up 轴走到 b 的高度。
     * 返回 [a.xyz, a'.xyz] 共 6 个数，|a→a'| 恰等于垂直距离。
     */
    public static float[] verticalSeg(float[] a, float[] b, int upAxis) {
        if (a == null || b == null || a.length < 3 || b.length < 3) return null;
        int u = (upAxis < 0 || upAxis > 2) ? 2 : upAxis;
        float[] q = a.clone();
        q[u] = b[u];
        return new float[]{a[0], a[1], a[2], q[0], q[1], q[2]};
    }

    // ================= 点到线距离（v1.6.5 · 纯坐标几何） =================

    /** 点到直线 / 线段距离结果。全部由坐标差算出，不依赖法线、平面或圆柱拟合。 */
    public static final class PointLine {
        public double lineDist;      // 点到无限直线的垂直距离
        public double segDist;       // 点到线段的最短距离（垂足落在线段外时取端点）
        public double[] foot;        // 直线垂足
        public double[] segFoot;     // 线段最近点
        public double t;             // 垂足参数：0..1 表示落在线段内
        public boolean inside;       // 垂足是否落在线段内
        public double pa, pb;        // 待测点到两端点的距离
        public double abLen;         // 基准线段长度
    }

    /**
     * 点到线距离：a、b 定义基准直线（同时给出线段结果），p 为待测点。
     * 退化（a≈b）返回 null。
     */
    public static PointLine pointLine(float[] a, float[] b, float[] p) {
        if (a == null || b == null || p == null
                || a.length < 3 || b.length < 3 || p.length < 3) return null;
        double ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
        double L2 = ux * ux + uy * uy + uz * uz;
        if (L2 < 1e-16) return null;
        double wx = p[0] - a[0], wy = p[1] - a[1], wz = p[2] - a[2];
        double t = (wx * ux + wy * uy + wz * uz) / L2;
        double fx = a[0] + t * ux, fy = a[1] + t * uy, fz = a[2] + t * uz;
        double rx = p[0] - fx, ry = p[1] - fy, rz = p[2] - fz;
        double tc = Math.max(0.0, Math.min(1.0, t));
        double sx = a[0] + tc * ux, sy = a[1] + tc * uy, sz = a[2] + tc * uz;
        PointLine r = new PointLine();
        r.lineDist = Math.sqrt(rx * rx + ry * ry + rz * rz);
        r.segDist = Math.sqrt(sq(p[0] - sx) + sq(p[1] - sy) + sq(p[2] - sz));
        r.foot = new double[]{fx, fy, fz};
        r.segFoot = new double[]{sx, sy, sz};
        r.t = t;
        r.inside = t >= 0.0 && t <= 1.0;
        r.pa = Math.sqrt(sq(wx) + sq(wy) + sq(wz));
        r.pb = Math.sqrt(sq(p[0] - b[0]) + sq(p[1] - b[1]) + sq(p[2] - b[2]));
        r.abLen = Math.sqrt(L2);
        return r;
    }

    // ============ 任意方向垂直距离：三点定面 + 点到面（v1.6.5 · 纯坐标几何） ============

    /** 三点定面的点面距结果。法线方向完全由用户取的三点决定，因此支持任意倾斜方向。 */
    public static final class PlanePt {
        public double dist;         // 待测点到平面的垂直距离（绝对值）
        public double[] foot;       // 平面上的垂足
        public double[] normal;     // 单位法线
        public double tiltDeg;      // 法线与模型竖直轴的夹角（度，取锐角）
        public double upProj;       // 待测点相对第一点沿竖直轴的投影（对比「垂距」）
        public double straight;     // 待测点到三点形心的空间直线距离
        public double dx, dy, dz;   // 待测点相对第一点的三轴分量
        public double area2;        // 三点张成的平行四边形面积（判断共线）
    }

    /**
     * 任意方向垂直距离：a、b、c 三点确定参考平面（叉积求法线），p 为待测点。
     * 刻意不使用网格法线 / 平面聚合 / 圆柱拟合——倾斜、横放、任意朝向的板件
     * 只要在同一面上取三点、在另一面取一点，就必定读出真实厚度。
     * 三点共线（面积过小）返回 null。
     */
    public static PlanePt planePoint(float[] a, float[] b, float[] c, float[] p, int upAxis) {
        if (a == null || b == null || c == null || p == null) return null;
        double ux = b[0] - a[0], uy = b[1] - a[1], uz = b[2] - a[2];
        double vx = c[0] - a[0], vy = c[1] - a[1], vz = c[2] - a[2];
        double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
        double area2 = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (area2 < 1e-12) return null;
        nx /= area2; ny /= area2; nz /= area2;
        double wx = p[0] - a[0], wy = p[1] - a[1], wz = p[2] - a[2];
        double d = wx * nx + wy * ny + wz * nz;
        double fx = p[0] - d * nx, fy = p[1] - d * ny, fz = p[2] - d * nz;
        int u = (upAxis < 0 || upAxis > 2) ? 2 : upAxis;
        double up = u == 0 ? nx : u == 1 ? ny : nz;
        double upProj = u == 0 ? wx : u == 1 ? wy : wz;
        double gx = (a[0] + b[0] + c[0]) / 3.0;
        double gy = (a[1] + b[1] + c[1]) / 3.0;
        double gz = (a[2] + b[2] + c[2]) / 3.0;
        PlanePt r = new PlanePt();
        r.dist = Math.abs(d);
        r.foot = new double[]{fx, fy, fz};
        r.normal = new double[]{nx, ny, nz};
        r.tiltDeg = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, Math.abs(up)))));
        r.upProj = Math.abs(upProj);
        r.straight = Math.sqrt(sq(p[0] - gx) + sq(p[1] - gy) + sq(p[2] - gz));
        r.dx = wx; r.dy = wy; r.dz = wz;
        r.area2 = area2;
        return r;
    }

    /** 尺寸线端点（模型坐标）：从待测点 p 到垂足 foot，|p→foot| 恰等于测量结果。 */
    public static float[] footSeg(float[] p, double[] foot) {
        if (p == null || foot == null || foot.length < 3) return null;
        return new float[]{p[0], p[1], p[2],
                (float) foot[0], (float) foot[1], (float) foot[2]};
    }

    /** 两点直读距离（拟合失败时的兜底：读真实的两点空间距离，不产生拟合出来的数值）。 */
    public static double directDistance(float[] a, float[] b) {
        if (a == null || b == null || a.length < 3 || b.length < 3) return Double.NaN;
        return Math.sqrt(sq(b[0] - a[0]) + sq(b[1] - a[1]) + sq(b[2] - a[2]));
    }
}
