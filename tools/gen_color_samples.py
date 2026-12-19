#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""v1.7.0 生成自带颜色 / 材质的 3D 示例，供真机查看与 JVM 回归。"""
import json, os, struct, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "app", "src", "main", "assets")
os.makedirs(OUT, exist_ok=True)

V = [(-1,-1,-1),(1,-1,-1),(1,1,-1),(-1,1,-1),
     (-1,-1,1),(1,-1,1),(1,1,1),(-1,1,1)]
QUADS = [(0,3,2,1),(4,5,6,7),(0,1,5,4),(3,7,6,2),(0,4,7,3),(1,2,6,5)]
FACE_RGB = [(0.94,0.25,0.25),(0.25,0.80,0.35),(0.25,0.45,0.95),
            (0.98,0.78,0.20),(0.20,0.80,0.82),(0.78,0.32,0.88)]
TRIS = []
for qi, q in enumerate(QUADS):
    TRIS.extend([(q[0],q[1],q[2]),(q[0],q[2],q[3])])

def w(name, data, binary=False):
    with open(os.path.join(OUT, name), "wb" if binary else "w") as f:
        f.write(data)

# 1) ascii PLY：24 顶点（每面独立顶点色）+ 6 个四边形面
lines = ["ply","format ascii 1.0","comment v1.7.0 vertex colors",
         "element vertex 24","property float x","property float y","property float z",
         "property uchar red","property uchar green","property uchar blue",
         "element face 6","property list uchar int vertex_indices","end_header"]
for qi, q in enumerate(QUADS):
    r,g,b = [int(round(c*255)) for c in FACE_RGB[qi]]
    for vi in q:
        x,y,z = V[vi]
        lines.append("%g %g %g %d %d %d" % (x,y,z,r,g,b))
for qi, q in enumerate(QUADS):
    base = qi*4
    lines.append("4 %d %d %d %d" % (base,base+1,base+2,base+3))
w("24_color_cube.ply", "\n".join(lines)+"\n")

# 2) COFF：8 顶点各带 RGB
lines = ["COFF","8 6 0"]
for i,(x,y,z) in enumerate(V):
    r,g,b = [int(round(c*255)) for c in FACE_RGB[i % 6]]
    lines.append("%g %g %g %d %d %d 255" % (x,y,z,r,g,b))
for q in QUADS:
    lines.append("4 " + " ".join(str(i) for i in q))
w("25_color_cube.coff", "\n".join(lines)+"\n")

# 3) OBJ + MTL：两个材质组
obj = ["mtllib 26_materials.mtl","# two colored cubes"]
verts = []
for dx in (-2.2, 2.2):
    for x,y,z in V:
        verts.append((x*0.8+dx, y*0.8, z*0.8))
for x,y,z in verts: obj.append("v %g %g %g" % (x,y,z))
for mi, dx in enumerate((0, 8)):   # 顶点索引基数
    obj.append("usemtl " + ("mat_red" if mi == 0 else "mat_blue"))
    for a,b,c in TRIS:
        obj.append("f %d %d %d" % (a+1+dx, b+1+dx, c+1+dx))
w("26_materials.obj", "\n".join(obj)+"\n")
w("26_materials.mtl", "newmtl mat_red\nKd 0.92 0.22 0.22\n\nnewmtl mat_blue\nKd 0.22 0.42 0.95\n")

# 4) GLB：3 个 mesh 各用不同 baseColorFactor
pos = b"".join(struct.pack("<3f", *v) for v in V)
idx = b"".join(struct.pack("<H", i) for t in TRIS for i in t)
bin_data = pos + idx
colors = [[0.95,0.25,0.25,1.0],[0.25,0.85,0.35,1.0],[0.25,0.45,0.95,1.0]]
gltf = {
 "asset": {"version":"2.0"}, "scene":0,
 "scenes":[{"nodes":[0,1,2]}],
 "nodes":[{"mesh":0,"translation":[-2.6,0,0]},{"mesh":1},{"mesh":2,"translation":[2.6,0,0]}],
 "meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1,"material":m}]}
           for m in range(3)],
 "materials":[{"pbrMetallicRoughness":{"baseColorFactor":c}} for c in colors],
 "buffers":[{"byteLength":len(bin_data)}],
 "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":len(pos)},
                {"buffer":0,"byteOffset":len(pos),"byteLength":len(idx)}],
 "accessors":[
   {"bufferView":0,"componentType":5126,"count":8,"type":"VEC3","min":[-1,-1,-1],"max":[1,1,1]},
   {"bufferView":1,"componentType":5123,"count":len(TRIS)*3,"type":"SCALAR"}]
}
js = json.dumps(gltf, separators=(",",":")).encode("utf-8")
js += b" " * ((4 - len(js) % 4) % 4)
while len(bin_data) % 4: bin_data += b"\x00"
total = 12 + 8 + len(js) + 8 + len(bin_data)
glb = struct.pack("<4sII", b"glTF", 2, total)
glb += struct.pack("<I4s", len(js), b"JSON") + js
glb += struct.pack("<I4s", len(bin_data), b"BIN\x00") + bin_data
w("27_multicolor.glb", glb, True)

