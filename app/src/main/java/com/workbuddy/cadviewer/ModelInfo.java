package com.workbuddy.cadviewer;

import java.util.Locale;

/**
 * 3D 模型统计（纯 Java，可 JVM 回归）：三角形数、包围盒尺寸、表面积、
 * 按散度定理估算的封闭体积。数值沿用模型原始单位，不假定 mm。
 */
public final class ModelInfo {

    private ModelInfo() {}

    public static String report(MeshParser.Mesh m) {
        if (m == null || m.positions == null || m.positions.length < 9) return "模型信息不可用";
        int tri = m.triangleCount();
        double area = 0.0, vol = 0.0;
        float[] p = m.positions;
        for (int i = 0; i + 8 < p.length; i += 9) {
            double ax = p[i], ay = p[i + 1], az = p[i + 2];
            double bx = p[i + 3], by = p[i + 4], bz = p[i + 5];
            double cx = p[i + 6], cy = p[i + 7], cz = p[i + 8];
            double ux = bx - ax, uy = by - ay, uz = bz - az;
            double vx = cx - ax, vy = cy - ay, vz = cz - az;
            double nx = uy * vz - uz * vy;
            double ny = uz * vx - ux * vz;
            double nz = ux * vy - uy * vx;
            area += 0.5 * Math.sqrt(nx * nx + ny * ny + nz * nz);
            vol += (ax * (by * cz - bz * cy)
                    + ay * (bz * cx - bx * cz)
                    + az * (bx * cy - by * cx)) / 6.0;
        }
        double dx = m.maxX - m.minX, dy = m.maxY - m.minY, dz = m.maxZ - m.minZ;
        return String.format(Locale.US,
                "三角形 %d · 顶点 %d\n包围盒 %.2f × %.2f × %.2f（模型单位）"
                        + "\n包围盒对角线 %.2f\n表面积 %.2f · 体积估值 %.2f"
                        + "\n坐标原点：模型包围盒中心%s",
                tri, p.length / 3, dx, dy, dz,
                Math.sqrt(dx * dx + dy * dy + dz * dz),
                area, Math.abs(vol),
                m.zUp ? "（Z 轴向上）" : "（Y 轴向上）");
    }
}
