// step_jni.cpp — STEP(AP203/AP214/AP242)/IGES -> 三角网格 JNI 封装
// 基于 Open CASCADE Technology (OCCT) 7.8.1，LGPL-2.1（带例外条款）开源许可。
//
// v1.9.0：新增 nativeToMeshColored，走 XCAF 文档读取面样式颜色：
//   STEPCAFControl_Reader / IGESCAFControl_Reader -> TDocStd_Document
//   -> XCAFDoc_ColorTool::GetColor(face, ColorSurf/Gen/Curv) -> 每顶点 RGB。
// 输出 stride=9：x,y,z,nx,ny,nz,r,g,b；无颜色的面为 (1,1,1)，
// Java 侧若判定全白则丢弃 colors，回退原灰白。
// 旧 nativeToMesh（stride=6）保留为回退路径，CAF 读取失败时仍可正常显示几何。

#include <jni.h>
#include <string>
#include <vector>
#include <cmath>

#include <STEPControl_Reader.hxx>
#include <IGESControl_Reader.hxx>
#include <STEPCAFControl_Reader.hxx>
#include <IGESCAFControl_Reader.hxx>
#include <XCAFApp_Application.hxx>
#include <TDocStd_Document.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_ColorType.hxx>
#include <Quantity_Color.hxx>
#include <TDF_LabelSequence.hxx>
#include <TCollection_ExtendedString.hxx>
#include <BRep_Builder.hxx>
#include <TopoDS_Compound.hxx>
#include <IFSelect_ReturnStatus.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <TopoDS_Shape.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Face.hxx>
#include <TopExp_Explorer.hxx>
#include <TopAbs_ShapeEnum.hxx>
#include <BRep_Tool.hxx>
#include <TopLoc_Location.hxx>
#include <Poly_Triangulation.hxx>
#include <Poly_Triangle.hxx>
#include <gp_Pnt.hxx>
#include <gp_Trsf.hxx>
#include <Standard_Version.hxx>

// 逐面取颜色：优先面颜色，其次通用色、曲线色；取不到返回白色。
static void faceColor(const Handle(XCAFDoc_ColorTool)& colorTool,
                      const TopoDS_Face& face, float& r, float& g, float& b) {
    r = g = b = 1.0f;
    if (colorTool.IsNull()) return;
    try {
        Quantity_Color col(1.0, 1.0, 1.0, Quantity_TOC_RGB);
        bool found = colorTool->GetColor(face, XCAFDoc_ColorSurf, col)
                  || colorTool->GetColor(face, XCAFDoc_ColorGen, col)
                  || colorTool->GetColor(face, XCAFDoc_ColorCurv, col);
        if (!found) return;
        r = (float)col.Red();
        g = (float)col.Green();
        b = (float)col.Blue();
        if (r < 0.f) r = 0.f; else if (r > 1.f) r = 1.f;
        if (g < 0.f) g = 0.f; else if (g > 1.f) g = 1.f;
        if (b < 0.f) b = 0.f; else if (b > 1.f) b = 1.f;
    } catch (Standard_Failure) { }
}

// 把 shape 全部三角面写入 out。stride=6 或 9（含颜色）。返回三角形数量。
static int tessellateShape(const TopoDS_Shape& shape,
                           const Handle(XCAFDoc_ColorTool)& colorTool,
                           bool colored, std::vector<float>& out) {
    BRepMesh_IncrementalMesh mesher(shape, 0.1, Standard_True, 0.25, Standard_True);

    int triCount = 0;
    for (TopExp_Explorer exp(shape, TopAbs_FACE); exp.More(); exp.Next()) {
        const TopoDS_Face& face = TopoDS::Face(exp.Current());
        const TopAbs_Orientation ori = face.Orientation();
        float cr = 1.f, cg = 1.f, cb = 1.f;
        if (colored) faceColor(colorTool, face, cr, cg, cb);

        TopLoc_Location loc;
        Handle(Poly_Triangulation) tri = BRep_Tool::Triangulation(face, loc);
        if (tri.IsNull() || tri->NbTriangles() == 0) continue;

        const gp_Trsf& trsf = loc.Transformation();
        const int nt = tri->NbTriangles();

        for (int i = 1; i <= nt; ++i) {
            int a = 0, b = 0, c = 0;
#if OCC_VERSION_HEX >= 0x070600
            Poly_Triangle pt = tri->Triangle(i);
#else
            const Poly_Triangle& pt = tri->Triangle(i);
#endif
            pt.Get(a, b, c);
            if (ori == TopAbs_REVERSED) { int t = b; b = c; c = t; }
            if (a < 1 || b < 1 || c < 1
                || a > tri->NbNodes() || b > tri->NbNodes() || c > tri->NbNodes()) continue;

            gp_Pnt p1 = tri->Node(a).Transformed(trsf);
            gp_Pnt p2 = tri->Node(b).Transformed(trsf);
            gp_Pnt p3 = tri->Node(c).Transformed(trsf);

            double ux = p2.X() - p1.X(), uy = p2.Y() - p1.Y(), uz = p2.Z() - p1.Z();
            double vx = p3.X() - p1.X(), vy = p3.Y() - p1.Y(), vz = p3.Z() - p1.Z();
            double nx = uy * vz - uz * vy;
            double ny = uz * vx - ux * vz;
            double nz = ux * vy - uy * vx;
            double len = sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-12) continue;
            nx /= len; ny /= len; nz /= len;

            const double xs[3] = { p1.X(), p2.X(), p3.X() };
            const double ys[3] = { p1.Y(), p2.Y(), p3.Y() };
            const double zs[3] = { p1.Z(), p2.Z(), p3.Z() };
            for (int k = 0; k < 3; ++k) {
                out.push_back((float)xs[k]);
                out.push_back((float)ys[k]);
                out.push_back((float)zs[k]);
                out.push_back((float)nx);
                out.push_back((float)ny);
                out.push_back((float)nz);
                if (colored) {
                    out.push_back(cr);
                    out.push_back(cg);
                    out.push_back(cb);
                }
            }
            ++triCount;
        }
    }
    return triCount;
}

