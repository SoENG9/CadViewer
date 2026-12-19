// verify_step_color.cpp — 宿主端验证 STEP/IGES 面颜色（v1.9.0）
//
// 用途：
//   gen <out.step>     用 XCAF 生成一份六面六色的 STEP 内置示例
//   verify <in.step>   用与 jni/step_jni.cpp 完全相同的 XCAF 读取 + 逐面取色逻辑读回，
//                     统计 stride=9 输出里的非白颜色，验证彩色路径确实生效
//
// 编译（宿主 OCCT，非 Android）：
//   g++ -std=c++17 -O2 -I$OCCT_HOST/include/opencascade \
//       tools/verify_step_color.cpp -Wl,--start-group \
//       $OCCT_HOST/lin64/gcc/lib/*.a -Wl,--end-group \
//       -lpthread -ldl -o /tmp/verify_step_color

#include <cstdio>
#include <cstring>
#include <cmath>
#include <map>
#include <string>
#include <vector>

#include <STEPCAFControl_Reader.hxx>
#include <IGESCAFControl_Reader.hxx>
#include <STEPCAFControl_Writer.hxx>
#include <IGESCAFControl_Writer.hxx>
#include <XCAFApp_Application.hxx>
#include <TDocStd_Document.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_ColorType.hxx>
#include <Quantity_Color.hxx>
#include <TDF_LabelSequence.hxx>
#include <TCollection_ExtendedString.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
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

// ---- 与 jni/step_jni.cpp 一致的取色 / 三角化逻辑 ----
static void faceColor(const Handle(XCAFDoc_ColorTool)& ct, const TopoDS_Face& face,
                      float& r, float& g, float& b) {
    r = g = b = 1.f;
    if (ct.IsNull()) return;
    try {
        Quantity_Color col(1., 1., 1., Quantity_TOC_RGB);
        bool found = ct->GetColor(face, XCAFDoc_ColorSurf, col)
                  || ct->GetColor(face, XCAFDoc_ColorGen, col)
                  || ct->GetColor(face, XCAFDoc_ColorCurv, col);
        if (!found) return;
        r = (float)col.Red(); g = (float)col.Green(); b = (float)col.Blue();
    } catch (Standard_Failure) { }
}

static int tessellate(const TopoDS_Shape& shape, const Handle(XCAFDoc_ColorTool)& ct,
                      std::vector<float>& out) {
    BRepMesh_IncrementalMesh mesher(shape, 0.1, Standard_True, 0.25, Standard_True);
    int tris = 0;
    for (TopExp_Explorer exp(shape, TopAbs_FACE); exp.More(); exp.Next()) {
        const TopoDS_Face& face = TopoDS::Face(exp.Current());
        float cr, cg, cb;
        faceColor(ct, face, cr, cg, cb);
        TopLoc_Location loc;
        Handle(Poly_Triangulation) tri = BRep_Tool::Triangulation(face, loc);
        if (tri.IsNull() || tri->NbTriangles() == 0) continue;
        const gp_Trsf& trsf = loc.Transformation();
        for (int i = 1; i <= tri->NbTriangles(); ++i) {
            int a = 0, b = 0, c = 0;
            Poly_Triangle pt = tri->Triangle(i);
            pt.Get(a, b, c);
            gp_Pnt p1 = tri->Node(a).Transformed(trsf);
            gp_Pnt p2 = tri->Node(b).Transformed(trsf);
            gp_Pnt p3 = tri->Node(c).Transformed(trsf);
            double ux = p2.X() - p1.X(), uy = p2.Y() - p1.Y(), uz = p2.Z() - p1.Z();
            double vx = p3.X() - p1.X(), vy = p3.Y() - p1.Y(), vz = p3.Z() - p1.Z();
            double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            double len = sqrt(nx * nx + ny * ny + nz * nz);
            if (len < 1e-12) continue;
            nx /= len; ny /= len; nz /= len;
            const double xs[3] = {p1.X(), p2.X(), p3.X()};
            const double ys[3] = {p1.Y(), p2.Y(), p3.Y()};
            const double zs[3] = {p1.Z(), p2.Z(), p3.Z()};
            for (int k = 0; k < 3; ++k) {
                out.push_back((float)xs[k]); out.push_back((float)ys[k]); out.push_back((float)zs[k]);
                out.push_back((float)nx); out.push_back((float)ny); out.push_back((float)nz);
                out.push_back(cr); out.push_back(cg); out.push_back(cb);
            }
            ++tris;
        }
    }
    return tris;
}

static bool readCaf(const std::string& p, const std::string& e,
                    Handle(TDocStd_Document)& doc,
                    Handle(XCAFDoc_ShapeTool)& st, Handle(XCAFDoc_ColorTool)& ct) {
    Handle(XCAFApp_Application) app = XCAFApp_Application::GetApplication();
    app->NewDocument(TCollection_ExtendedString("CadViewer"), doc);
    if (doc.IsNull()) return false;
    bool ok = false;
    if (e == "iges" || e == "igs") {
        IGESCAFControl_Reader rd; rd.SetColorMode(Standard_True);
        if (rd.ReadFile(p.c_str()) == IFSelect_RetDone) ok = rd.Transfer(doc);
    } else {
        STEPCAFControl_Reader rd; rd.SetColorMode(Standard_True);
        if (rd.ReadFile(p.c_str()) == IFSelect_RetDone) ok = rd.Transfer(doc);
    }
    if (!ok) return false;
    st = XCAFDoc_DocumentTool::ShapeTool(doc->Main());
    ct = XCAFDoc_DocumentTool::ColorTool(doc->Main());
    return !st.IsNull() && !ct.IsNull();
}

