package com.workbuddy.cadviewer;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * PLY 解析器：支持 ascii / binary_little_endian / binary_big_endian。
 * v1.7.0：读取 vertex 的 red/green/blue（或 r/g/b、diffuse_*）顶点色与 face 的面颜色。
 */
public class PlyParser {

    public MeshParser.Mesh parse(InputStream in) throws IOException {
        byte[] data = readAll(in);
        // 找到 "end_header" 之后的位置
        String headText = findHeader(data);
        String[] headerLines = headText.split("\r?\n");

        String format = "ascii";
        List<Element> elements = new ArrayList<>();
        Element cur = null;
        for (String line : headerLines) {
            line = line.trim();
            String[] t = line.split("\\s+");
            if (t.length == 0) continue;
            switch (t[0]) {
                case "format":
                    format = t.length >= 2 ? t[1] : "ascii";
                    break;
                case "element":
                    cur = new Element(t.length >= 3 ? t[1] : "", t.length >= 3 ? Integer.parseInt(t[2]) : 0);
                    elements.add(cur);
                    break;
                case "property":
                    if (cur != null) {
                        boolean isList = t.length >= 2 && t[1].equals("list");
                        if (isList) {
                            // "property list <countType> <itemType> <name>"
                            cur.props.add(new Prop(t.length >= 5 ? t[4] : "",
                                    true, t.length >= 4 ? t[3] : "int",
                                    t.length >= 3 ? t[2] : "uchar"));
                            cur.recordSize = -1; // 含 list 属性：记录大小不定
                        } else {
                            String name = t.length >= 3 ? t[2] : "";
                            cur.props.add(new Prop(name, false, t[1], null));
                            if (cur.recordSize >= 0) cur.recordSize += typeSize(t[1]);
                        }
                    }
                    break;
                default:
                    break;
            }
        }

        int headerLen = headText.length();
        // 跳过 end_header 行的剩余换行
        while (headerLen < data.length && (data[headerLen] == '\r' || data[headerLen] == '\n')) headerLen++;

        if (format.equals("ascii")) {
            return parseAscii(new String(data, headerLen, data.length - headerLen,
                    Charset.forName("UTF-8")), elements);
        }
        return parseBinary(data, headerLen, elements,
                format.equals("binary_little_endian"));
    }

    private static String findHeader(byte[] data) throws IOException {
        String s = new String(data, 0, Math.min(data.length, 65536), Charset.forName("ISO-8859-1"));
        int idx = s.indexOf("end_header");
        if (idx < 0) throw new IOException("PLY 头部无效（未找到 end_header）");
        int nl = s.indexOf('\n', idx);
        return nl >= 0 ? s.substring(0, nl + 1) : s.substring(0, idx + 10);
    }

    private static MeshParser.Mesh parseAscii(String text, List<Element> elements) {
        List<String> tokens = new ArrayList<>();
        for (String line : text.split("\r?\n")) {
            String l = line.trim();
            if (!l.isEmpty() && !l.startsWith("comment") && !l.startsWith("obj_info")) {
                for (String t : l.split("\\s+")) tokens.add(t);
            }
        }
        int ti = 0;
        List<float[]> verts = new ArrayList<>();
        List<int[]> faces = new ArrayList<>();
        List<float[]> faceColors = new ArrayList<>();
        boolean vertexColored = false;
        for (Element el : elements) {
            int xi = el.indexOf("x"), yi = el.indexOf("y"), zi = el.indexOf("z");
            int[] ci = el.colorIndices();
            if (el.name.equals("vertex")) {
                vertexColored = ci[0] >= 0 && ci[1] >= 0 && ci[2] >= 0;
                for (int k = 0; k < el.count; k++) {
                    float x = 0, y = 0, z = 0, r = 1, g = 1, b = 1;
                    for (int pi = 0; pi < el.props.size() && ti < tokens.size(); pi++) {
                        float v = parseFloat(tokens.get(ti++));
                        if (pi == xi) x = v;
                        else if (pi == yi) y = v;
                        else if (pi == zi) z = v;
                        else if (pi == ci[0]) r = normColor(v, el.props.get(pi));
                        else if (pi == ci[1]) g = normColor(v, el.props.get(pi));
                        else if (pi == ci[2]) b = normColor(v, el.props.get(pi));
                    }
                    verts.add(new float[]{x, y, z, r, g, b});
                }
            } else if (el.name.equals("face")) {
                for (int k = 0; k < el.count && ti < tokens.size(); k++) {
                    int[] f = null;
                    float[] fc = null;
                    for (Prop pr : el.props) {
                        if (pr.isList) {
                            if (ti >= tokens.size()) break;
                            int n = (int) parseFloat(tokens.get(ti++));
                            if (n < 0 || n > 100000) break;
                            f = new int[n];
                            for (int m = 0; m < n && ti < tokens.size(); m++) {
                                f[m] = (int) parseFloat(tokens.get(ti++));
                            }
                        } else {
                            if (ti >= tokens.size()) break;
                            float v = parseFloat(tokens.get(ti++));
                            int idx = el.indexOf(pr.name);
                            if (idx == ci[0]) { if (fc == null) fc = new float[]{1, 1, 1}; fc[0] = normColor(v, pr); }
                            else if (idx == ci[1]) { if (fc == null) fc = new float[]{1, 1, 1}; fc[1] = normColor(v, pr); }
                            else if (idx == ci[2]) { if (fc == null) fc = new float[]{1, 1, 1}; fc[2] = normColor(v, pr); }
                        }
                    }
                    if (f != null) { faces.add(f); faceColors.add(fc); }
                }
            } else {
                ti = skipElement(el, ti, tokens);
            }
        }
        return build(verts, faces, faceColors, vertexColored);
    }

