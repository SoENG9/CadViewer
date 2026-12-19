package com.workbuddy.cadviewer;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * X3D / VRML 的 XML 编码解析器。
 *
 * <p>支持 {@code IndexedFaceSet coordIndex}（-1 分段的面，扇形三角化）、
 * {@code IndexedTriangleSet index}、{@code TriangleSet}，以及 Coordinate 的
 * DEF / USE 复用。坐标系为 X3D 标准的 Y 轴向上（zUp=false）。</p>
 *
 * <p>v1.7.0：读取 {@code <Material diffuseColor>} 与 {@code <Color color>} / colorIndex，
 * 按 Shape / 顶点着色。纯 Java DOM，Android 与桌面 JVM 均可运行。</p>
 */
public class X3dXmlParser {

    public MeshParser.Mesh parse(InputStream in) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        disableExternalEntities(f);
        Document doc = f.newDocumentBuilder().parse(in);

        // 预收集所有带 DEF 的 Coordinate，供 USE 引用
        HashMap<String, float[]> defs = new HashMap<>();
        NodeList allCoords = doc.getElementsByTagName("Coordinate");
        for (int i = 0; i < allCoords.getLength(); i++) {
            Element e = (Element) allCoords.item(i);
            String def = e.getAttribute("DEF");
            if (def != null && def.length() > 0 && e.hasAttribute("point")) {
                defs.put(def.trim(), parseFloats(e.getAttribute("point")));
            }
        }

        ArrayList<Float> out = new ArrayList<>();
        ArrayList<Float> outCol = new ArrayList<>();
        boolean any = false;

        NodeList ifs = doc.getElementsByTagName("IndexedFaceSet");
        for (int i = 0; i < ifs.getLength(); i++) {
            Element e = (Element) ifs.item(i);
            float[] pts = resolveCoord(e, defs);
            int[] idx = parseInts(e.getAttribute("coordIndex"));
            if (pts.length < 9 || idx.length == 0) continue;
            PaintSet ps = paintSet(e);
            if (ps.any()) any = true;
            // 按 -1 分段，每段做扇形三角化
            int start = 0;
            for (int p = 0; p <= idx.length; p++) {
                if (p == idx.length || idx[p] < 0) {
                    int n = p - start;
                    for (int k = 1; k + 1 < n; k++) {
                        emitTri(out, outCol, pts, idx[start], idx[start + k], idx[start + k + 1], ps);
                    }
                    start = p + 1;
                }
            }
        }

        NodeList its = doc.getElementsByTagName("IndexedTriangleSet");
        for (int i = 0; i < its.getLength(); i++) {
            Element e = (Element) its.item(i);
            float[] pts = resolveCoord(e, defs);
            int[] idx = parseInts(e.getAttribute("index"));
            if (pts.length < 9 || idx.length < 3) continue;
            PaintSet ps = paintSet(e);
            if (ps.any()) any = true;
            for (int p = 0; p + 2 < idx.length; p += 3) {
                emitTri(out, outCol, pts, idx[p], idx[p + 1], idx[p + 2], ps);
            }
        }

        NodeList tss = doc.getElementsByTagName("TriangleSet");
        for (int i = 0; i < tss.getLength(); i++) {
            Element e = (Element) tss.item(i);
            float[] pts = resolveCoord(e, defs);
            PaintSet ps = paintSet(e);
            if (ps.any()) any = true;
            int vi = 0;
            for (int p = 0; p + 8 < pts.length; p += 9) {
                boolean good = true;
                for (int k = 0; k < 9; k++) if (!ok(pts[p + k])) { good = false; break; }
                if (!good) continue;
                float[] a = ps.at(vi), b = ps.at(vi + 1), c = ps.at(vi + 2);
                vi += 3;
                for (int k = 0; k < 9; k++) out.add(Float.valueOf(pts[p + k]));
                outCol.add(a[0]); outCol.add(a[1]); outCol.add(a[2]);
                outCol.add(b[0]); outCol.add(b[1]); outCol.add(b[2]);
                outCol.add(c[0]); outCol.add(c[1]); outCol.add(c[2]);
            }
        }

        if (out.size() < 9) throw new Exception("X3D XML 中未找到可显示的三角面");
        float[] pos = new float[out.size()];
        for (int i = 0; i < pos.length; i++) pos[i] = out.get(i).floatValue();
        float[] carr = null;
        if (any && outCol.size() == out.size()) {
            carr = new float[outCol.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = outCol.get(i).floatValue();
        }
        MeshParser.Mesh m = MeshParser.buildMesh(pos, carr);
        m.zUp = false; // X3D / VRML 为 Y 轴向上
        return m;
    }

    /** 一个几何节点的着色方案：Shape 的 Material diffuseColor + Color 节点 / colorIndex。 */
    private static final class PaintSet {
        float[] diffuse;
        float[][] colors;
        int[] cidx;
        boolean any() { return diffuse != null || (colors != null && colors.length > 0); }
        float[] at(int vi) {
            if (colors != null) {
                int ci = cidx != null ? (vi < cidx.length ? cidx[vi] : -1) : vi;
                if (ci >= 0 && ci < colors.length) return colors[ci];
            }
            return diffuse != null ? diffuse : WHITE;
        }
    }

    private static final float[] WHITE = {1f, 1f, 1f};

