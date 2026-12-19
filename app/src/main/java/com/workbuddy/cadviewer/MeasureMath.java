package com.workbuddy.cadviewer;

/**
 * 3D 测量用的射线拾取数学（不依赖 Android API，便于 JVM 回归测试）。
 * 矩阵为 OpenGL 列主序 4x4。
 */
final class MeasureMath {

    private MeasureMath() {}

    /** 4x4 列主序矩阵乘列向量 (x,y,z,w)。 */
    static float[] xform(float[] m, float x, float y, float z, float w) {
        return new float[]{
                m[0] * x + m[4] * y + m[8] * z + m[12] * w,
                m[1] * x + m[5] * y + m[9] * z + m[13] * w,
                m[2] * x + m[6] * y + m[10] * z + m[14] * w,
                m[3] * x + m[7] * y + m[11] * z + m[15] * w};
    }

    /**
     * 4x4 列主序矩阵求逆（高斯-约当消元，输入按列主序，输出同为列主序）。
     * 奇异矩阵返回 null。纯 Java 实现，便于桌面 JVM 测试逆 MVP 反投影。
     */
    static float[] invert4(float[] m) {
        // 转成行主序 a[row][col]，并构造增广单位阵
        float[][] a = new float[4][8];
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) a[r][c] = m[c * 4 + r];
            a[r][4 + r] = 1f;
        }
        for (int col = 0; col < 4; col++) {
            int piv = col;
            float best = Math.abs(a[col][col]);
            for (int r = col + 1; r < 4; r++) {
                float v = Math.abs(a[r][col]);
                if (v > best) { best = v; piv = r; }
            }
            if (best < 1e-12f) return null;
            if (piv != col) { float[] t = a[piv]; a[piv] = a[col]; a[col] = t; }
            float d = a[col][col];
            for (int c = 0; c < 8; c++) a[col][c] /= d;
            for (int r = 0; r < 4; r++) {
                if (r == col) continue;
                float f = a[r][col];
                if (f == 0f) continue;
                for (int c = 0; c < 8; c++) a[r][c] -= f * a[col][c];
            }
        }
        float[] out = new float[16];
        for (int r = 0; r < 4; r++)
            for (int c = 0; c < 4; c++) out[c * 4 + r] = a[r][4 + c];
        return out;
    }

    /** 3 维向量归一化（原地）。 */
    static void normalize(float[] v) {
        float l = (float) Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        if (l > 1e-12f) { v[0] /= l; v[1] /= l; v[2] /= l; }
    }

    /** 双面 Möller–Trumbore：射线 ro+t*rd 与三角形求交，命中返回 t，否则 -1。 */
    static float rayTri(float[] ro, float[] rd,
                        float ax, float ay, float az,
                        float bx, float by, float bz,
                        float cx, float cy, float cz) {
        float e1x = bx - ax, e1y = by - ay, e1z = bz - az;
        float e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
        float px = rd[1] * e2z - rd[2] * e2y;
        float py = rd[2] * e2x - rd[0] * e2z;
        float pz = rd[0] * e2y - rd[1] * e2x;
        float det = e1x * px + e1y * py + e1z * pz;
        if (Math.abs(det) < 1e-12f) return -1f;
        float inv = 1f / det;
        float tx = ro[0] - ax, ty = ro[1] - ay, tz = ro[2] - az;
        float u = (tx * px + ty * py + tz * pz) * inv;
        if (u < -1e-6f || u > 1.000001f) return -1f;
        float qx = ty * e1z - tz * e1y;
        float qy = tz * e1x - tx * e1z;
        float qz = tx * e1y - ty * e1x;
        float v = (rd[0] * qx + rd[1] * qy + rd[2] * qz) * inv;
        if (v < -1e-6f || u + v > 1.000001f) return -1f;
        return (e2x * qx + e2y * qy + e2z * qz) * inv;
    }
}