# 5) AMF：2 个 material + 2 个 volume
amf = ['<?xml version="1.0"?>', '<amf unit="millimeter">',
       '<material id="1"><color><r>0.95</r><g>0.25</g><b>0.25</b></color></material>',
       '<material id="2"><color><r>0.20</r><g>0.45</g><b>0.95</b></color></material>',
       '<object id="1"><mesh><vertices>']
for x,y,z in V: amf.append('<vertex><coordinates><x>%g</x><y>%g</y><z>%g</z></coordinates></vertex>' % (x,y,z))
amf.append('</vertices>')
for k, mid in enumerate(("1","2")):
    amf.append('<volume materialid="%s">' % mid)
    for t in (TRIS[:6] if k == 0 else TRIS[6:]):
        amf.append('<triangle><v1>%d</v1><v2>%d</v2><v3>%d</v3></triangle>' % t)
    amf.append('</volume>')
amf += ['</mesh></object>','</amf>']
w("28_color.amf", "\n".join(amf))

# 6) 3MF：basematerials + triangle pid/p1
model = ['<?xml version="1.0" encoding="UTF-8"?>',
 '<model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">',
 '<resources>', '<basematerials id="5">',
 '<base name="red" displaycolor="#F04040" />',
 '<base name="blue" displaycolor="#4060F0" />',
 '</basematerials>', '<object id="1" type="model"><mesh><vertices>']
for x,y,z in V: model.append('<vertex x="%g" y="%g" z="%g" />' % (x,y,z))
model.append('</vertices><triangles>')
for qi, t in enumerate(TRIS):
    p1 = 0 if qi < 6 else 1
    model.append('<triangle v1="%d" v2="%d" v3="%d" pid="5" p1="%d" />' % (t[0],t[1],t[2],p1))
model += ['</triangles></mesh></object>','</resources>','<build><item objectid="1" /></build>','</model>']
ct = '<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml" /></Types>'
with zipfile.ZipFile(os.path.join(OUT,"29_color.3mf"),"w",zipfile.ZIP_DEFLATED) as z:
    z.writestr("[Content_Types].xml", ct)
    z.writestr("3D/3dmodel.model", "\n".join(model))

# 7) VRML：2 个 Shape 各带 diffuseColor
def vrml_shape(dx, diffuse, tris):
    pts = " ".join("%g %g %g" % (V[i][0]+dx, V[i][1], V[i][2]) for i in range(8))
    ci = " ".join(" ".join(str(i) for i in t)+" -1" for t in tris)
    return ("Shape {\n appearance Appearance { material Material { diffuseColor %g %g %g } }\n"
            " geometry IndexedFaceSet { coord Coordinate { point [ %s ] }\n"
            "   coordIndex [ %s ] }\n}\n") % (diffuse[0],diffuse[1],diffuse[2],pts,ci)
w("30_color.wrl", "#VRML V2.0 utf8\n" + vrml_shape(-2.4,(0.95,0.3,0.2),TRIS[:6])
  + vrml_shape(2.4,(0.2,0.45,0.95),TRIS[6:]))

# 8) X3D XML：2 个 Shape 各带 Material diffuseColor
def x3d_shape(dx, diffuse, tris):
    pts = " ".join("%g %g %g" % (V[i][0]+dx, V[i][1], V[i][2]) for i in range(8))
    ci = " ".join(" ".join(str(i) for i in t)+" -1" for t in tris)
    return ("<Shape><Appearance><Material diffuseColor='%g %g %g'/></Appearance>"
            "<IndexedFaceSet coordIndex='%s'><Coordinate point='%s'/></IndexedFaceSet></Shape>") % (
            diffuse[0],diffuse[1],diffuse[2],ci,pts)
