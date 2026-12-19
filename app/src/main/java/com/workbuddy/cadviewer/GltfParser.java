package com.workbuddy.cadviewer;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * glTF 2.0 解析器（.gltf 内嵌 data URI / .glb 二进制）。
 * 支持节点矩阵/TRS 变换、多 primitive 网格、索引三角形；不支持外部 .bin 和贴图。
 */
public class GltfParser {

    // ---------- 4x4 列主序矩阵工具 ----------

    private static float[] mul4(float[] A, float[] B) {
        float[] o = new float[16];
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                o[c * 4 + r] = A[r] * B[c * 4] + A[4 + r] * B[c * 4 + 1]
                        + A[8 + r] * B[c * 4 + 2] + A[12 + r] * B[c * 4 + 3];
            }
        }
        return o;
    }

    private static float[] trs(float[] t, float[] q, float[] s) {
        // 四元数 -> 矩阵
        float x = q[0], y = q[1], z = q[2], w = q[3];
        float x2 = x + x, y2 = y + y, z2 = z + z;
        float xx = x * x2, xy = x * y2, xz = x * z2;
        float yy = y * y2, yz = y * z2, zz = z * z2;
        float wx = w * x2, wy = w * y2, wz = w * z2;
        float[] R = {
                1 - (yy + zz), xy + wz, xz - wy, 0,
                xy - wz, 1 - (xx + zz), yz + wx, 0,
                xz + wy, yz - wx, 1 - (xx + yy), 0,
                0, 0, 0, 1
        };
        float[] M = R;
        // 乘缩放
        for (int c = 0; c < 3; c++) {
            M[c * 4] *= s[0]; M[c * 4 + 1] *= s[1]; M[c * 4 + 2] *= s[2];
        }
        M[12] = t[0]; M[13] = t[1]; M[14] = t[2];
        return M;
    }

    public MeshParser.Mesh parse(InputStream in, String filename) throws IOException {
        byte[] data = readAll(in);
        String name = filename == null ? "" : filename.toLowerCase();

        byte[] binChunk = null;
        String jsonText;
        if (name.endsWith(".glb") || (data.length >= 4 && data[0] == 'g'
                && data[1] == 'l' && data[2] == 'T' && data[3] == 'F')) {
            // GLB: 12 字节头 + JSON chunk + BIN chunk
            int ver = leInt(data, 4, 4);
            int totalLen = leInt(data, 8, 4);
            int off = 12;
            jsonText = null;
            while (off + 8 <= data.length && off < totalLen) {
                int chunkLen = leInt(data, off, 4);
                int chunkType = leInt(data, off + 4, 4);
                off += 8;
                if (chunkType == 0x4E4F534A) { // 'JSON'
                    jsonText = new String(data, off, chunkLen, Charset.forName("UTF-8"));
                } else if (chunkType == 0x004E4942) { // 'BIN'
                    binChunk = new byte[chunkLen];
                    System.arraycopy(data, off, binChunk, 0, Math.min(chunkLen, data.length - off));
                }
                off += chunkLen;
            }
            if (jsonText == null) throw new IOException("GLB 中缺少 JSON 数据块");
        } else {
            jsonText = new String(data, Charset.forName("UTF-8"));
        }

        try {
            JSONObject root = new JSONObject(jsonText);
            return parseGltf(root, binChunk);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("glTF 解析失败: " + e.getMessage(), e);
        }
    }

    private byte[][] bufferBytes;
    private JSONObject[] bufferViews;
    private JSONObject[] accessors;
    private JSONObject[] meshes;
    private float[][] materialColors = new float[0][];
    private List<Float> outPos = new ArrayList<>();
    private List<Float> outCol = new ArrayList<>();
    private boolean anyColor = false;

    private MeshParser.Mesh parseGltf(JSONObject root, byte[] binChunk) throws Exception {
        JSONArray buffers = root.optJSONArray("buffers");
        int nb = buffers == null ? 0 : buffers.length();
        bufferBytes = new byte[nb][];
        for (int i = 0; i < nb; i++) {
            JSONObject b = buffers.getJSONObject(i);
            String uri = b.optString("uri", null);
            if (uri != null) {
                if (uri.startsWith("data:")) {
                    int comma = uri.indexOf(',');
                    bufferBytes[i] = Base64.decode(uri.substring(comma + 1), Base64.DEFAULT);
                } else {
                    throw new IOException("不支持外部 .bin 引用，请使用 .glb 或内嵌数据的 .gltf");
                }
            } else if (i == 0 && binChunk != null) {
                bufferBytes[i] = binChunk;
            } else {
                throw new IOException("glTF buffer 数据缺失");
            }
        }

        JSONArray views = root.optJSONArray("bufferViews");
        bufferViews = new JSONObject[views == null ? 0 : views.length()];
        for (int i = 0; i < bufferViews.length; i++) bufferViews[i] = views.getJSONObject(i);

        JSONArray accs = root.optJSONArray("accessors");
        accessors = new JSONObject[accs == null ? 0 : accs.length()];
        for (int i = 0; i < accessors.length; i++) accessors[i] = accs.getJSONObject(i);

        JSONArray meshArr = root.optJSONArray("meshes");
        meshes = new JSONObject[meshArr == null ? 0 : meshArr.length()];
        for (int i = 0; i < meshes.length; i++) meshes[i] = meshArr.getJSONObject(i);

        // v1.7.0：材质 baseColorFactor（含 KHR_materials_pbrSpecularGlossiness 的 diffuseFactor）
        JSONArray mats = root.optJSONArray("materials");
        materialColors = new float[mats == null ? 0 : mats.length()][];
        for (int i = 0; i < materialColors.length; i++) {
            JSONObject mat = mats.optJSONObject(i);
            if (mat == null) continue;
            JSONArray f = null;
            JSONObject pbr = mat.optJSONObject("pbrMetallicRoughness");
            if (pbr != null) f = pbr.optJSONArray("baseColorFactor");
            if (f == null) {
                JSONObject ext = mat.optJSONObject("extensions");
                if (ext != null) {
                    JSONObject sg = ext.optJSONObject("KHR_materials_pbrSpecularGlossiness");
                    if (sg != null) f = sg.optJSONArray("diffuseFactor");
                }
            }
            if (f != null && f.length() >= 3) {
                materialColors[i] = new float[]{(float) f.optDouble(0, 1),
                        (float) f.optDouble(1, 1), (float) f.optDouble(2, 1)};
                anyColor = true;
            }
        }

        outPos = new ArrayList<>();
        outCol = new ArrayList<>();

        JSONArray nodes = root.optJSONArray("nodes");
        // 遍历场景
        JSONArray scenes = root.optJSONArray("scenes");
        List<Integer> sceneNodes = new ArrayList<>();
        if (scenes != null && scenes.length() > 0) {
            JSONObject sc = scenes.getJSONObject(root.optInt("scene", 0));
            JSONArray sn = sc.optJSONArray("nodes");
            if (sn != null) for (int i = 0; i < sn.length(); i++) sceneNodes.add(sn.getInt(i));
        }
        if (sceneNodes.isEmpty() && nodes != null) {
            for (int i = 0; i < nodes.length(); i++) sceneNodes.add(i);
        }

        float[] ident = new float[16];
        ident[0] = ident[5] = ident[10] = ident[15] = 1;

        if (nodes != null) {
            for (int ni : sceneNodes) {
                walkNode(nodes, ni, ident);
            }
        }

        float[] arr = new float[outPos.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = outPos.get(i);
        if (arr.length == 0) throw new IOException("glTF 中未找到 POSITION 数据");
        float[] carr = null;
        if (anyColor && outCol.size() == outPos.size()) {
            carr = new float[outCol.size()];
            for (int i = 0; i < carr.length; i++) carr[i] = outCol.get(i);
        }
        MeshParser.Mesh m = MeshParser.buildMesh(arr, carr);
        m.zUp = false; // glTF 标准为 Y 轴向上
        return m;
    }

    private void walkNode(JSONArray nodes, int idx, float[] parent) throws Exception {
        if (idx < 0 || idx >= nodes.length()) return;
        JSONObject node = nodes.getJSONObject(idx);
        float[] local = parent;

        if (node.has("matrix")) {
            JSONArray ma = node.getJSONArray("matrix");
            float[] nm = new float[16];
            for (int i = 0; i < 16; i++) nm[i] = (float) ma.getDouble(i);
            local = mul4(parent, nm);
        } else if (node.has("translation") || node.has("rotation") || node.has("scale")) {
            float[] t = vec3(node.optJSONArray("translation"), 0, 0, 0);
            float[] s = vec3(node.optJSONArray("scale"), 1, 1, 1);
            float[] q = {0, 0, 0, 1};
            JSONArray qr = node.optJSONArray("rotation");
            if (qr != null && qr.length() == 4) {
                q[0] = (float) qr.getDouble(0); q[1] = (float) qr.getDouble(1);
                q[2] = (float) qr.getDouble(2); q[3] = (float) qr.getDouble(3);
            }
            local = mul4(parent, trs(t, q, s));
        }

        if (node.has("mesh")) {
            emitMesh(node.getInt("mesh"), local);
        }
        JSONArray children = node.optJSONArray("children");
        if (children != null) {
            for (int i = 0; i < children.length(); i++) {
                walkNode(nodes, children.getInt(i), local);
            }
        }
    }

    private void emitMesh(int meshIdx, float[] M) throws Exception {
        if (meshIdx < 0 || meshIdx >= meshes.length) return;
        JSONObject mesh = meshes[meshIdx];
        JSONArray prims = mesh.optJSONArray("primitives");
        if (prims == null) return;
        for (int i = 0; i < prims.length(); i++) {
            JSONObject prim = prims.getJSONObject(i);
            JSONObject attrs = prim.optJSONObject("attributes");
            if (attrs == null || !attrs.has("POSITION")) continue;
            float[] pos = readAccessor(accessors[attrs.getInt("POSITION")]);

            // v1.7.0：材质色 × COLOR_0 顶点色
            int mi = prim.optInt("material", -1);
            float[] mc = (mi >= 0 && mi < materialColors.length && materialColors[mi] != null)
                    ? materialColors[mi] : null;
            float[] vc = null;
            int vcComp = 0;
            if (attrs.has("COLOR_0")) {
                JSONObject ca = accessors[attrs.getInt("COLOR_0")];
                vc = readAccessor(ca);
                vcComp = "VEC4".equals(ca.optString("type")) ? 4 : 3;
                if (ca.optInt("componentType") != 5126) {
                    // ubyte/ushort 归一化：readAccessor 给的是原始整数值
                    float k = ca.optInt("componentType") == 5123 ? 1f / 65535f : 1f / 255f;
                    for (int q = 0; q < vc.length; q++) vc[q] *= k;
                }
                anyColor = true;
            }
            curR = mc != null ? mc[0] : 1f;
            curG = mc != null ? mc[1] : 1f;
            curB = mc != null ? mc[2] : 1f;
            curVC = vc;
            curVCComp = vcComp;

            // 三角形展开（有索引则按索引；PRIMITIVES 模式默认 TRIANGLES）
            JSONArray indicesAcc = null;
            if (prim.has("indices")) {
                // 单独读取索引
                int[] idx = readIndices(accessors[prim.getInt("indices")]);
                for (int k = 0; k + 2 < idx.length; k += 3) {
                    emitTri(pos, M, idx[k], idx[k + 1], idx[k + 2]);
                }
            } else {
                for (int k = 0; k + 5 < pos.length; k += 9) {
                    emitTri(pos, M, k / 3, k / 3 + 1, k / 3 + 2);
                }
            }
        }
    }

    private float curR = 1f, curG = 1f, curB = 1f;
    private float[] curVC;
    private int curVCComp;

    private int[] readIndices(JSONObject acc) throws Exception {
        float[] raw = readAccessor(acc);
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) out[i] = Math.round(raw[i]);
        return out;
    }

    private void emitTri(float[] pos, float[] M, int a, int b, int c) {
        emitV(pos, M, a); emitV(pos, M, b); emitV(pos, M, c);
    }

    private void emitV(float[] pos, float[] M, int vi) {
        int o = vi * 3;
        if (o + 2 >= pos.length) return;
        float x = pos[o], y = pos[o + 1], z = pos[o + 2];
        outPos.add(M[0] * x + M[4] * y + M[8] * z + M[12]);
        outPos.add(M[1] * x + M[5] * y + M[9] * z + M[13]);
        outPos.add(M[2] * x + M[6] * y + M[10] * z + M[14]);
        float r = curR, g = curG, b = curB;
        if (curVC != null) {
            int q = vi * curVCComp;
            if (q + 2 < curVC.length) {
                r *= curVC[q]; g *= curVC[q + 1]; b *= curVC[q + 2];
            }
        }
        outCol.add(MeshParser.clamp01(r));
        outCol.add(MeshParser.clamp01(g));
        outCol.add(MeshParser.clamp01(b));
    }

    // ---------- accessor 读取 ----------

    private float[] readAccessor(JSONObject acc) throws Exception {
        int viewIdx = acc.getInt("bufferView");
        JSONObject view = bufferViews[viewIdx];
        int bufIdx = view.getInt("buffer");
        byte[] buf = bufferBytes[bufIdx];

        int off = view.optInt("byteOffset", 0) + acc.optInt("byteOffset", 0);
        int compType = acc.getInt("componentType");
        String type = acc.getString("type");
        int ncomp;
        switch (type) {
            case "SCALAR": ncomp = 1; break;
            case "VEC2": ncomp = 2; break;
            case "VEC3": ncomp = 3; break;
            case "VEC4": case "MAT2": ncomp = 4; break;
            case "MAT3": ncomp = 9; break;
            case "MAT4": ncomp = 16; break;
            default: ncomp = 1;
        }
        int count = acc.getInt("count");
        int compSize = compSize(compType);
        int stride = view.optInt("byteStride", ncomp * compSize);
        if (stride < ncomp * compSize) stride = ncomp * compSize;

        float[] out = new float[count * ncomp];
        for (int i = 0; i < count; i++) {
            int p = off + i * stride;
            for (int c = 0; c < ncomp; c++) {
                out[i * ncomp + c] = readComp(buf, p + c * compSize, compType);
            }
        }
        return out;
    }

    private static int compSize(int componentType) {
        switch (componentType) {
            case 5120: case 5121: return 1; // byte / ubyte
            case 5122: case 5123: return 2; // short / ushort
            case 5124: case 5125: return 4; // int / uint
            case 5126: return 4;            // float
            default: return 4;
        }
    }

    private static float readComp(byte[] b, int off, int componentType) {
        switch (componentType) {
            case 5120: return (byte) b[off];
            case 5121: return (float) (b[off] & 0xFF);
            case 5122: return (short) (leInt(b, off, 2) << 16 >> 16);
            case 5123: return leInt(b, off, 2);
            case 5124: return leInt(b, off, 4);
            case 5125: return leInt(b, off, 4);
            case 5126: return Float.intBitsToFloat(leInt(b, off, 4));
            default: return 0;
        }
    }

    private static int leInt(byte[] b, int off, int size) {
        int v = 0;
        for (int i = 0; i < size; i++) v |= (b[off + i] & 0xFF) << (8 * i);
        return v;
    }

    private static float[] vec3(JSONArray a, float dx, float dy, float dz) throws Exception {
        if (a == null) return new float[]{dx, dy, dz};
        return new float[]{(float) a.getDouble(0), (float) a.getDouble(1), (float) a.getDouble(2)};
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