    private static PaintSet paintSet(Element geom) {
        PaintSet ps = new PaintSet();
        Node shape = geom.getParentNode();
        while (shape != null && !"Shape".equalsIgnoreCase(local(shape.getNodeName())))
            shape = shape.getParentNode();
        if (shape instanceof Element) {
            for (Element mat : byLocal((Element) shape, "Material")) {
                ps.diffuse = MeshParser.parseColor(mat.getAttribute("diffuseColor"));
                if (ps.diffuse != null) break;
            }
        }
        ArrayList<Element> colorNodes = byLocal(geom, "Color");
        if (colorNodes.isEmpty() && shape instanceof Element)
            colorNodes = byLocal((Element) shape, "Color");
        for (Element c : colorNodes) {
            float[] raw = parseFloats(c.getAttribute("color"));
            if (raw.length >= 3) {
                ps.colors = new float[raw.length / 3][];
                for (int i = 0; i < ps.colors.length; i++)
                    ps.colors[i] = new float[]{clamp(raw[i * 3]), clamp(raw[i * 3 + 1]),
                            clamp(raw[i * 3 + 2])};
                break;
            }
        }
        String ci = geom.getAttribute("colorIndex");
        if (ci != null && !ci.trim().isEmpty()) ps.cidx = parseInts(ci);
        return ps;
    }

    private static float clamp(float v) { return MeshParser.clamp01(v > 1.001f ? v / 255f : v); }

    private static String local(String n) {
        if (n == null) return "";
        int i = n.indexOf(':');
        return i >= 0 ? n.substring(i + 1) : n;
    }

    private static ArrayList<Element> byLocal(Element parent, String name) {
        ArrayList<Element> out = new ArrayList<>();
        NodeList all = parent.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Node n = all.item(i);
            if (n instanceof Element && local(n.getNodeName()).equalsIgnoreCase(name))
                out.add((Element) n);
        }
        return out;
    }

    private static void emitTri(ArrayList<Float> out, ArrayList<Float> outCol,
                                float[] pts, int a, int b, int c, PaintSet ps) {
        int ia = a * 3, ib = b * 3, ic = c * 3;
        if (ia < 0 || ib < 0 || ic < 0
                || ia + 2 >= pts.length || ib + 2 >= pts.length || ic + 2 >= pts.length) return;
        float ax = pts[ia], ay = pts[ia + 1], az = pts[ia + 2];
        float bx = pts[ib], by = pts[ib + 1], bz = pts[ib + 2];
        float cx = pts[ic], cy = pts[ic + 1], cz = pts[ic + 2];
        if (!ok(ax) || !ok(ay) || !ok(az) || !ok(bx) || !ok(by) || !ok(bz)
                || !ok(cx) || !ok(cy) || !ok(cz)) return;
        out.add(Float.valueOf(ax)); out.add(Float.valueOf(ay)); out.add(Float.valueOf(az));
        out.add(Float.valueOf(bx)); out.add(Float.valueOf(by)); out.add(Float.valueOf(bz));
        out.add(Float.valueOf(cx)); out.add(Float.valueOf(cy)); out.add(Float.valueOf(cz));
        float[] ca = ps.at(a), cb = ps.at(b), cc = ps.at(c);
        for (float[] q : new float[][]{ca, cb, cc}) {
            outCol.add(q[0]); outCol.add(q[1]); outCol.add(q[2]);
        }
    }

    /** 禁止加载外部 DTD / 实体，避免 XXE 与离线环境下的网络阻塞。 */
    static void disableExternalEntities(DocumentBuilderFactory f) {
        String[] feats = {
                "http://apache.org/xml/features/nonvalidating/load-external-dtd",
                "http://xml.org/sax/features/external-general-entities",
                "http://xml.org/sax/features/external-parameter-entities",
        };
        for (int i = 0; i < feats.length; i++) {
            try { f.setFeature(feats[i], false); } catch (Exception ignored) { }
        }
    }

    /** 取节点下的 Coordinate：优先 point 属性，其次 USE 引用已收集的 DEF。 */
    private static float[] resolveCoord(Element parent, HashMap<String, float[]> defs) {
        NodeList cs = parent.getElementsByTagName("Coordinate");
        for (int i = 0; i < cs.getLength(); i++) {
            Element c = (Element) cs.item(i);
            if (c.hasAttribute("point")) return parseFloats(c.getAttribute("point"));
            String use = c.getAttribute("USE");
            if (use != null && use.length() > 0) {
                float[] p = defs.get(use.trim());
                if (p != null) return p;
            }
        }
        // 兼容 X3D 的 <Coordinate point=.../> 放在兄弟节点（Coord DEF/USE 变体）
        return new float[0];
    }

    private static boolean ok(float v) { return !Float.isNaN(v) && !Float.isInfinite(v); }

    private static float[] parseFloats(String s) {
        if (s == null) return new float[0];
        ArrayList<Float> v = new ArrayList<>();
        String[] t = s.trim().split("[\\s,]+");
        for (int i = 0; i < t.length; i++) {
            if (t[i].isEmpty()) continue;
            try { v.add(Float.valueOf(Float.parseFloat(t[i]))); } catch (Exception ignored) { }
        }
        float[] a = new float[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i).floatValue();
        return a;
    }

    private static int[] parseInts(String s) {
        if (s == null) return new int[0];
        ArrayList<Integer> v = new ArrayList<>();
        String[] t = s.trim().split("[\\s,]+");
        for (int i = 0; i < t.length; i++) {
            if (t[i].isEmpty()) continue;
            try { v.add(Integer.valueOf(Integer.parseInt(t[i]))); } catch (Exception ignored) { }
        }
        int[] a = new int[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i).intValue();
        return a;
    }
}
