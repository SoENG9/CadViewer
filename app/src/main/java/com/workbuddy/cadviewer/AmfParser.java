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
 * AMF（Additive Manufacturing File, ISO/ASTM 52915）网格解析器。
 *
 * <p>读取每个 {@code <object><mesh>} 内的 {@code <vertices><vertex><coordinates>}
 * 与 {@code <volume><triangle>}，按 mesh 局部索引展开为三角面。支持多个 object /
 * 多个 volume，以及 {@code <vertex>} 下直接写 x/y/z 的变体。</p>
 *
 * <p>v1.7.0：读取 {@code <material><color><r/g/b>} 与 volume 的 materialid，
 * 按 volume 给三角面着色；triangle 内嵌 color 可覆盖。忽略 constellation 与 metadata。</p>
 *
 * <p>纯 Java DOM，Android 与桌面 JVM 均可运行，不依赖任何原生库。</p>
 */
public class AmfParser {

    public MeshParser.Mesh parse(InputStream in) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        X3dXmlParser.disableExternalEntities(f);
        Document doc = f.newDocumentBuilder().parse(in);

        // 材质 id → RGB
        HashMap<String, float[]> materials = new HashMap<>();
        NodeList ms = doc.getElementsByTagName("material");
        for (int i = 0; i < ms.getLength(); i++) {
            Element mat = (Element) ms.item(i);
            String id = mat.getAttribute("id");
            float[] c = colorOf(mat);
            if (id != null && !id.isEmpty() && c != null) materials.put(id.trim(), c);
        }

        ArrayList<Float> out = new ArrayList<>();
        ArrayList<Float> outCol = new ArrayList<>();
        boolean any = false;
        NodeList meshes = doc.getElementsByTagName("mesh");
        for (int mi = 0; mi < meshes.getLength(); mi++) {
            Element mesh = (Element) meshes.item(mi);

            ArrayList<float[]> verts = new ArrayList<>();
            NodeList vs = mesh.getElementsByTagName("vertex");
            for (int vi = 0; vi < vs.getLength(); vi++) {
                Element v = (Element) vs.item(vi);
                NodeList cs = v.getElementsByTagName("coordinates");
                if (cs.getLength() > 0) {
                    Element c = (Element) cs.item(0);
                    float[] triple = parseTriple(c.getTextContent());
                    if (triple != null) {
                        verts.add(triple); // <coordinates>1 2 3</coordinates> 文本写法
                    } else {
                        verts.add(new float[]{
                                childFloat(c, v, "x"), childFloat(c, v, "y"), childFloat(c, v, "z")});
                    }
                } else {
                    verts.add(new float[]{
                            childFloat(v, v, "x"), childFloat(v, v, "y"), childFloat(v, v, "z")});
                }
            }
            if (verts.isEmpty()) continue;

            NodeList volumes = mesh.getElementsByTagName("volume");
            if (volumes.getLength() > 0) {
                for (int vi2 = 0; vi2 < volumes.getLength(); vi2++) {
                    Element vol = (Element) volumes.item(vi2);
                    float[] col = materials.get(vol.getAttribute("materialid").trim());
                    emitTriangles(vol.getElementsByTagName("triangle"), verts, col, out, outCol);
                    if (col != null) any = true;
                }
            } else {
                emitTriangles(mesh.getElementsByTagName("triangle"), verts, null, out, outCol);
            }
        }

        if (out.size() < 9) throw new Exception("AMF 中未找到可显示的三角面");
        float[] pos = new float[out.size()];
        for (int i = 0; i < pos.length; i++) pos[i] = out.get(i).floatValue();
        float[] carr = null;
        if (any && outCol.size() == out.size()) {
            carr = new float[outCol.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = outCol.get(i).floatValue();
        }
        MeshParser.Mesh m = MeshParser.buildMesh(pos, carr);
        m.zUp = true;
        return m;
    }

    private static void emitTriangles(NodeList tris, ArrayList<float[]> verts, float[] defaultCol,
                                      ArrayList<Float> out, ArrayList<Float> outCol) {
        for (int ti = 0; ti < tris.getLength(); ti++) {
            Element t = (Element) tris.item(ti);
            int a = childInt(t, "v1", -1);
            int b = childInt(t, "v2", -1);
            int c = childInt(t, "v3", -1);
            if (a < 0 || b < 0 || c < 0 || a >= verts.size()
                    || b >= verts.size() || c >= verts.size()) continue;
            float[] pa = verts.get(a), pb = verts.get(b), pc = verts.get(c);
            if (!ok(pa) || !ok(pb) || !ok(pc)) continue;
            float[] col = colorOf(t);
            if (col == null) col = defaultCol;
            float[] rgb = col == null ? new float[]{1f, 1f, 1f} : col;
            float[][] points = {pa, pb, pc};
            for (float[] p : points) {
                for (int k = 0; k < 3; k++) out.add(Float.valueOf(p[k]));
                outCol.add(rgb[0]); outCol.add(rgb[1]); outCol.add(rgb[2]);
            }
        }
    }

    /** <color><r>0.5</r><g>..</g><b>..</b></color> → RGB；解析不到返回 null。 */
    private static float[] colorOf(Element parent) {
        NodeList cs = parent.getElementsByTagName("color");
        for (int i = 0; i < cs.getLength(); i++) {
            Element c = (Element) cs.item(i);
            float r = childFloat(c, c, "r"), g = childFloat(c, c, "g"), b = childFloat(c, c, "b");
            if (r == 0 && g == 0 && b == 0 && c.getElementsByTagName("r").getLength() == 0) continue;
            return new float[]{MeshParser.clamp01(r), MeshParser.clamp01(g), MeshParser.clamp01(b)};
        }
        return null;
    }

    /** 兼容 <coordinates>1 2 3</coordinates> 空白分隔写法；不是恰好 3 个数则返回 null。 */
    private static float[] parseTriple(String s) {
        if (s == null) return null;
        String[] t = s.trim().split("[\\s,]+");
        if (t.length != 3) return null;
        float[] r = new float[3];
        for (int i = 0; i < 3; i++) {
            try { r[i] = Float.parseFloat(t[i]); } catch (Exception e) { return null; }
        }
        return r;
    }

    /** 优先从 coordinates 节点读 x/y/z，读不到再退回 vertex 节点。 */
    private static float childFloat(Element primary, Element fallback, String tag) {
        NodeList nl = primary.getElementsByTagName(tag);
        if (nl.getLength() == 0 && fallback != primary) nl = fallback.getElementsByTagName(tag);
        if (nl.getLength() == 0) return 0f;
        String s = nl.item(0).getTextContent();
        if (s == null) return 0f;
        try { return Float.parseFloat(s.trim()); } catch (Exception e) { return 0f; }
    }

    private static int childInt(Element parent, String tag, int def) {
        NodeList nl = parent.getElementsByTagName(tag);
        if (nl.getLength() == 0) return def;
        String s = nl.item(0).getTextContent();
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static boolean ok(float[] p) {
        return p != null && p.length >= 3
                && !Float.isNaN(p[0]) && !Float.isNaN(p[1]) && !Float.isNaN(p[2])
                && !Float.isInfinite(p[0]) && !Float.isInfinite(p[1]) && !Float.isInfinite(p[2]);
    }
}
