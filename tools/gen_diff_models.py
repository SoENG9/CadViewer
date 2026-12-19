#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 3D 改版对比示例：同一块 100x60x10 的板，方孔从 20 改成 30。
两个文件只差孔尺寸，装上就能在「视图 → 对比」里直接看到内凹（蓝）的孔壁。"""

import struct
import sys

OUT_A = "app/src/main/assets/39_diff_a.stl"
OUT_B = "app/src/main/assets/40_diff_b.stl"

PLATE_X = 50.0     # 半宽
PLATE_Y = 30.0     # 半深
PLATE_Z = 10.0     # 厚


def quad(a, b, c, d):
    """四边形拆两个三角形（保持给定绕向）。"""
    return [(a, b, c), (a, c, d)]


def plate(hole):
    """带方形通孔的板：外框 + 内孔，上下表面各由 4 个梯形环带组成。"""
    ox, oy = PLATE_X, PLATE_Y
    hx = hy = hole
    z0, z1 = 0.0, PLATE_Z

    outer = [(-ox, -oy), (ox, -oy), (ox, oy), (-ox, oy)]
    inner = [(-hx, -hy), (hx, -hy), (hx, hy), (-hx, hy)]

    tris = []

    # 顶面环带（法线 +Z）：每段 外i,外i+1,内i+1,内i 按逆时针
    for i in range(4):
        j = (i + 1) % 4
        a = (outer[i][0], outer[i][1], z1)
        b = (outer[j][0], outer[j][1], z1)
        c = (inner[j][0], inner[j][1], z1)
        d = (inner[i][0], inner[i][1], z1)
        tris += quad(a, b, c, d)

    # 底面环带（法线 -Z，绕向反过来）
    for i in range(4):
        j = (i + 1) % 4
        a = (outer[i][0], outer[i][1], z0)
        b = (outer[j][0], outer[j][1], z0)
        c = (inner[j][0], inner[j][1], z0)
        d = (inner[i][0], inner[i][1], z0)
        tris += quad(a, d, c, b)

    # 外侧壁
    for i in range(4):
        j = (i + 1) % 4
        a = (outer[i][0], outer[i][1], z0)
        b = (outer[j][0], outer[j][1], z0)
        c = (outer[j][0], outer[j][1], z1)
        d = (outer[i][0], outer[i][1], z1)
        tris += quad(a, b, c, d)

    # 孔壁（法线朝孔内，绕向与外侧相反）
    for i in range(4):
        j = (i + 1) % 4
        a = (inner[i][0], inner[i][1], z0)
        b = (inner[j][0], inner[j][1], z0)
        c = (inner[j][0], inner[j][1], z1)
        d = (inner[i][0], inner[i][1], z1)
        tris += quad(a, d, c, b)

    return tris


def normal(t):
    (ax, ay, az), (bx, by, bz), (cx, cy, cz) = t
    ux, uy, uz = bx - ax, by - ay, bz - az
    vx, vy, vz = cx - ax, cy - ay, cz - az
    nx, ny, nz = uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx
    ln = (nx * nx + ny * ny + nz * nz) ** 0.5
    if ln < 1e-12:
        return 0.0, 0.0, 1.0
    return nx / ln, ny / ln, nz / ln


def write_stl(path, tris, name):
    with open(path, "w", encoding="ascii", newline="\n") as f:
        f.write("solid %s\n" % name)
        for t in tris:
            n = normal(t)
            f.write("  facet normal %.6f %.6f %.6f\n" % n)
            f.write("    outer loop\n")
            for p in t:
                f.write("      vertex %.6f %.6f %.6f\n" % p)
            f.write("    endloop\n")
            f.write("  endfacet\n")
        f.write("endsolid %s\n" % name)
    print("%s  %d 三角形" % (path, len(tris)))


def volume(tris):
    v = 0.0
    for a, b, c in tris:
        v += (a[0] * (b[1] * c[2] - b[2] * c[1])
              - a[1] * (b[0] * c[2] - b[2] * c[0])
              + a[2] * (b[0] * c[1] - b[1] * c[0])) / 6.0
    return abs(v)


def main():
    a = plate(10.0)   # 20x20 方孔
    b = plate(15.0)   # 30x30 方孔
    write_stl(OUT_A, a, "diff_v1_hole20")
    write_stl(OUT_B, b, "diff_v2_hole30")
    print("体积 A = %.2f  B = %.2f  差 = %.2f"
          % (volume(a), volume(b), volume(a) - volume(b)))
    # 理论值：外框体积 - 孔体积
    for tag, h in (("A", 10.0), ("B", 15.0)):
        exp = (2 * PLATE_X) * (2 * PLATE_Y) * PLATE_Z - (2 * h) * (2 * h) * PLATE_Z
        print("  理论 %s = %.2f" % (tag, exp))


if __name__ == "__main__":
    sys.exit(main())