static jfloatArray toJava(JNIEnv* env, const std::vector<float>& out) {
    jfloatArray arr = env->NewFloatArray((jsize)out.size());
    if (!arr) return NULL;
    env->SetFloatArrayRegion(arr, 0, (jsize)out.size(), &out[0]);
    return arr;
}

static void pathOf(JNIEnv* env, jstring jPath, jstring jExt,
                   std::string& p, std::string& e) {
    const char* path = jPath ? env->GetStringUTFChars(jPath, NULL) : NULL;
    const char* ext = jExt ? env->GetStringUTFChars(jExt, NULL) : NULL;
    p = path ? path : "";
    e = ext ? ext : "";
    if (path) env->ReleaseStringUTFChars(jPath, path);
    if (ext) env->ReleaseStringUTFChars(jExt, ext);
}

// ---- 旧路径：STEPControl_Reader，stride=6，无颜色（回退用） ----
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_workbuddy_cadviewer_StepParser_nativeToMesh(JNIEnv* env, jclass, jstring jPath, jstring jExt) {
    std::string p, e;
    pathOf(env, jPath, jExt, p, e);
    if (p.empty()) return NULL;

    TopoDS_Shape shape;
    try {
        if (e == "iges" || e == "igs") {
            IGESControl_Reader reader;
            if (reader.ReadFile(p.c_str()) != IFSelect_RetDone) return NULL;
            reader.TransferRoots();
            shape = reader.OneShape();
        } else {
            STEPControl_Reader reader;
            if (reader.ReadFile(p.c_str()) != IFSelect_RetDone) return NULL;
            reader.TransferRoots();
            shape = reader.OneShape();
        }
    } catch (Standard_Failure) {
        return NULL;
    }
    if (shape.IsNull()) return NULL;

    std::vector<float> out;
    int tris = 0;
    try {
        tris = tessellateShape(shape, Handle(XCAFDoc_ColorTool)(), false, out);
    } catch (Standard_Failure) {
        return NULL;
    }
    if (tris == 0) return NULL;
    return toJava(env, out);
}

// ---- v1.9.0：XCAF 彩色路径，stride=9 ----
static bool readCaf(const std::string& p, const std::string& e,
                    Handle(TDocStd_Document)& doc,
                    Handle(XCAFDoc_ShapeTool)& shapeTool,
                    Handle(XCAFDoc_ColorTool)& colorTool) {
    Handle(XCAFApp_Application) app = XCAFApp_Application::GetApplication();
    app->NewDocument(TCollection_ExtendedString("CadViewer"), doc);
    if (doc.IsNull()) return false;
    bool ok = false;
    if (e == "iges" || e == "igs") {
        IGESCAFControl_Reader reader;
        reader.SetColorMode(Standard_True);
        if (reader.ReadFile(p.c_str()) == IFSelect_RetDone) ok = reader.Transfer(doc);
    } else {
        STEPCAFControl_Reader reader;
        reader.SetColorMode(Standard_True);
        if (reader.ReadFile(p.c_str()) == IFSelect_RetDone) ok = reader.Transfer(doc);
    }
    if (!ok) return false;
    shapeTool = XCAFDoc_DocumentTool::ShapeTool(doc->Main());
    colorTool = XCAFDoc_DocumentTool::ColorTool(doc->Main());
    return !shapeTool.IsNull() && !colorTool.IsNull();
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_workbuddy_cadviewer_StepParser_nativeToMeshColored(JNIEnv* env, jclass,
                                                             jstring jPath, jstring jExt) {
    std::string p, e;
    pathOf(env, jPath, jExt, p, e);
    if (p.empty()) return NULL;

    try {
        Handle(TDocStd_Document) doc;
        Handle(XCAFDoc_ShapeTool) shapeTool;
        Handle(XCAFDoc_ColorTool) colorTool;
        if (!readCaf(p, e, doc, shapeTool, colorTool)) return NULL;

        TDF_LabelSequence labels;
        shapeTool->GetFreeShapes(labels);
        if (labels.Length() == 0) return NULL;

        TopoDS_Shape shape;
        if (labels.Length() == 1) {
            shape = shapeTool->GetShape(labels.Value(1));
        } else {
            TopoDS_Compound comp;
            BRep_Builder builder;
            builder.MakeCompound(comp);
            for (Standard_Integer i = 1; i <= labels.Length(); ++i) {
                TopoDS_Shape s = shapeTool->GetShape(labels.Value(i));
                if (!s.IsNull()) builder.Add(comp, s);
            }
            shape = comp;
        }
        if (shape.IsNull()) return NULL;

        std::vector<float> out;
        int tris = tessellateShape(shape, colorTool, true, out);
        if (tris == 0) return NULL;
        return toJava(env, out);
    } catch (Standard_Failure) {
        return NULL;
    }
}
