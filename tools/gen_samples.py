#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 CadViewer 内置示例图纸（2D + 3D，覆盖全部支持格式）。

输出到 app/src/main/assets/ 与 samples/，两者内容一致：
  2D: DXF x2 / SVG / HPGL / G-code / DWG
  3D: STL / STEP / IGES / OBJ / PLY / OFF / 3MF / GLB
"""
import math
import os
import shutil
import struct
import subprocess
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app/src/main/assets")
SAMPLES = os.path.join(ROOT, "samples")
os.makedirs(ASSETS, exist_ok=True)
os.makedirs(SAMPLES, exist_ok=True)

# 清理旧版单一样例 / 失效的 DWG 样例
for old in ("sample.dxf", "sample.stl", "06_flange.dwg"):
    for base in (ASSETS, SAMPLES):
        p = os.path.join(base, old)
        if os.path.exists(p):
            os.remove(p)


def put(name, data, binary=False):
    p = os.path.join(ASSETS, name)
    mode = "wb" if binary else "w"
    enc = None if binary else "utf-8"
    with open(p, mode, encoding=enc) as f:
        f.write(data)
    shutil.copyfile(p, os.path.join(SAMPLES, name))
    print("  %-22s %8d B" % (name, os.path.getsize(p)))


# ============================================================
# DXF 构造工具（GBK 编码，中文标注；HEADER 带 $INSUNITS=4 毫米）
# ============================================================
class Dxf:
    def __init__(self):
        self.ents = []

    def add(self, *pairs):
        self.ents.extend([str(x) for x in pairs])

    def line(self, x1, y1, x2, y2, layer="轮廓", color=7):
        self.add("0", "LINE", "8", layer, "62", color,
                 "10", "%.4f" % x1, "20", "%.4f" % y1, "30", "0.0",
                 "11", "%.4f" % x2, "21", "%.4f" % y2, "31", "0.0")

    def circle(self, cx, cy, r, layer="轮廓", color=7):
        self.add("0", "CIRCLE", "8", layer, "62", color,
                 "10", "%.4f" % cx, "20", "%.4f" % cy, "30", "0.0",
                 "40", "%.4f" % r)

    def arc(self, cx, cy, r, a1, a2, layer="轮廓", color=7):
        self.add("0", "ARC", "8", layer, "62", color,
                 "10", "%.4f" % cx, "20", "%.4f" % cy, "30", "0.0",
                 "40", "%.4f" % r, "50", "%.4f" % a1, "51", "%.4f" % a2)

    def lwpoly(self, pts, closed=False, layer="轮廓", color=7):
        self.add("0", "LWPOLYLINE", "8", layer, "62", color,
                 "90", len(pts), "70", 1 if closed else 0,
                 "100", "AcDbPolyline")
        for x, y in pts:
            self.add("10", "%.4f" % x, "20", "%.4f" % y)

    def text(self, x, y, h, s, layer="标注", color=2, align=0):
        self.add("0", "TEXT", "8", layer, "62", color,
                 "10", "%.4f" % x, "20", "%.4f" % y, "30", "0.0",
                 "40", "%.4f" % h, "1", s, "72", align)

    def mtext(self, x, y, h, s, layer="标注", color=2):
        self.add("0", "MTEXT", "8", layer, "62", color,
                 "10", "%.4f" % x, "20", "%.4f" % y, "30", "0.0",
                 "40", "%.4f" % h, "41", "80.0", "1", s)

    def header(self, ascii_layer=False):
        layers = (("轮廓", 7), ("中心线", 1), ("标注", 2), ("剖面线", 8))
        if ascii_layer:
            layers = (("OUTLINE", 7), ("CENTER", 1), ("DIM", 2), ("HATCH", 8))
        out = ["0", "SECTION", "2", "HEADER",
               "9", "$ACADVER", "1", "AC1015",
               "9", "$INSUNITS", "70", "4",
               "0", "ENDSEC",
               "0", "SECTION", "2", "TABLES",
               "0", "TABLE", "2", "LAYER", "70", str(len(layers))]
        for n, c in layers:
            out += ["0", "LAYER", "2", n, "70", "0", "62", str(c), "6", "CONTINUOUS"]
        out += ["0", "ENDTAB", "0", "ENDSEC",
                "0", "SECTION", "2", "ENTITIES"]
        return out

    def render(self, ascii_layer=False):
        pairs = self.header(ascii_layer) + self.ents + ["0", "ENDSEC", "0", "EOF"]
        return "\r\n".join(pairs) + "\r\n"


# ---------- 01 法兰盘工程图 ----------
d = Dxf()
R, RB, RC, RH = 60.0, 20.0, 42.0, 4.0
d.circle(0, 0, R)
d.circle(0, 0, RB)
d.line(-R - 12, 0, R + 12, 0, "中心线", 1)
d.line(0, -R - 12, 0, R + 12, "中心线", 1)
d.circle(0, 0, RC, "中心线", 1)
for i in range(6):
    a = math.radians(i * 60)
    bx, by = RC * math.cos(a), RC * math.sin(a)
    d.circle(bx, by, RH)
    d.line(bx - RH - 3, by, bx + RH + 3, by, "中心线", 1)
    d.line(bx, by - RH - 3, bx, by + RH + 3, "中心线", 1)
# 尺寸线
d.line(0, -R - 20, 0, -R - 4, "标注", 2)
d.line(-R, -R - 16, R, -R - 16, "标注", 2)
d.line(-R, -R - 20, -R, -R - 12, "标注", 2)
d.line(R, -R - 20, R, -R - 12, "标注", 2)
d.text(-14, -R - 15, 6, "直径 120", align=1)
d.text(R + 8, 6, 6, "R60")
d.text(22, -6, 6, "直径 40")
d.text(-R, R + 6, 6, "6-直径8 均布")
d.mtext(-R, R + 20, 6, "法兰盘 FLANGE PLATE\\P材料 Q235  厚度 t=16\\P单位 mm  比例 1:1")
# 标题栏
d.lwpoly([(-R - 5, -R - 42), (R + 60, -R - 42), (R + 60, -R - 28), (-R - 5, -R - 28)], True, "标注", 2)
d.line(-R + 30, -R - 42, -R + 30, -R - 28, "标注", 2)
d.line(R + 5, -R - 42, R + 5, -R - 28, "标注", 2)
d.text(-R, -R - 37, 5, "工程图查看器 · 2D 示例")
d.text(-R + 36, -R - 37, 5, "图号 CV-2D-001")
d.text(R + 9, -R - 37, 5, "单位: mm")
flange_dxf_gbk = d.render().encode("gbk")
put("01_flange.dxf", flange_dxf_gbk, binary=True)

# ---------- 02 L 型支架零件图 ----------
d = Dxf()
pts = [(0, 0), (90, 0), (90, 18), (18, 18), (18, 70), (0, 70)]
d.lwpoly(pts, True)
d.circle(9, 52, 5)
d.circle(9, 52, 5 + 1.5, "中心线", 1)
d.circle(45, 9, 5)
d.circle(72, 9, 5)
d.line(-8, 0, 98, 0, "中心线", 1)
d.line(0, -8, 0, 78, "中心线", 1)
# 圆角示意（圆弧）
d.arc(18, 18, 8, 180, 270, "轮廓", 7)
# 尺寸标注
d.line(0, -14, 90, -14, "标注", 2)
d.line(0, -18, 0, -10, "标注", 2)
d.line(90, -18, 90, -10, "标注", 2)
d.text(45, -12, 5, "90", align=1)
d.line(-14, 0, -14, 70, "标注", 2)
d.text(-18, 35, 5, "70", align=1)
d.text(24, 52, 5, "直径10")
d.text(48, 14, 5, "2-直径10")
d.mtext(0, 82, 6, "L 型支架 BRACKET\\P未注圆角 R3  单位 mm")
d.lwpoly([(0, -34), (110, -34), (110, -24), (0, -24)], True, "标注", 2)
d.text(3, -30, 5, "工程图查看器 · 2D 示例  |  图号 CV-2D-002")
put("02_bracket.dxf", d.render().encode("gbk"), binary=True)

# ---------- 03 SVG 建筑平面 ----------
svg = """<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="420" height="300" viewBox="0 0 420 300">
  <rect x="20" y="20" width="380" height="260" fill="none" stroke="#ffffff" stroke-width="3"/>
  <line x1="20" y1="150" x2="400" y2="150" stroke="#ffffff" stroke-width="2"/>
  <line x1="220" y1="20" x2="220" y2="150" stroke="#ffffff" stroke-width="2"/>
  <line x1="140" y1="150" x2="140" y2="280" stroke="#ffffff" stroke-width="2"/>
  <rect x="60" y="55" width="90" height="60" fill="none" stroke="#00e5ff" stroke-width="1.5"/>
  <circle cx="300" cy="90" r="26" fill="none" stroke="#ffb300" stroke-width="1.5"/>
  <polyline points="160,215 200,215 200,255 160,255" fill="none" stroke="#ffffff" stroke-width="1.5"/>
  <path d="M 250 200 L 330 200 L 330 260 L 250 260 Z" fill="none" stroke="#ffffff" stroke-width="1.5"/>
  <path d="M 250 230 L 330 230 M 290 200 L 290 260" stroke="#ffffff" stroke-width="1"/>
  <text x="30" y="45" fill="#ffffff" font-size="14">平面图 FLOOR PLAN</text>
  <text x="75" y="90" fill="#00e5ff" font-size="11">客厅</text>
  <text x="275" y="95" fill="#ffb300" font-size="11">卧室</text>
  <text x="160" y="240" fill="#ffffff" font-size="11">厨房</text>
  <text x="262" y="222" fill="#ffffff" font-size="11">卫生间</text>
  <text x="30" y="272" fill="#9e9e9e" font-size="10">工程图查看器 · SVG 示例 | 单位 mm</text>