    private static int skipElement(Element el, int ti, List<String> tokens) {
        for (int k = 0; k < el.count && ti < tokens.size(); k++) {
            for (Prop p : el.props) {
                if (p.isList) {
                    if (ti >= tokens.size()) return ti;
                    int n = (int) parseFloat(tokens.get(ti++));
                    ti = Math.min(tokens.size(), ti + n);
                } else {
                    ti++;
                }
            }
        }
        return ti;
    }

    private static MeshParser.Mesh parseBinary(byte[] data, int off, List<Element> elements,
                                               boolean littleEndian) {
        List<float[]> verts = new ArrayList<>();
        List<int[]> faces = new ArrayList<>();
        List<float[]> faceColors = new ArrayList<>();
        boolean vertexColored = false;
        for (Element el : elements) {
            int xi = el.indexOf("x"), yi = el.indexOf("y"), zi = el.indexOf("z");
            int[] ci = el.colorIndices();
            for (int k = 0; k < el.count && off < data.length; k++) {
                if (el.name.equals("vertex")) {
                    vertexColored = ci[0] >= 0 && ci[1] >= 0 && ci[2] >= 0;
                    int p = off;
                    float x = 0, y = 0, z = 0, r = 1, g = 1, b = 1;
                    for (int pi = 0; pi < el.props.size(); pi++) {
                        Prop pr = el.props.get(pi);
                        if (p + typeSize(pr.type) > data.length) break;
                        float v = readScalar(data, p, pr.type, littleEndian);
                        if (pi == xi) x = v;
                        else if (pi == yi) y = v;
                        else if (pi == zi) z = v;
                        else if (pi == ci[0]) r = normColor(v, pr);
                        else if (pi == ci[1]) g = normColor(v, pr);
                        else if (pi == ci[2]) b = normColor(v, pr);
                        p += typeSize(pr.type);
                    }
                    verts.add(new float[]{x, y, z, r, g, b});
                    off += el.recordSize > 0 ? el.recordSize : p - off;
                } else if (el.name.equals("face")) {
                    int p = off;
                    int[] f = null;
                    float[] fc = null;
                    for (int pi = 0; pi < el.props.size(); pi++) {
                        Prop pr = el.props.get(pi);
                        if (pr.isList) {
                            int cnt = (int) readScalar(data, p, pr.countType, littleEndian);
                            p += typeSize(pr.countType);
                            if (cnt < 0 || cnt > 100000) break;
                            f = new int[cnt];
                            for (int m = 0; m < cnt; m++) {
                                f[m] = (int) readScalar(data, p, pr.type, littleEndian);
                                p += typeSize(pr.type);
                            }
                        } else {
                            float v = readScalar(data, p, pr.type, littleEndian);
                            p += typeSize(pr.type);
                            if (pi == ci[0]) { if (fc == null) fc = new float[]{1, 1, 1}; fc[0] = normColor(v, pr); }
                            else if (pi == ci[1]) { if (fc == null) fc = new float[]{1, 1, 1}; fc[1] = normColor(v, pr); }
                            else if (pi == ci[2]) { if (fc == null) fc = new float[]{1, 1, 1}; fc[2] = normColor(v, pr); }
                        }
                    }
                    off = p;
                    if (f != null) { faces.add(f); faceColors.add(fc); }
                } else {
                    off += el.recordSize > 0 ? el.recordSize : 0;
                    if (el.recordSize <= 0) break; // 无法跳过的元素，停止
                }
            }
        }
        return build(verts, faces, faceColors, vertexColored);
    }

