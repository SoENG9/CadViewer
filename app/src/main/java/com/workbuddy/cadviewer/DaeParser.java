package com.workbuddy.cadviewer;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;

/**
 * Collada (.dae) 网格解析器：读取 source/float_array、vertices 的 POSITION 输入，
 * 展开 triangles / polylist / polygons 的 p 索引（支持多 input 的 offset/stride），
 * 输出三角网格。
 *
 * <p>v1.7.0：读取 effect 的 {@code <diffuse><color>}，经 material /
 * instance_material 的 symbol 映射到每个 primitive 的面颜色。</p>
 *
 * <p>纯 Java DOM 解析，Android 与桌面 JVM 均可运行。</p>
 */
public class DaeParser {

    public MeshParser.Mesh parse(InputStream in) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        X3dXmlParser.disableExternalEntities(f);
        Document doc = f.newDocumentBuilder().parse(in);

        HashMap<String, float[]> sources = new HashMap<>();
        NodeList srcs = doc.getElementsByTagName("source");
        for (int i = 0; i < srcs.getLength(); i++) {
            Element e = (Element) srcs.item(i);
            NodeList fa = e.getElementsByTagName("float_array");
            if (fa.getLength() > 0) {
                sources.put(e.getAttribute("id"), parseFloats(text(fa.item(0))));
            }
        }

        // effect id → diffuse 颜色
        HashMap<String, float[]> effects = new HashMap<>();
        NodeList effs = doc.getElementsByTagName("effect");
        for (int i = 0; i < effs.getLength(); i++) {
            Element e = (Element) effs.item(i);
            NodeList cs = e.getElementsByTagName("color");
            if (cs.getLength() > 0) {
                float[] c = MeshParser.parseColor(text(cs.item(0)));
                if (c != null) effects.put(e.getAttribute("id"), c);
            }
        }
        // material id → effect id
        HashMap<String, String> matToEffect = new HashMap<>();
        NodeList mats = doc.getElementsByTagName("material");
        for (int i = 0; i < mats.getLength(); i++) {
            Element e = (Element) mats.item(i);
            NodeList ies = e.getElementsByTagName("instance_effect");
            if (ies.getLength() > 0) {
                String url = ((Element) ies.item(0)).getAttribute("url");
                matToEffect.put(e.getAttribute("id"), ref(url));
            }
        }
        // instance_material symbol → 颜色
        HashMap<String, float[]> symbols = new HashMap<>();
        NodeList ims = doc.getElementsByTagName("instance_material");
        for (int i = 0; i < ims.getLength(); i++) {
            Element e = (Element) ims.item(i);
            String sym = e.getAttribute("symbol");
            String mid = ref(e.getAttribute("target"));
            String eid = matToEffect.get(mid);
            if (eid != null) {
                float[] c = effects.get(eid);
                if (c != null && sym != null && !sym.isEmpty()) symbols.put(sym, c);
            }
        }

        // vertices id -> POSITION source id
        HashMap<String, String> vertices = new HashMap<>();
        NodeList vs = doc.getElementsByTagName("vertices");
        for (int i = 0; i < vs.getLength(); i++) {
            Element e = (Element) vs.item(i);
            NodeList ins = e.getElementsByTagName("input");
            for (int j = 0; j < ins.getLength(); j++) {
                Element ie = (Element) ins.item(j);
                if ("POSITION".equalsIgnoreCase(ie.getAttribute("semantic"))) {
                    vertices.put(e.getAttribute("id"), ref(ie.getAttribute("source")));
                }
            }
        }