</svg>
"""
put("03_floorplan.svg", svg)

# ---------- 04 HPGL 绘图 ----------
hpgl_cmds = ["IN;", "SP1;", "PA0,0;"]
# 外框
hpgl_cmds += ["PU0,0;", "PD400,0,400,260,0,260,0,0;", "PU;"]
# 极坐标花瓣曲线（用 PA 逐点）
pts = []
for i in range(181):
    a = math.radians(i * 2)
    r = 90 * (1 + 0.35 * math.cos(6 * a))
    pts.append((200 + r * math.cos(a), 130 + r * math.sin(a)))
hpgl_cmds += ["PU%.1f,%.1f;" % pts[0], "PD" + ",".join("%.1f,%.1f" % p for p in pts[1:]) + ";", "PU;"]
# 中心圆与十字
hpgl_cmds += ["PA200,130;", "CI25;", "PU160,130;", "PD240,130;", "PU200,90;", "PD200,170;", "PU;"]
hpgl_cmds += ["SP2;", "PU20,240;", "PD380,240;", "PU;"]
put("04_gear.plt", "".join(hpgl_cmds))

# ---------- 05 G-code 刀路 ----------
gcode = ["; 工程图查看器 · G-code 示例 (轮廓铣削, mm)",
         "G21 G90 G17", "G0 X0 Y0", "G1 X10 Y10 F120",
         "G1 X90 Y10", "G3 X100 Y20 I0 J10", "G1 X100 Y80",
         "G3 X90 Y90 I-10 J0", "G1 X10 Y90", "G3 X0 Y80 I0 J-10",
         "G1 X0 Y20", "G3 X10 Y10 I10 J0",
         "G0 X25 Y25", "G1 X75 Y25", "G2 X75 Y75 I0 J25",
         "G1 X25 Y75", "G2 X25 Y25 I0 J-25",
         "G0 X40 Y50", "G1 X60 Y50", "G0 X50 Y40", "G1 X50 Y60",
         "M30"]
put("05_toolpath.nc", "\n".join(gcode) + "\n")

# ---------- 06 DWG：GNU LibreDWG 0.14 官方测试数据集 ----------
# 换用 R2000(AC1015) 版本的同一张综合工程图（226 图元 / 14 处文字）：
# R2013(AC1027) 在设备端 arm64 原生库上会返回 DWG_ERR_CRITICAL（错误码 1）导致空白，
# 而 R2000 是 LibreDWG 支持最成熟、最稳定的版本。
# 不用 dwgwrite 从 DXF 反向生成：其输出缺少 BLOCK_CONTROL，回转 DXF 后实体为空。
# 另外用 host 端 dwg2dxf 预转换一份同名 DXF 镜像：设备端原生解码仍失败时，
# DxfActivity 会自动回退加载该镜像，保证内置示例在任何设备上都能显示。
DWG_SRC = "/opt/libredwg/libredwg-0.14/test/test-data/example_2000.dwg"
if os.path.exists(DWG_SRC):
    dst = os.path.join(ASSETS, "06_mech.dwg")
    shutil.copyfile(DWG_SRC, dst)
    shutil.copyfile(DWG_SRC, os.path.join(SAMPLES, "06_mech.dwg"))
    print("  %-22s %8d B" % ("06_mech.dwg", os.path.getsize(dst)))

    # 预转换 DXF 镜像（兜底资源，不作为独立示例列出）
    mirror = os.path.join(ASSETS, "06_mech.dxf")
    # 可选：指向宿主编译的 LibreDWG dwg2dxf（也可用环境变量 DWG2DXF 指定）
    conv = os.environ.get("DWG2DXF") or shutil.which("dwg2dxf") or ""
    try:
        if conv and os.path.exists(conv):
            subprocess.run([conv, "-y", "-o", mirror, dst],
                           check=True, capture_output=True, timeout=120)
        if os.path.exists(mirror) and os.path.getsize(mirror) > 64:
            shutil.copyfile(mirror, os.path.join(SAMPLES, "06_mech.dxf"))
            print("  %-22s %8d B (兜底镜像)" % ("06_mech.dxf", os.path.getsize(mirror)))
        else:
            print("  DXF 镜像未生成（缺少 host dwg2dxf 或输出为空）")
    except Exception as e:
        print("  DXF 镜像生成跳过:", e)
else:
    print("  DWG 源缺失，跳过 06_mech.dwg")


# ============================================================
# 3D 示例
# ============================================================
def rot_z(v, a):
    c, s = math.cos(a), math.sin(a)
    return (v[0] * c - v[1] * s, v[0] * s + v[1] * c, v[2])


tris = []


def tri(p0, p1, p2):
    tris.append((p0, p1, p2))


def quad(a, b, c, d):
    tri(a, b, c)
    tri(a, c, d)


def ring_prism(ro, ri, z0, z1, nseg=48):
    for i in range(nseg):
        a0, a1 = 2 * math.pi * i / nseg, 2 * math.pi * (i + 1) / nseg
        o0, o1 = rot_z((ro, 0, 0), a0), rot_z((ro, 0, 0), a1)
        i0, i1 = rot_z((ri, 0, 0), a0), rot_z((ri, 0, 0), a1)
        P = lambda v, z: (v[0], v[1], z)
        tri(P(o0, z0), P(o1, z0), P(o1, z1))
        tri(P(o0, z0), P(o1, z1), P(o0, z1))
        tri(P(i0, z0), P(i1, z1), P(i1, z0))
        tri(P(i0, z0), P(i0, z1), P(i1, z1))
        tri(P(o0, z1), P(o1, z1), P(i1, z1))
        tri(P(o0, z1), P(i1, z1), P(i0, z1))
        tri(P(o0, z0), P(i1, z0), P(o1, z0))
        tri(P(o0, z0), P(i0, z0), P(i1, z0))


def box(x0, y0, z0, x1, y1, z1):
    v = [(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
         (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)]
    quad(v[0], v[3], v[2], v[1])
    quad(v[4], v[5], v[6], v[7])
    quad(v[0], v[1], v[5], v[4])
    quad(v[2], v[3], v[7], v[6])
    quad(v[1], v[2], v[6], v[5])
    quad(v[3], v[0], v[4], v[7])


# 法兰盘几何：底板 + 凸台 + 6 个孔壁
ring_prism(60, 20, 0, 12)
ring_prism(30, 20, 12, 42)
for i in range(6):
    cx, cy = 42 * math.cos(math.radians(i * 60)), 42 * math.sin(math.radians(i * 60))
    for k in range(24):
        a0 = 2 * math.pi * k / 24
        a1 = 2 * math.pi * (k + 1) / 24
        pa = (cx + 4 * math.cos(a0), cy + 4 * math.sin(a0))
        pb = (cx + 4 * math.cos(a1), cy + 4 * math.sin(a1))
        tri((pa[0], pa[1], 0), (pb[0], pb[1], 12), (pb[0], pb[1], 0))
        tri((pa[0], pa[1], 0), (pa[0], pa[1], 12), (pb[0], pb[1], 12))

# 11 STL（二进制）
stl = bytearray(b"CadViewer 3D sample - flange".ljust(80, b" "))
stl += struct.pack("<I", len(tris))
for p0, p1, p2 in tris:
    ux, uy, uz = (p1[j] - p0[j] for j in range(3))
    vx, vy, vz = (p2[j] - p0[j] for j in range(3))
    nx, ny, nz = uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx
    ln = math.sqrt(nx * nx + ny * ny + nz * nz) or 1
    stl += struct.pack("<3f", nx / ln, ny / ln, nz / ln)
    for p in (p0, p1, p2):
        stl += struct.pack("<3f", *p)
    stl += struct.pack("<H", 0)
put("11_flange.stl", bytes(stl), binary=True)

# 12/13 STEP / IGES：复用已验证的法兰盘模型
for src, dst in (("test.step", "12_flange.step"), ("test.iges", "13_flange.iges")):
    p = os.path.join(SAMPLES, src)
    if os.path.exists(p):
        shutil.copyfile(p, os.path.join(ASSETS, dst))
        shutil.copyfile(p, os.path.join(SAMPLES, dst))
        print("  %-22s %8d B" % (dst, os.path.getsize(p)))

# 14 OBJ：L 型支架（两个盒体）
obj_v, obj_f = [], []


def obj_box(x0, y0, z0, x1, y1, z1):
    base = len(obj_v)
    obj_v.extend([(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
                  (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)])
    faces = [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4),
             (2, 3, 7, 6), (1, 2, 6, 5), (3, 0, 4, 7)]
    for f in faces:
        a, b, c, d = [base + i + 1 for i in f]
        obj_f.extend([(a, b, c), (a, c, d)])


obj_box(0, 0, 0, 90, 70, 12)
obj_box(0, 0, 12, 18, 70, 70)
obj = ["# 工程图查看器 · OBJ 示例 L 型支架"]
obj += ["v %.3f %.3f %.3f" % v for v in obj_v]
obj += ["f %d %d %d" % f for f in obj_f]
put("14_bracket.obj", "\n".join(obj) + "\n")

# 15 PLY：四棱台 + 顶面
ply_v = [(-30, -30, 0), (30, -30, 0), (30, 30, 0), (-30, 30, 0),
         (-15, -15, 40), (15, -15, 40), (15, 15, 40), (-15, 15, 40)]
ply_f = [(0, 1, 2, 3), (4, 7, 6, 5), (0, 4, 5, 1),
         (1, 5, 6, 2), (2, 6, 7, 3), (3, 7, 4, 0)]
ply = ["ply", "format ascii 1.0", "comment CadViewer PLY sample",
       "element vertex %d" % len(ply_v),
       "property float x", "property float y", "property float z",
       "element face %d" % len(ply_f),
       "property list uchar int vertex_indices", "end_header"]
ply += ["%g %g %g" % v for v in ply_v]
ply += ["%d %s" % (len(f), " ".join(map(str, f))) for f in ply_f]
put("15_tetra.ply", "\n".join(ply) + "\n")

# 16 OFF：四棱锥
off_v = [(-30, -30, 0), (30, -30, 0), (30, 30, 0), (-30, 30, 0), (0, 0, 55)]
off_f = [(0, 1, 2, 3), (0, 1, 4), (1, 2, 4), (2, 3, 4), (3, 0, 4)]
off = ["OFF", "%d %d 0" % (len(off_v), len(off_f))]
off += ["%g %g %g" % v for v in off_v]
off += ["%d %s" % (len(f), " ".join(map(str, f))) for f in off_f]
put("16_pyramid.off", "\n".join(off) + "\n")

# 17 3MF：两个盒体
def mf_box(x0, y0, z0, x1, y1, z1):
    vs = [(x0, y0, z0), (x1, y0, z0), (x1, y1, z0), (x0, y1, z0),
          (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1)]
    fs = [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4),
          (2, 3, 7, 6), (1, 2, 6, 5), (3, 0, 4, 7)]
    vt, ft = [], []
    for v in vs:
        vt.append('<vertex x="%g" y="%g" z="%g"/>' % v)
    for f in fs:
        a, b, c, d = f
        ft.append('<triangle v1="%d" v2="%d" v3="%d"/>' % (a, b, c))
        ft.append('<triangle v1="%d" v2="%d" v3="%d"/>' % (a, c, d))
    return vt, ft


mv, mf = [], []
for b in ((-40, -40, 0, 0, 40, 20), (5, -25, 0, 40, 25, 45)):
    vs = [(b[0], b[1], b[2]), (b[3], b[1], b[2]), (b[3], b[4], b[2]), (b[0], b[4], b[2]),
          (b[0], b[1], b[5]), (b[3], b[1], b[5]), (b[3], b[4], b[5]), (b[0], b[4], b[5])]
    fs = [(0, 3, 2, 1), (4, 5, 6, 7), (0, 1, 5, 4),
          (2, 3, 7, 6), (1, 2, 6, 5), (3, 0, 4, 7)]
    base = len(mv)
    mv += ['<vertex x="%g" y="%g" z="%g"/>' % v for v in vs]
    for a, c, d, e in fs:
        mf.append('<triangle v1="%d" v2="%d" v3="%d"/>' % (base + a, base + c, base + d))
        mf.append('<triangle v1="%d" v2="%d" v3="%d"/>' % (base + a, base + d, base + e))

model_xml = ('<?xml version="1.0" encoding="UTF-8"?>\n'
             '<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">'
             '<resources><object id="1"><mesh><vertices>' + "".join(mv) +
             '</vertices><triangles>' + "".join(mf) +
             '</triangles></mesh></object></resources><build><item objectid="1"/></build></model>')
ct = ('<?xml version="1.0" encoding="UTF-8"?>\n'
      '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
      '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
      '<Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>'
      '</Types>')
mf_path = os.path.join(ASSETS, "17_blocks.3mf")
with zipfile.ZipFile(mf_path, "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("[Content_Types].xml", ct)
    z.writestr("3D/3dmodel.model", model_xml)
shutil.copyfile(mf_path, os.path.join(SAMPLES, "17_blocks.3mf"))
print("  %-22s %8d B" % ("17_blocks.3mf", os.path.getsize(mf_path)))

# 18 GLB：三棱柱
gv = [(-30, -20, 0), (30, -20, 0), (0, 30, 0),
      (-30, -20, 45), (30, -20, 45), (0, 30, 45)]
gf = [(0, 2, 1), (3, 4, 5), (0, 1, 4), (0, 4, 3),
      (1, 2, 5), (1, 5, 4), (2, 0, 3), (2, 3, 5)]
pos_bytes = b"".join(struct.pack("<3f", *v) for v in gv)
idx_flat = [i for f in gf for i in f]
idx_bytes = b"".join(struct.pack("<H", i) for i in idx_flat)
bin_chunk = pos_bytes + idx_bytes
gltf = {
    "asset": {"version": "2.0", "generator": "CadViewer sample"},
    "scene": 0,
    "scenes": [{"nodes": [0]}],
    "nodes": [{"mesh": 0, "name": "TriPrism"}],
    "meshes": [{"primitives": [{"attributes": {"POSITION": 0}, "indices": 1}]}],
    "buffers": [{"byteLength": len(bin_chunk)}],
    "bufferViews": [
        {"buffer": 0, "byteOffset": 0, "byteLength": len(pos_bytes), "target": 34962},
        {"buffer": 0, "byteOffset": len(pos_bytes), "byteLength": len(idx_bytes), "target": 34963},
    ],
    "accessors": [
        {"bufferView": 0, "componentType": 5126, "count": len(gv), "type": "VEC3",
         "min": [-30, -20, 0], "max": [30, 30, 45]},
        {"bufferView": 1, "componentType": 5123, "count": len(idx_flat), "type": "SCALAR"},
    ],
}
import json
json_chunk = json.dumps(gltf, separators=(",", ":")).encode("utf-8")
json_chunk += b" " * ((4 - len(json_chunk) % 4) % 4)
bin_pad = bin_chunk + b"\0" * ((4 - len(bin_chunk) % 4) % 4)
total = 12 + 8 + len(json_chunk) + 8 + len(bin_pad)
glb = bytearray()
glb += struct.pack("<4sII", b"glTF", 2, total)
glb += struct.pack("<I4s", len(json_chunk), b"JSON") + json_chunk
glb += struct.pack("<I4s", len(bin_pad), b"BIN\0") + bin_pad
put("18_tri.glb", bytes(glb), binary=True)

print("\n完成。assets 与 samples 已同步。")
