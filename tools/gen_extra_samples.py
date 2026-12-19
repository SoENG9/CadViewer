#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 v1.0.11 新增格式的示例图纸（PDF / 扫描图 / SVGZ / Gerber / Excellon /
VRML / VTK / Collada），同时写入 app/src/main/assets 与 samples/。

与 gen_samples.py 独立，可单独重跑：
    python3 tools/gen_extra_samples.py
"""
import gzip
import os
import shutil

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
SAMPLES = os.path.join(ROOT, "samples")
os.makedirs(ASSETS, exist_ok=True)
os.makedirs(SAMPLES, exist_ok=True)


def put(name, data):
    if isinstance(data, str):
        data = data.encode("utf-8")
    for d in (ASSETS, SAMPLES):
        with open(os.path.join(d, name), "wb") as f:
            f.write(data)
    print("  %-22s %8d B" % (name, len(data)))


# ---------------------------------------------------------------- 2D
def gerber():
    return """%FSLAX46Y46*%
%MOMM*%
%ADD10C,0.250*%
%ADD11R,1.600X1.600*%
%ADD12C,1.000*%
D10*
G01*
X0Y0D02*
X50000000Y0D01*
X50000000Y30000000D01*
X0Y30000000D01*
X0Y0D01*
X10000000Y10000000D02*
X40000000Y25000000D01*
D11*
X10000000Y10000000D03*
X40000000Y10000000D03*
X10000000Y25000000D03*
D12*
X25000000Y15000000D03*
G36*
X12000000Y20500000D02*
X38000000Y20500000D01*
X38000000Y24500000D01*
X12000000Y24500000D01*
X12000000Y20500000D01*
G37*
M02*
"""


def excellon():
    return """M48
;FILE_FORMAT=2:4
METRIC
T01C0.800
T02C1.200
%
T01
X100000Y100000
X400000Y100000
X100000Y250000
X400000Y250000
T02
X250000Y150000
M30
"""


def svgz():
    src = os.path.join(ASSETS, "03_floorplan.svg")
    with open(src, "rb") as f:
        raw = f.read()
    return gzip.compress(raw, mtime=0)


def pdf():
    from reportlab.lib.pagesizes import A4
    from reportlab.pdfgen import canvas
    from reportlab.lib.units import mm
    from io import BytesIO
    buf = BytesIO()
    c = canvas.Canvas(buf, pagesize=A4)
    w, h = A4

    def frame(title, dwg):
        c.setLineWidth(0.6)
        c.rect(12 * mm, 12 * mm, w - 24 * mm, h - 24 * mm)
        c.setFont("Helvetica-Bold", 11)
        c.drawString(18 * mm, h - 22 * mm, title)
        c.setFont("Helvetica", 7)
        c.drawString(18 * mm, h - 27 * mm, "ALL DIMENSIONS IN mm  /  THIRD ANGLE PROJECTION")
        # 标题栏
        c.setLineWidth(0.4)
        c.rect(w - 82 * mm, 12 * mm, 70 * mm, 22 * mm)
        c.line(w - 82 * mm, 24 * mm, w - 12 * mm, 24 * mm)
        c.line(w - 45 * mm, 12 * mm, w - 45 * mm, 34 * mm)
        c.setFont("Helvetica", 7)
        c.drawString(w - 79 * mm, 28 * mm, "DWG NO. " + dwg)
        c.drawString(w - 42 * mm, 28 * mm, "SCALE 1:2")
        c.drawString(w - 79 * mm, 16 * mm, "CadViewer SAMPLE")
        c.drawString(w - 42 * mm, 16 * mm, "REV A")

    # 第 1 页：法兰盘
    frame("FLANGE PLATE - FRONT VIEW", "A-001")
    cx, cy, r = w / 2, h / 2 + 18 * mm, 55 * mm
    c.setLineWidth(1.0)
    c.circle(cx, cy, r)
    c.circle(cx, cy, r * 0.46)
    c.setLineWidth(0.5)
    for i in range(8):
        import math
        a = 2 * math.pi * i / 8
        x, y = cx + r * 0.73 * math.cos(a), cy + r * 0.73 * math.sin(a)
        c.circle(x, y, 4.5 * mm)
    c.setStrokeColorRGB(0.4, 0.4, 0.4)
    c.setLineWidth(0.3)
    c.line(cx - r - 12 * mm, cy, cx + r + 12 * mm, cy)
    c.line(cx, cy - r - 12 * mm, cx, cy + r + 12 * mm)
    c.setStrokeColorRGB(0, 0, 0)
    c.setFont("Helvetica", 8)
    c.drawString(cx + r + 4 * mm, cy + 2 * mm, "DIA 110")
    c.drawString(cx + 3 * mm, cy + r + 6 * mm, "8 x DIA 9 PCD 80")
    c.showPage()

    # 第 2 页：L 型支架
    frame("L-BRACKET - SIDE VIEW", "A-002")
    x0, y0 = w / 2 - 45 * mm, h / 2 - 20 * mm
    c.setLineWidth(1.0)
    path = c.beginPath()
    path.moveTo(x0, y0)
    path.lineTo(x0 + 90 * mm, y0)
    path.lineTo(x0 + 90 * mm, y0 + 12 * mm)
    path.lineTo(x0 + 12 * mm, y0 + 12 * mm)
    path.lineTo(x0 + 12 * mm, y0 + 70 * mm)
    path.lineTo(x0, y0 + 70 * mm)
    path.close()
    c.drawPath(path, stroke=1, fill=0)
    c.setLineWidth(0.5)
    c.circle(x0 + 45 * mm, y0 + 6 * mm, 4 * mm)
    c.circle(x0 + 6 * mm, y0 + 45 * mm, 4 * mm)
    c.setFont("Helvetica", 8)
    c.drawString(x0 + 95 * mm, y0 + 4 * mm, "90")
    c.drawString(x0 - 22 * mm, y0 + 72 * mm, "70")
    c.showPage()
    c.save()
    return buf.getvalue()


def scan_png():
    from PIL import Image, ImageDraw, ImageFont
    import random
    W, H = 1100, 780
    img = Image.new("L", (W, H), 232)
    d = ImageDraw.Draw(img)
    # 轻微泛黄/脏点，模拟扫描件
    random.seed(7)
    px = img.load()
    for _ in range(26000):
        x, y = random.randrange(W), random.randrange(H)
        v = px[x, y] + random.randint(-14, 10)
        px[x, y] = max(0, min(255, v))
    d.rectangle([30, 30, W - 30, H - 30], outline=40, width=2)
    d.rectangle([W - 350, H - 110, W - 30, H - 30], outline=40, width=2)
    # 零件轮廓
    d.rectangle([170, 190, 700, 520], outline=35, width=4)
    d.ellipse([250, 250, 620, 460], outline=35, width=4)
    d.ellipse([370, 310, 500, 400], outline=35, width=4)
    for cx, cy in ((230, 240), (640, 240), (230, 470), (640, 470)):
        d.ellipse([cx - 18, cy - 18, cx + 18, cy + 18], outline=35, width=3)
        d.line([cx - 30, cy, cx + 30, cy], fill=90, width=1)
        d.line([cx, cy - 30, cx, cy + 30], fill=90, width=1)
    # 尺寸线
    d.line([170, 560, 700, 560], fill=60, width=2)
    d.line([170, 545, 170, 575], fill=60, width=2)
    d.line([700, 545, 700, 575], fill=60, width=2)
    try:
        font = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 26)
    except Exception:
        font = ImageFont.load_default()
    d.text((390, 570), "530", fill=40, font=font)
    d.text((60, 60), "SCANNED DRAWING - BRACKET ASSY", fill=40, font=font)
    d.text((W - 330, H - 95), "DWG B-017  REV C", fill=40, font=font)
    d.text((W - 330, H - 60), "SCALE 1:2   mm", fill=40, font=font)
    import io
    b = io.BytesIO()
    img.convert("RGB").save(b, format="PNG")
    return b.getvalue()


# ---------------------------------------------------------------- 3D
def wrl():
    return """#VRML V2.0 utf8