w("31_color.x3d", '<?xml version="1.0"?><X3D><Scene>'
  + x3d_shape(-2.4,(0.95,0.3,0.2),TRIS[:6]) + x3d_shape(2.4,(0.2,0.45,0.95),TRIS[6:])
  + '</Scene></X3D>')

# 9) Collada DAE：2 个 effect / 2 组 triangles
pos_txt = " ".join("%g %g %g" % v for v in V)
idx_txt = " ".join(" ".join(str(i) for i in t) for t in TRIS)
dae = ['<?xml version="1.0"?>', '<COLLADA xmlns="http://www.collada.org/2005/11/COLLADASchema" version="1.4.1">',
 '<library_effects>',
 '<effect id="fx-red"><profile_COMMON><technique sid="common"><lambert><diffuse><color sid="diffuse">0.95 0.25 0.25 1</color></diffuse></lambert></technique></profile_COMMON></effect>',
 '<effect id="fx-blue"><profile_COMMON><technique sid="common"><lambert><diffuse><color sid="diffuse">0.22 0.45 0.95 1</color></diffuse></lambert></technique></profile_COMMON></effect>',
 '</library_effects>',
 '<library_materials><material id="m-red"><instance_effect url="#fx-red"/></material>',
 '<material id="m-blue"><instance_effect url="#fx-blue"/></material></library_materials>',
 '<library_geometries><geometry id="geo"><mesh>',
 '<source id="geo-pos"><float_array id="geo-pos-array" count="24">%s</float_array></source>' % pos_txt,
 '<vertices id="geo-vertices"><input semantic="POSITION" source="#geo-pos"/></vertices>',
 '<triangles material="sym-red" count="6"><input semantic="VERTEX" source="#geo-vertices" offset="0"/><p>%s</p></triangles>' % " ".join(" ".join(str(i) for i in t) for t in TRIS[:6]),
 '<triangles material="sym-blue" count="6"><input semantic="VERTEX" source="#geo-vertices" offset="0"/><p>%s</p></triangles>' % " ".join(" ".join(str(i) for i in t) for t in TRIS[6:]),
 '</mesh></geometry></library_geometries>',
 '<library_visual_scenes><visual_scene id="vs"><node><instance_geometry url="#geo"><bind_material><technique_common>',
 '<instance_material symbol="sym-red" target="#m-red"/>',
 '<instance_material symbol="sym-blue" target="#m-blue"/>',
 '</technique_common></bind_material></instance_geometry></node></visual_scene></library_visual_scenes>',
 '<scene><instance_visual_scene url="#vs"/></scene></COLLADA>']
w("32_color.dae", "\n".join(dae))

# 10) VTK：POINT_DATA / COLOR_SCALARS
vtk = ["# vtk DataFile Version 3.0","v1.7.0 color scalars","ASCII","DATASET POLYDATA",
       "POINTS 8 float"]
for x,y,z in V: vtk.append("%g %g %g" % (x,y,z))
vtk.append("POLYGONS 6 30")
for q in QUADS: vtk.append("4 " + " ".join(str(i) for i in q))
vtk += ["POINT_DATA 8","COLOR_SCALARS rgb 3"]
for i in range(8):
    r,g,b = [int(round(c*255)) for c in FACE_RGB[i % 6]]
    vtk.append("%d %d %d" % (r,g,b))
w("33_color.vtk", "\n".join(vtk)+"\n")

# 11) 二进制 STL：attribute 里写 RGB555 面颜色
hdr = b"v1.7.0 colored binary STL".ljust(80, b"\0")
buf = bytearray(hdr + struct.pack("<I", len(TRIS)))
for qi, t in enumerate(TRIS):
    a,b,c = [V[i] for i in t]
    n = (0.0,0.0,1.0)
    buf.extend(struct.pack("<3f", *n))
    for p in (a,b,c): buf.extend(struct.pack("<3f", *p))
    r,g,b = [int(round(v*31)) for v in FACE_RGB[qi // 2]]
    attr = 0x8000 | (r<<10) | (g<<5) | b
    buf.extend(struct.pack("<H", attr))
w("34_color.stl", bytes(buf), True)

print("generated color samples:", ", ".join(sorted(
    f for f in os.listdir(OUT) if f[:2].isdigit() and int(f[:2]) >= 24)))
