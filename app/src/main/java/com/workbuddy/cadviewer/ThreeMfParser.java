package com.workbuddy.cadviewer;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 3MF (ZIP + XML) 模型解析器。
 * v1.7.0：读取 {@code <basematerials>} 的 displaycolor 与 {@code <colorgroup>}，
 * 按 triangle 的 pid / pindex / p1 给面着色。
 */
public class ThreeMfParser {

    public MeshParser.Mesh parse(InputStream in) throws IOException {
        ZipInputStream zin = new ZipInputStream(in);
        ZipEntry entry;
        IOException lastError = null;
        while ((entry = zin.getNextEntry()) != null) {
            String name = entry.getName().toLowerCase();
            if (name.endsWith(".model")) {
                try {
                    MeshParser.Mesh m = parseModelXml(zin);
                    if (m != null && m.positions != null && m.positions.length > 0) return m;
                } catch (Exception e) {
                    lastError = new IOException("3MF 解析失败: " + e.getMessage(), e);
                }
            }
        }
        if (lastError != null) throw lastError;
        throw new IOException("3MF 中未找到 3D 模型数据");
    }

    private MeshParser.Mesh parseModelXml(InputStream is) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setInput(is, null);

        List<float[]> verts = new ArrayList<>();
        List<int[]> faces = new ArrayList<>();
        List<float[]> faceColors = new ArrayList<>();
        HashMap<String, float[]> props = new HashMap<>();   // "pid#index" → RGB
        String curGroup = null;
        int groupCount = 0;
        boolean anyColor = false;

        int ev = p.getEventType();
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = local(p.getName());
                if (tag.equals("basematerials") || tag.equals("colorgroup")) {
                    curGroup = p.getAttributeValue(null, "id");
                    groupCount = 0;
                } else if (tag.equals("base") || tag.equals("color")) {
                    if (curGroup != null) {
                        String hex = p.getAttributeValue(null, "displaycolor");
                        if (hex == null) hex = p.getAttributeValue(null, "color");
                        float[] c = hex != null ? MeshParser.parseColor(hex) : null;
                        if (c != null) {
                            props.put(curGroup + "#" + groupCount, c);
                            anyColor = true;
                        }
                    }
                    groupCount++;
                } else if (tag.equals("vertex")) {
                    verts.add(new float[]{
                            attrF(p, "x"), attrF(p, "y"), attrF(p, "z")});
                } else if (tag.equals("triangle")) {
                    faces.add(new int[]{attrI(p, "v1"), attrI(p, "v2"), attrI(p, "v3")});
                    String pid = p.getAttributeValue(null, "pid");
                    String pi = p.getAttributeValue(null, "p1");
                    if (pi == null) pi = p.getAttributeValue(null, "pindex");
                    float[] c = null;
                    if (pid != null && pi != null) c = props.get(pid.trim() + "#" + pi.trim());
                    if (c == null && pid != null) c = props.get(pid.trim() + "#0");
                    faceColors.add(c);
                    if (c != null) anyColor = true;
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String tag = local(p.getName());
                if (tag.equals("basematerials") || tag.equals("colorgroup")) curGroup = null;
            }
            ev = p.next();
        }

        // 3MF 顶点索引按 object 分段，此处统一累积（索引偏移在各 object 内连续，
        // 简化处理：全局连续索引 —— 对单 object/多 mesh 常见情况有效）
        List<Float> pos = new ArrayList<>();
        List<Float> col = new ArrayList<>();
        for (int fi = 0; fi < faces.size(); fi++) {
            int[] f = faces.get(fi);
            float[] c = fi < faceColors.size() ? faceColors.get(fi) : null;
            float[] rgb = c == null ? new float[]{1f, 1f, 1f} : c;
            for (int k = 0; k < 3; k++) {
                int vi = f[k];
                if (vi < 0 || vi >= verts.size()) continue;
                float[] v = verts.get(vi);
                pos.add(v[0]); pos.add(v[1]); pos.add(v[2]);
                col.add(rgb[0]); col.add(rgb[1]); col.add(rgb[2]);
            }
        }
        float[] arr = new float[pos.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = pos.get(i);
        if (arr.length == 0) return null;
        float[] carr = null;
        if (anyColor && col.size() == pos.size()) {
            carr = new float[col.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = col.get(i);
        }
        return MeshParser.buildMesh(arr, carr);
    }

    private static String local(String name) {
        if (name == null) return "";
        int i = name.indexOf(':');
        return (i >= 0 ? name.substring(i + 1) : name).toLowerCase();
    }

    private static float attrF(XmlPullParser p, String name) {
        String v = p.getAttributeValue(null, name);
        try { return v != null ? Float.parseFloat(v) : 0f; } catch (Exception e) { return 0f; }
    }

    private static int attrI(XmlPullParser p, String name) {
        String v = p.getAttributeValue(null, name);
        try { return v != null ? Integer.parseInt(v) : 0; } catch (Exception e) { return 0; }
    }
}