        ArrayList<Float> out = new ArrayList<>();
        ArrayList<Float> outCol = new ArrayList<>();
        boolean any = false;
        NodeList all = doc.getElementsByTagName("*");
        for (int i = 0; i < all.getLength(); i++) {
            Element prim = (Element) all.item(i);
            String tag = prim.getNodeName();
            boolean triangles = tag.equalsIgnoreCase("triangles");
            boolean polylist = tag.equalsIgnoreCase("polylist");
            boolean polygons = tag.equalsIgnoreCase("polygons");
            if (!triangles && !polylist && !polygons) continue;

            float[] col = symbols.get(prim.getAttribute("material"));
            if (col == null) col = new float[]{1f, 1f, 1f};
            else any = true;

            int voff = 0, stride = 1;
            String vertexSource = null;
            NodeList ins = prim.getElementsByTagName("input");
            for (int j = 0; j < ins.getLength(); j++) {
                Element ie = (Element) ins.item(j);
                int off = parseInt(ie.getAttribute("offset"), 0);
                stride = Math.max(stride, off + 1);
                if ("VERTEX".equalsIgnoreCase(ie.getAttribute("semantic"))) {
                    voff = off;
                    vertexSource = ref(ie.getAttribute("source"));
                }
            }
            if (vertexSource == null) continue;
            if (vertices.containsKey(vertexSource)) vertexSource = vertices.get(vertexSource);
            float[] pos = sources.get(vertexSource);
            if (pos == null || stride < 1) continue;

            if (polygons) {
                NodeList ps = prim.getElementsByTagName("p");
                for (int j = 0; j < ps.getLength(); j++) {
                    emitPolygon(parseInts(text(ps.item(j))), stride, voff, pos, out, outCol, col);
                }
            } else {
                int[] idx = parseInts(firstText(prim, "p"));
                if (idx.length == 0) continue;
                if (triangles) {
                    int tri = idx.length / stride / 3;
                    for (int t = 0; t < tri; t++) {
                        for (int k = 0; k < 3; k++) {
                            emit(idx[(t * 3 + k) * stride + voff], pos, out, outCol, col);
                        }
                    }
                } else { // polylist
                    int[] vc = parseInts(firstText(prim, "vcount"));
                    int base = 0;
                    for (int face = 0; face < vc.length; face++) {
                        int n = vc[face];
                        int first = -1, prev = -1;
                        for (int k = 0; k < n; k++) {
                            int at = (base + k) * stride + voff;
                            if (at >= idx.length) break;
                            int vi = idx[at];
                            if (k == 0) first = vi;
                            if (k >= 2) {
                                emit(first, pos, out, outCol, col);
                                emit(prev, pos, out, outCol, col);
                                emit(vi, pos, out, outCol, col);
                            }
                            prev = vi;
                        }
                        base += n;
                    }
                }
            }
        }
        if (out.size() < 9) throw new Exception("Collada 中未找到可显示的三角面");
        float[] arr = new float[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i).floatValue();
        float[] carr = null;
        if (any && outCol.size() == out.size()) {
            carr = new float[outCol.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = outCol.get(i).floatValue();
        }
        MeshParser.Mesh mesh = MeshParser.buildMesh(arr, carr);
        mesh.zUp = false; // Collada 规范为 Y 轴向上
        return mesh;
    }

    private static void emitPolygon(int[] poly, int stride, int voff,
                                    float[] pos, ArrayList<Float> out, ArrayList<Float> outCol,
                                    float[] col) {
        int n = poly.length / stride;
        if (n < 3) return;
        int first = poly[voff], prev = poly[voff];
        for (int k = 1; k < n; k++) {
            int vi = poly[k * stride + voff];
            if (k >= 2) {
                emit(first, pos, out, outCol, col);
                emit(prev, pos, out, outCol, col);
                emit(vi, pos, out, outCol, col);
            }
            prev = vi;
        }
    }

    private static void emit(int vi, float[] pos, ArrayList<Float> out,
                             ArrayList<Float> outCol, float[] col) {
        int p = vi * 3;
        if (p < 0 || p + 2 >= pos.length) return;
        out.add(Float.valueOf(pos[p]));
        out.add(Float.valueOf(pos[p + 1]));
        out.add(Float.valueOf(pos[p + 2]));
        outCol.add(col[0]); outCol.add(col[1]); outCol.add(col[2]);
    }

    private static String firstText(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        return nl.getLength() > 0 ? text(nl.item(0)) : "";
    }

    private static String text(org.w3c.dom.Node n) {
        String s = n.getTextContent();
        return s == null ? "" : s;
    }

    private static String ref(String s) {
        return s != null && s.startsWith("#") ? s.substring(1) : s;
    }

    private static float[] parseFloats(String s) {
        ArrayList<Float> v = new ArrayList<>();
        String[] t = s.trim().split("\\s+");
        for (int i = 0; i < t.length; i++) {
            try { v.add(Float.valueOf(Float.parseFloat(t[i]))); } catch (Exception ignored) { }
        }
        float[] a = new float[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i).floatValue();
        return a;
    }

    private static int[] parseInts(String s) {
        ArrayList<Integer> v = new ArrayList<>();
        String[] t = s.trim().split("\\s+");
        for (int i = 0; i < t.length; i++) {
            try { v.add(Integer.valueOf(Integer.parseInt(t[i]))); } catch (Exception ignored) { }
        }
        int[] a = new int[v.size()];
        for (int i = 0; i < a.length; i++) a[i] = v.get(i).intValue();
        return a;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