Shape {
  appearance Appearance { material Material { diffuseColor 0.3 0.6 0.9 } }
  geometry IndexedFaceSet {
    coord Coordinate {
      point [
        -1 0 -1,  1 0 -1,  1 0 1,  -1 0 1,
         0 1.8 0
      ]
    }
    coordIndex [
      0, 1, 4, -1,
      1, 2, 4, -1,
      2, 3, 4, -1,
      3, 0, 4, -1,
      3, 2, 1, 0, -1
    ]
  }
}
"""


def vtk():
    return """# vtk DataFile Version 3.0
Cube sample for CadViewer
ASCII
DATASET POLYDATA
POINTS 8 float
0 0 0
2 0 0
2 2 0
0 2 0
0 0 2
2 0 2
2 2 2
0 2 2
POLYGONS 6 30
4 0 1 2 3
4 4 5 6 7
4 0 1 5 4
4 1 2 6 5
4 2 3 7 6
4 3 0 4 7
"""


def dae():
    # 立方体 8 顶点 / 12 三角形
    tris = [
        (0, 2, 1), (0, 3, 2),  # bottom (-z)
        (4, 5, 6), (4, 6, 7),  # top (+z)
        (0, 1, 5), (0, 5, 4),
        (1, 2, 6), (1, 6, 5),
        (2, 3, 7), (2, 7, 6),
        (3, 0, 4), (3, 4, 7),
    ]
    p = " ".join(str(i) for t in tris for i in t)
    return """<?xml version="1.0" encoding="utf-8"?>
<COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">
  <library_geometries>
    <geometry id="geom-block" name="Block">
      <mesh>
        <source id="block-positions">
          <float_array id="block-positions-array" count="24">
            -1 -1 -1   1 -1 -1   1 1 -1   -1 1 -1
            -1 -1  1   1 -1  1   1 1  1   -1 1  1
          </float_array>
          <technique_common><accessor source="#block-positions-array" count="8" stride="3">
            <param name="X" type="float"/><param name="Y" type="float"/><param name="Z" type="float"/>
          </accessor></technique_common>
        </source>
        <vertices id="block-vertices">
          <input semantic="POSITION" source="#block-positions"/>
        </vertices>
        <triangles count="12">
          <input semantic="VERTEX" source="#block-vertices" offset="0"/>
          <p>%s</p>
        </triangles>
      </mesh>
    </geometry>
  </library_geometries>
</COLLADA>
""" % p


if __name__ == "__main__":
    print("生成 v1.0.11 新增示例：")
    put("07_pcb.gbr", gerber())
    put("08_drill.drl", excellon())
    put("09_plan.svgz", svgz())
    put("10_sheet.pdf", pdf())
    put("11_scan.png", scan_png())
    put("19_pyramid.wrl", wrl())
    put("20_cube.vtk", vtk())
    put("21_block.dae", dae())
    print("完成：%s / %s" % (ASSETS, SAMPLES))