static int generate(const char* outPath) {
    Handle(XCAFApp_Application) app = XCAFApp_Application::GetApplication();
    Handle(TDocStd_Document) doc;
    app->NewDocument(TCollection_ExtendedString("CadViewer"), doc);
    Handle(XCAFDoc_ShapeTool) st = XCAFDoc_DocumentTool::ShapeTool(doc->Main());
    Handle(XCAFDoc_ColorTool) ct = XCAFDoc_DocumentTool::ColorTool(doc->Main());

    TopoDS_Shape box = BRepPrimAPI_MakeBox(20., 20., 20.).Shape();
    st->AddShape(box, Standard_False);
    const double cols[6][3] = {
        {1., 0., 0.}, {0., 1., 0.}, {0., 0., 1.},
        {1., 1., 0.}, {1., 0., 1.}, {0., 1., 1.}
    };
    int i = 0, okCount = 0;
    for (TopExp_Explorer exp(box, TopAbs_FACE); exp.More(); exp.Next(), ++i) {
        Quantity_Color c(cols[i % 6][0], cols[i % 6][1], cols[i % 6][2], Quantity_TOC_RGB);
        if (ct->SetColor(exp.Current(), c, XCAFDoc_ColorSurf)) okCount++;
    }
    printf("faces=%d  colored=%d\n", i, okCount);
    std::string op(outPath);
    bool iges = op.size() >= 4 && (op.substr(op.size() - 4) == ".igs"
                                 || op.substr(op.size() - 5) == ".iges");
    if (iges) {
        IGESCAFControl_Writer w;
        w.SetColorMode(Standard_True);
        if (!w.Transfer(doc)) { printf("TRANSFER_FAIL\n"); return 2; }
        bool s = w.Write(outPath);
        printf("WRITE=%d path=%s\n", (int)s, outPath);
        return s ? 0 : 3;
    }
    STEPCAFControl_Writer w;
    w.SetColorMode(Standard_True);
    if (!w.Transfer(doc)) { printf("TRANSFER_FAIL\n"); return 2; }
    IFSelect_ReturnStatus s = w.Write(outPath);
    printf("WRITE=%d path=%s\n", (int)s, outPath);
    return s == IFSelect_RetDone ? 0 : 3;
}

static int verify(const char* inPath) {
    std::string p(inPath);
    std::string e = p.size() >= 4 ? p.substr(p.size() - 4) : "";
    for (size_t k = 0; k < e.size(); ++k) e[k] = (char)tolower(e[k]);
    if (e.size() >= 1 && e[0] == '.') e = e.substr(1);
    Handle(TDocStd_Document) doc;
    Handle(XCAFDoc_ShapeTool) st;
    Handle(XCAFDoc_ColorTool) ct;
    if (!readCaf(p, e, doc, st, ct)) { printf("READ_CAF_FAIL\n"); return 2; }
    TDF_LabelSequence labels;
    st->GetFreeShapes(labels);
    if (labels.Length() == 0) { printf("NO_FREE_SHAPES\n"); return 3; }
    TopoDS_Shape shape;
    if (labels.Length() == 1) shape = st->GetShape(labels.Value(1));
    else {
        TopoDS_Compound comp; BRep_Builder b; b.MakeCompound(comp);
        for (Standard_Integer k = 1; k <= labels.Length(); ++k) {
            TopoDS_Shape s = st->GetShape(labels.Value(k));
            if (!s.IsNull()) b.Add(comp, s);
        }
        shape = comp;
    }
    std::vector<float> out;
    int tris = tessellate(shape, ct, out);
    if (tris == 0 || out.size() % 9 != 0) { printf("TESSELLATE_FAIL\n"); return 4; }

    std::map<std::string, int> hist;
    int nonWhite = 0;
    for (size_t o = 0; o < out.size(); o += 9) {
        float r = out[o + 6], g = out[o + 7], b = out[o + 8];
        char key[64];
        snprintf(key, sizeof(key), "%.2f,%.2f,%.2f", r, g, b);
        hist[key]++;
        if (r < 0.999f || g < 0.999f || b < 0.999f) nonWhite++;
    }
    printf("tris=%d  stride9_floats=%zu  colors=%zu  nonWhiteVerts=%d\n",
           tris, out.size(), hist.size(), nonWhite);
    for (std::map<std::string, int>::iterator it = hist.begin(); it != hist.end(); ++it)
        printf("  color[%s] x %d\n", it->first.c_str(), it->second);
    bool pass = nonWhite > 0 && hist.size() >= 3;
    printf("%s\n", pass ? "STEP_COLOR_OK" : "STEP_COLOR_FAIL");
    return pass ? 0 : 5;
}

int main(int argc, char** argv) {
    if (argc < 3) { printf("usage: verify_step_color gen|verify <file>\n"); return 1; }
    if (strcmp(argv[1], "gen") == 0) return generate(argv[2]);
    if (strcmp(argv[1], "verify") == 0) return verify(argv[2]);
    return 1;
}