    /** 顶点色 / 面色展开成与 positions 等长的每顶点 RGB。 */
    private static MeshParser.Mesh build(List<float[]> verts, List<int[]> faces,
                                         List<float[]> faceColors, boolean vertexColored) {
        List<Float> pos = new ArrayList<>();
        List<Float> col = new ArrayList<>();
        boolean any = vertexColored;
        for (int fi = 0; fi < faces.size(); fi++) {
            int[] f = faces.get(fi);
            float[] fc = fi < faceColors.size() ? faceColors.get(fi) : null;
            for (int k = 1; k + 1 < f.length; k++) { // 扇形三角化
                addTri(pos, col, verts, f[0], f[k], f[k + 1], fc);
                if (fc != null) any = true;
            }
        }
        float[] arr = new float[pos.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = pos.get(i).floatValue();
        float[] carr = null;
        if (any && col.size() == pos.size()) {
            carr = new float[col.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = col.get(i).floatValue();
        }
        return MeshParser.buildMesh(arr, carr);
    }

    private static void addTri(List<Float> pos, List<Float> col, List<float[]> v,
                               int a, int b, int c, float[] faceColor) {
        if (a < 0 || b < 0 || c < 0 || a >= v.size() || b >= v.size() || c >= v.size()) return;
        int[] ids = {a, b, c};
        for (int id : ids) {
            float[] p = v.get(id);
            pos.add(p[0]); pos.add(p[1]); pos.add(p[2]);
            if (faceColor != null) {
                col.add(faceColor[0]); col.add(faceColor[1]); col.add(faceColor[2]);
            } else if (p.length >= 6) {
                col.add(p[3]); col.add(p[4]); col.add(p[5]);
            } else {
                col.add(1f); col.add(1f); col.add(1f);
            }
        }
    }

    private static float parseFloat(String s) {
        try { return Float.parseFloat(s); } catch (Exception ignored) { return 0f; }
    }

    /** 颜色归一化：uchar/uint8→/255，ushort→/65535，float 通常已是 0–1。 */
    private static float normColor(float v, Prop p) {
        String t = p.type;
        if (t.equals("uchar") || t.equals("uint8") || t.equals("char") || t.equals("int8")
                || t.equals("uint8u") || t.equals("int8u")) return MeshParser.clamp01(v / 255f);
        if (t.equals("ushort") || t.equals("uint16") || t.equals("short") || t.equals("int16"))
            return MeshParser.clamp01(v / 65535f);
        return MeshParser.clamp01(v > 1.001f ? v / 255f : v);
    }

    // ---------- 基础结构 ----------

    private static class Prop {
        final String name;
        final boolean isList;
        final String type;       // 标量类型或列表元素类型
        final String countType;  // 列表计数类型
        Prop(String name, boolean isList, String type, String countType) {
            this.name = name;
            this.isList = isList;
            this.type = type;
            this.countType = countType;
        }
    }

    private static class Element {
        final String name;
        final int count;
        final List<Prop> props = new ArrayList<>();
        int recordSize = 0; // 二进制模式固定记录大小；含 list 属性时为 -1

        Element(String name, int count) { this.name = name; this.count = count; }

        int indexOf(String propName) {
            for (int i = 0; i < props.size(); i++) {
                if (!props.get(i).isList && props.get(i).name.equals(propName)) return i;
            }
            return -1;
        }

        /** red/green/blue 系属性下标（找不到为 -1）。 */
        int[] colorIndices() {
            int[] out = {-1, -1, -1};
            for (int i = 0; i < props.size(); i++) {
                if (props.get(i).isList) continue;
                String n = props.get(i).name.toLowerCase();
                if (n.equals("red") || n.equals("r") || n.equals("diffuse_red")) out[0] = i;
                else if (n.equals("green") || n.equals("g") || n.equals("diffuse_green")) out[1] = i;
                else if (n.equals("blue") || n.equals("b") || n.equals("diffuse_blue")) out[2] = i;
            }
            return out;
        }

        Prop listProp() {
            for (Prop p : props) if (p.isList) return p;
            return null;
        }
    }

    private static int typeSize(String t) {
        switch (t) {
            case "char": case "int8": case "uchar": case "uint8":
            case "int8u": case "uint8u":
                return 1;
            case "short": case "int16": case "ushort": case "uint16":
                return 2;
            case "int": case "int32": case "uint": case "uint32":
            case "long": case "int64": case "ulong": case "uint64":
            case "float": case "float32":
                return 4;
            case "double": case "float64":
                return 8;
            default:
                return 4;
        }
    }

    private static float readScalar(byte[] d, int off, String type, boolean le) {
        switch (type) {
            case "float": case "float32":
                return le ? leFloat(d, off) : beFloat(d, off);
            case "double": case "float64":
                return (float) (le ? leDouble(d, off) : beDouble(d, off));
            default: {
                int v = le ? leInt(d, off, typeSize(type)) : beInt(d, off, typeSize(type));
                // 有符号类型需扩展符号
                int size = typeSize(type);
                if (size < 4) {
                    if (type.startsWith("char") || type.startsWith("short")
                            || type.startsWith("int")) {
                        int shift = (4 - size) * 8;
                        v = (v << shift) >> shift;
                    }
                }
                return v;
            }
        }
    }

    private static int leInt(byte[] b, int off, int size) {
        int v = 0;
        for (int i = 0; i < size; i++) v |= (b[off + i] & 0xFF) << (8 * i);
        return v;
    }

    private static int beInt(byte[] b, int off, int size) {
        int v = 0;
        for (int i = 0; i < size; i++) v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }

    private static float leFloat(byte[] b, int off) {
        return Float.intBitsToFloat(leInt(b, off, 4));
    }

    private static float beFloat(byte[] b, int off) {
        return Float.intBitsToFloat(beInt(b, off, 4));
    }

    private static double leDouble(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v |= (b[off + i] & 0xFFL) << (8 * i);
        return Double.longBitsToDouble(v);
    }

    private static double beDouble(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[off + i] & 0xFFL);
        return Double.longBitsToDouble(v);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
