package com.workbuddy.cadviewer;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * DXF 解析器（R12~R2018 ASCII）：
 * - TABLES：读取图层颜色（BYLAYER 256 解析）
 * - BLOCKS：块定义，INSERT 块引用（平移/缩放/旋转、嵌套、阵列）
 * - ENTITIES：LINE / CIRCLE / ARC / ELLIPSE / LWPOLYLINE(逐顶点凸度) / POLYLINE+VERTEX /
 *   TEXT(对齐点) / MTEXT(续行+格式清理) / ATTRIB / SPLINE(NURBS) / HATCH(边界) /
 *   LEADER / SOLID / TRACE / 3DFACE / POINT / DIMENSION(匿名块)
 * - 图纸空间实体 (67=1) 自动跳过
 */
public class DxfParser {

    public static class Entity {
        public int color = 0xFFFFFFFF;
        public String layer = "0";
        public String type;
        public float strokeWidth = 0f;
        public float[] pts;
        public boolean closed = false;
        public String text;
        public float tx, ty, theight;
        public int textAlign = 0;      // 0=左 1=居中 2=右
        public float px, py;
        public boolean isText = false, isPoint = false, isFilled = false;
    }

    public static class Result {
        public List<Entity> entities = new ArrayList<>();
        public float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        public float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        public boolean hasGeom = false;
        /** 图纸单位（来自 HEADER $INSUNITS），如 mm / cm / m / in；为空表示未声明。 */
        public String units = "";
        /**
         * 鲁棒 fit 包围盒：按坐标点分布的 2%~98% 分位数裁剪离群点后得到。
         * 部分 CAD 转换产物（尤其 LibreDWG）会带 1e20 之类的「无穷」哨兵或极少数
         * 远处废点，直接用 min/max 会把主图缩到几乎看不见。仅影响视图 fit 与默认字高，
         * 测量仍使用真实图纸坐标。未触发裁剪时与 min/max 相同。
         */
        public float fitMinX, fitMinY, fitMaxX, fitMaxY;
        public boolean hasFitBounds = false;

        /** 供视图查询：优先返回鲁棒包围盒，未计算时回退到原始 min/max。 */
        public float fMinX() { return hasFitBounds ? fitMinX : minX; }
        public float fMinY() { return hasFitBounds ? fitMinY : minY; }
        public float fMaxX() { return hasFitBounds ? fitMaxX : maxX; }
        public float fMaxY() { return hasFitBounds ? fitMaxY : maxY; }
    }

    /** AutoCAD $INSUNITS 代码 -> 单位名。 */
    private static String unitName(int u) {
        switch (u) {
            case 1: return "in";
            case 2: return "ft";
            case 3: return "mi";
            case 4: return "mm";
            case 5: return "cm";
            case 6: return "m";
            case 7: return "km";
            case 8: return "uin";
            case 9: return "mil";
            case 10: return "yd";
            case 11: return "A";
            case 12: return "nm";
            case 13: return "um";
            case 14: return "dm";
            case 15: return "dam";
            case 16: return "hm";
            case 20: return "pc";
            default: return "";
        }
    }

    // ---------- 内部表示：原始图元（尚未变换） ----------
    private static final int T_POLY = 0, T_TEXT = 1, T_POINT = 2, T_INSERT = 3;

    private static class Raw {
        int type;
        String dxfType;
        double[] pts;
        boolean closed, filled;
        String text;
        double x, y, h;            // TEXT: 位置/字高；POINT: 位置
        int align;                 // 文字水平对齐 0/1/2
        int color;                 // ACI 原始值 (0=BYBLOCK 256=BYLAYER)
        String layer = "0";
        // INSERT
        String block; double ix, iy, sx = 1, sy = 1, rot = 0; int cols = 1, rows = 1, colSp = 0, rowSp = 0;
    }

    private final List<String> codes = new ArrayList<>();
    private final List<String> values = new ArrayList<>();
    private final Map<String, Integer> layerColors = new HashMap<>();
    private final Map<String, List<Raw>> blocks = new HashMap<>();
    private final Map<String, double[]> blockBase = new HashMap<>();
    private final List<Raw> raws = new ArrayList<>();
    private int emitted = 0;
    private static final int MAX_EMIT = 400000, MAX_DEPTH = 24;

    public Result parse(InputStream in) throws IOException {
        readPairs(in);
        Result r = new Result();
        readUnits(r);
        parseTables();
        parseBlocks();
        parseEntitiesSection();
        // 图纸空间实体：只有当模型空间没有任何实体时才使用。
        // v1.28.0：传 drawPS=true，否则 emitList 会跳过全部 _PS 实体，导致整张图为空。
        List<Raw> ms = new ArrayList<>(), ps = new ArrayList<>();
        for (Raw w : raws) (w.dxfType.equals("_PS") ? ps : ms).add(w);
        boolean usePS = ms.isEmpty() && !ps.isEmpty();
        emitList(usePS ? ps : ms, IDENTITY, 256, r, usePS);
        // v1.28.0：若所有坐标都是哨兵导致 min/max 仍是初始极值，从实体里找第一个有限点
        // 重建一个最小可视范围，避免视图用 Float.MAX_VALUE 算出荒谬缩放而白屏。
        if (r.hasGeom && (r.minX > r.maxX || r.minY > r.maxY)) {
            boolean rebuilt = false;
            for (Entity e : r.entities) {
                double fx = Double.NaN, fy = Double.NaN;
                if (e.pts != null && e.pts.length >= 2) { fx = e.pts[0]; fy = e.pts[1]; }
                else if (e.isPoint) { fx = e.px; fy = e.py; }
                else if (e.isText) { fx = e.tx; fy = e.ty; }
                if (Double.isFinite(fx) && Double.isFinite(fy) && Math.abs(fx) < 1e18 && Math.abs(fy) < 1e18) {
                    r.minX = r.maxX = (float) fx;
                    r.minY = r.maxY = (float) fy;
                    rebuilt = true;
                    break;
                }
            }
            if (!rebuilt) {
                r.minX = r.minY = 0f;
                r.maxX = r.maxY = 100f;
            }
            r.hasFitBounds = false;
        }
        computeFitBounds(r);
        // 部分 CAD 导出的 TEXT/MTEXT 省略字高组码 40：按图幅估算默认高度回填，避免整条文字被丢弃
        if (r.hasGeom) {
            float span = Math.max(r.fMaxX() - r.fMinX(), r.fMaxY() - r.fMinY());
            if (!(span > 0)) span = 100f;
            float defH = span * 0.012f;
            if (defH <= 0) defH = 2.5f;
            for (Entity e : r.entities) {
                if (e.isText && e.theight <= 0) e.theight = defH;
            }
        }
        return r;
    }

    /**
     * 计算鲁棒 fit 包围盒：收集所有几何点，排除非有限值与哨兵（|v|>=1e18），
     * 按 2%~98% 分位数裁剪离群点。仅当裁剪后范围明显更小（不足原始 60%）时才启用，
     * 以免影响正常图纸。其他解析器（SVG/HPGL/G-code）不设置 hasFitBounds，自动回退。
     */
    private static void computeFitBounds(Result r) {
        if (!r.hasGeom || r.entities.isEmpty()) return;
        List<Float> xs = new ArrayList<>(), ys = new ArrayList<>();
        for (Entity e : r.entities) {
            if (e.pts == null) continue;
            for (int k = 0; k + 1 < e.pts.length; k += 2) {
                float x = e.pts[k], y = e.pts[k + 1];
                if (!isFinite(x) || !isFinite(y)) continue;
                if (Math.abs(x) >= 1e18f || Math.abs(y) >= 1e18f) continue;
                xs.add(Float.valueOf(x)); ys.add(Float.valueOf(y));
            }
        }
        if (xs.size() < 16) return;
        Collections.sort(xs); Collections.sort(ys);
        int n = xs.size();
        int lo = Math.max(0, (int) (n * 0.02f));
        int hi = Math.min(n - 1, (int) (n * 0.98f));
        float ax = xs.get(lo).floatValue(), bx = xs.get(hi).floatValue();
        float ay = ys.get(lo).floatValue(), by = ys.get(hi).floatValue();
        float rawSpan = Math.max(r.maxX - r.minX, r.maxY - r.minY);
        float clipSpan = Math.max(bx - ax, by - ay);
        r.fitMinX = ax; r.fitMinY = ay; r.fitMaxX = bx; r.fitMaxY = by;
        // 无论是否启用都填好值；只有明显缩小才标记启用
        if (clipSpan > 1e-6f && rawSpan > 0 && clipSpan < rawSpan * 0.6f) {
            r.hasFitBounds = true;
        }
    }

    private static boolean isFinite(float v) {
        return !Float.isNaN(v) && !Float.isInfinite(v);
    }

    /** 从 HEADER 读取 $INSUNITS（组码 9 后紧跟 70），供测量显示单位。 */
    private void readUnits(Result r) {
        int n = Math.min(codes.size(), values.size());
        for (int i = 0; i + 1 < n; i++) {
            if (codes.get(i).equals("9") && "$INSUNITS".equalsIgnoreCase(values.get(i).trim())) {
                for (int j = i + 1; j < Math.min(i + 5, n); j++) {
                    if (codes.get(j).equals("70")) {
                        try { r.units = unitName(Integer.parseInt(values.get(j).trim())); }
                        catch (Exception ignored) { }
                        return;
                    }
                }
            }
        }
    }

    private static final double[] IDENTITY = {1, 0, 0, 1, 0, 0};

    private void readPairs(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        byte[] data = bos.toByteArray();
        String text = new String(data, Charset.forName("UTF-8"));
        // 国内 CAD 图纸常用 GBK 编码；UTF-8 解码出现替换字符时自动回退
        if (text.indexOf(0xFFFD) >= 0) {
            try { text = new String(data, Charset.forName("GBK")); }
            catch (Exception ignored) { }
        }
        String[] rawLines = text.split("\r\n|\n|\r", -1);
        List<String> lines = new ArrayList<>(rawLines.length);
        for (String l : rawLines) lines.add(l.trim());
        // 组码行必然是整数；其他行（空行/垃圾）跳过。
        // 注意：code 后面的 value 行无条件消费（即使为空串，也是合法值）。
        for (int i = 0; i < lines.size(); ) {
            String c = lines.get(i);
            if (!isGroupCode(c)) { i++; continue; }
            if (i + 1 >= lines.size()) break;
            codes.add(c);
            values.add(lines.get(i + 1));
            i += 2;
        }
    }

    private static boolean isGroupCode(String s) {
        if (s == null || s.isEmpty()) return false;
        int i = (s.charAt(0) == '-') ? 1 : 0;
        if (i >= s.length()) return false;
        for (; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private String val(int i) { return i >= 0 && i < values.size() ? values.get(i) : ""; }
    private int ival(int i) { try { return (int) Double.parseDouble(val(i)); } catch (Exception e) { return 0; } }
    private double dval(int i) { try { return Double.parseDouble(val(i)); } catch (Exception e) { return 0; } }

    private int findIn(int s, int e, String code) {
        for (int k = s; k < e; k++) if (codes.get(k).equals(code)) return k;
        return -1;
    }

    private int findFrom(int start, String code, String value) {
        for (int i = start; i < codes.size(); i++)
            if (codes.get(i).equals(code) && values.get(i).equals(value)) return i;
        return -1;
    }

    // ---------- TABLES：图层颜色 ----------
    private void parseTables() {
        int t = findFrom(0, "2", "TABLES");
        if (t < 0) return;
        int end = findFrom(t, "0", "ENDSEC");
        if (end < 0) end = codes.size();
        int i = t;
        while (i < end) {
            if (codes.get(i).equals("0") && val(i).equals("LAYER")) {
                int nx = findEntityEnd(i + 1, end);
                int name = findIn(i + 1, nx, "2");
                int col = findIn(i + 1, nx, "62");
                if (name >= 0) {
                    int aci = col >= 0 ? Math.abs(ival(col)) : 7;
                    layerColors.put(val(name), aci);
                }
                i = nx;
            }
            i++;
        }
    }

    // ---------- BLOCKS：块定义 ----------
    private void parseBlocks() {
        int t = findFrom(0, "2", "BLOCKS");
        if (t < 0) return;
        int end = findFrom(t, "0", "ENDSEC");
        if (end < 0) end = codes.size();
        int i = t;
        while (i < end) {
            if (codes.get(i).equals("0") && val(i).equals("BLOCK")) {
                int nx = findEntityEnd(i + 1, end);
                int nameIdx = findIn(i + 1, nx, "2");
                String name = nameIdx >= 0 ? val(nameIdx) : null;
                double bx = 0, by = 0;
                int bxi = findIn(i + 1, nx, "10"), byi = findIn(i + 1, nx, "20");
                if (bxi >= 0) bx = dval(bxi);
                if (byi >= 0) by = dval(byi);
        // 收集块内实体直到 ENDBLK（排除模型/图纸空间块，其余含匿名尺寸块 *Dxx）
        int j = nx;
        boolean isLayout = name.equalsIgnoreCase("*Model_Space") || name.equalsIgnoreCase("*Paper_Space");
        List<Raw> list = (name != null && !isLayout) ? new ArrayList<>() : null;
                while (j < end) {
                    if (codes.get(j).equals("0")) {
                        String ty = val(j);
                        if (ty.equals("ENDBLK")) { j = findEntityEnd(j + 1, end); break; }
                        if (isSupported(ty)) {
                            List<Raw> out = new ArrayList<>();
                            j = parseEntityInto(j + 1, end, ty, out, bx, by);
                            if (list != null) list.addAll(out);
                            continue;
                        }
                    }
                    j++;
                }
                if (list != null && !list.isEmpty()) {
                    blocks.put(name, list);
                    blockBase.put(name, new double[]{bx, by});
                }
                i = j;
                continue;
            }
            i++;
        }
    }

    private boolean isSupported(String t) {
        switch (t) {
            case "LINE": case "CIRCLE": case "ARC": case "ELLIPSE": case "LWPOLYLINE":
            case "POLYLINE": case "TEXT": case "MTEXT": case "ATTRIB": case "POINT":
            case "SPLINE": case "HATCH": case "LEADER": case "SOLID": case "TRACE":
            case "3DFACE": case "INSERT": case "DIMENSION":
                // v1.28.0：高版本 DWG 常见、看图软件可显示的实体，纳入通用坐标兜底
            case "REGION": case "3DSOLID": case "SURFACE": case "WIPEOUT":
            case "TOLERANCE": case "MLEADER": case "MULTILEADER": case "MLINE":
            case "ATTDEF": case "XLINE": case "RAY": case "SHAPE":
                return true;
            default:
                return false;
        }
    }

    // ---------- ENTITIES ----------
    private void parseEntitiesSection() {
        int ent = findFrom(0, "2", "ENTITIES");
        if (ent < 0) return;
        int end = findFrom(ent, "0", "ENDSEC");
        if (end < 0) end = codes.size();
        int i = ent + 1;
        while (i < end) {
            if (codes.get(i).equals("0")) {
                String ty = val(i);
                if (isSupported(ty)) {
                    i = parseEntityInto(i + 1, end, ty, raws, 0, 0);
                    continue;
                }
            }
            i++;
        }
    }

    private int findEntityEnd(int s, int e) {
        for (int k = s; k < e; k++) if (codes.get(k).equals("0")) return k;
        return e;
    }

    private int colorAt(int s, int e) {
        int c = findIn(s, e, "62");
        return c < 0 ? 256 : ival(c); // 缺省 BYLAYER
    }

    private String layerAt(int s, int e) {
        int l = findIn(s, e, "8");
        return l >= 0 ? val(l) : "0";
    }

    private boolean paperSpace(int s, int e) {
        int p = findIn(s, e, "67");
        return p >= 0 && ival(p) == 1;
    }

    private int collectVertex(int s, int e, double bx, double by, List<Raw> out, String dxfType) {
        return e; // 已由 LWPOLYLINE/POLYLINE 分支处理（保留兼容占位）
    }

    /** 多段线 + 逐顶点凸度 → 折线点列。 */
    private double[] buildBulgePts(List<double[]> v, List<Double> bl, boolean closed) {
        List<double[]> out = new ArrayList<>();
        int n = v.size();
        int segs = closed ? n : n - 1;
        for (int k = 0; k < n; k++) {
            out.add(v.get(k));
            if (k < segs) {
                double[] p0 = v.get(k), p1 = v.get((k + 1) % n);
                double b = bl.get(k);
                if (Math.abs(b) > 1e-9
                        && (Math.abs(p0[0] - p1[0]) > 1e-9 || Math.abs(p0[1] - p1[1]) > 1e-9))
                    addBulgeArc(out, p0[0], p0[1], p1[0], p1[1], b);
            }
        }
        if (closed && n > 0 && !out.get(out.size() - 1).equals(v.get(0))) out.add(v.get(0));
        double[] pts = new double[out.size() * 2];
        for (int k = 0; k < out.size(); k++) { pts[k * 2] = out.get(k)[0]; pts[k * 2 + 1] = out.get(k)[1]; }
        return pts;
    }

    // ---------- 单个实体 → Raw ----------
    /** s = 实体属性起始，end = 段结束。返回下一个 "0" 位置（实体结束后）。 */
    private int parseEntityInto(int s, int end, String type, List<Raw> out, double bx, double by) {
        int nxt = findEntityEnd(s, end);
        boolean ps = paperSpace(s, nxt);

        if (type.equals("POLYLINE")) {
            // 顶点子实体们直到 SEQEND
            List<double[]> v = new ArrayList<>();
            List<Double> bl = new ArrayList<>();
            double curB = 0; boolean hasB = false;
            int k = s;
            int flag = 0;
            int f = findIn(s, Math.min(nxt, s + 40), "70");
            if (f >= 0) flag = ival(f);
            int lastVertexEnd = nxt;
            while (k < end) {
                if (codes.get(k).equals("0")) {
                    String t = val(k);
                    if (t.equals("VERTEX")) {
                        int ve = findEntityEnd(k + 1, end);
                        int x = findIn(k + 1, ve, "10"), y = findIn(k + 1, ve, "20");
                        if (x >= 0 && y >= 0) {
                            v.add(new double[]{dval(x), dval(y)});
                            int bb = findIn(k + 1, ve, "42");
                            bl.add(bb >= 0 && Math.abs(dval(bb)) > 1e-9 ? dval(bb) : 0);
                        }
                        lastVertexEnd = ve;
                        k = ve;
                        continue;
                    } else if (t.equals("SEQEND")) {
                        k = findEntityEnd(k + 1, end);
                        break;
                    } else {
                        break;
                    }
                }
                k++;
            }
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = "POLYLINE";
            raw.closed = (flag & 1) == 1;
            int colIdx = findIn(s, nxt, "62");
            raw.color = colIdx >= 0 ? ival(colIdx) : 256;
            raw.layer = layerAt(s, nxt);
            if (ps) raw.dxfType = "_PS";
            raw.pts = buildBulgePts(v, bl, raw.closed);
            if (raw.pts.length >= 4) out.add(raw);
            return k < nxt ? nxt : k;
        }

        if (type.equals("LWPOLYLINE")) {
            List<double[]> v = new ArrayList<>();
            List<Double> bl = new ArrayList<>();
            double curB = 0; boolean hasB = false;
            boolean closedFlag = false;
            for (int k = s; k < nxt; k++) {
                String c = codes.get(k);
                if (c.equals("10")) {
                    double x = dval(k), y = 0;
                    for (int m = k + 1; m < nxt; m++) {
                        if (codes.get(m).equals("20")) { y = dval(m); k = m; break; }
                        if (codes.get(m).equals("10")) break;
                    }
                    v.add(new double[]{x, y});
                    bl.add(0.0);
                } else if (c.equals("42")) {
                    // bulge 属于当前（最后一个）顶点到下一顶点的弧
                    if (!bl.isEmpty()) bl.set(bl.size() - 1, dval(k));
                } else if (c.equals("70")) {
                    closedFlag = ival(k) == 1;
                }
            }
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = "LWPOLYLINE";
            raw.closed = closedFlag;
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            if (ps) raw.dxfType = "_PS";
            raw.pts = buildBulgePts(v, bl, closedFlag);
            if (raw.pts.length >= 4) out.add(raw);
            return nxt;
        }

        if (type.equals("LINE")) {
            double x1 = dval(findIn(s, nxt, "10")), y1 = dval(findIn(s, nxt, "20"));
            double x2 = dval(findIn(s, nxt, "11")), y2 = dval(findIn(s, nxt, "21"));
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "LINE";
            raw.pts = new double[]{x1, y1, x2, y2};
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            out.add(raw);
            return nxt;
        }

        if (type.equals("CIRCLE")) {
            double cx = dval(findIn(s, nxt, "10")), cy = dval(findIn(s, nxt, "20")), rad = dval(findIn(s, nxt, "40"));
            if (rad > 0) {
                Raw raw = new Raw();
                raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "CIRCLE";
                raw.closed = true;
                raw.pts = arcPts(cx, cy, rad, 0, 360);
                raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
                out.add(raw);
            }
            return nxt;
        }

        if (type.equals("ARC")) {
            double cx = dval(findIn(s, nxt, "10")), cy = dval(findIn(s, nxt, "20")), rad = dval(findIn(s, nxt, "40"));
            double a1 = dval(findIn(s, nxt, "50")), a2 = dval(findIn(s, nxt, "51"));
            if (rad > 0) {
                double sweep = a2 - a1; if (sweep <= 0) sweep += 360;
                Raw raw = new Raw();
                raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "ARC";
                raw.pts = arcPts(cx, cy, rad, a1, a1 + sweep);
                raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
                out.add(raw);
            }
            return nxt;
        }

        if (type.equals("ELLIPSE")) {
            double cx = dval(findIn(s, nxt, "10")), cy = dval(findIn(s, nxt, "20"));
            double mx = dval(findIn(s, nxt, "11")), my = dval(findIn(s, nxt, "21"));
            double ratio = dval(findIn(s, nxt, "40"));
            double t1 = dval(findIn(s, nxt, "41")), t2 = dval(findIn(s, nxt, "42"));
            if (ratio <= 0) ratio = 1;
            if (t2 <= t1) t2 += Math.PI * 2;
            double major = Math.hypot(mx, my), ang = Math.atan2(my, mx);
            int n = 128;
            double[] dpts = new double[(n + 1) * 2];
            for (int k = 0; k <= n; k++) {
                double t = t1 + (t2 - t1) * k / n;
                double px = major * Math.cos(t), py = major * ratio * Math.sin(t);
                dpts[k * 2] = cx + px * Math.cos(ang) - py * Math.sin(ang);
                dpts[k * 2 + 1] = cy + px * Math.sin(ang) + py * Math.cos(ang);
            }
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "ELLIPSE";
            raw.pts = dpts;
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            out.add(raw);
            return nxt;
        }

        if (type.equals("SPLINE")) {
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "SPLINE";
            raw.pts = splinePts(s, nxt);
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            if (raw.pts.length >= 4) out.add(raw);
            return nxt;
        }

        if (type.equals("LEADER")) {
            List<double[]> v = new ArrayList<>();
            for (int k = s; k < nxt; k++) {
                if (codes.get(k).equals("10")) {
                    double x = dval(k), y = 0;
                    for (int m = k + 1; m < nxt; m++) {
                        if (codes.get(m).equals("20")) { y = dval(m); k = m; break; }
                        if (codes.get(m).equals("10")) break;
                    }
                    if (v.isEmpty() || Math.hypot(x - v.get(v.size() - 1)[0], y - v.get(v.size() - 1)[1]) > 1e-9)
                        v.add(new double[]{x, y});
                }
            }
            if (v.size() >= 2) {
                double[] pts = new double[v.size() * 2];
                for (int k = 0; k < v.size(); k++) { pts[k * 2] = v.get(k)[0]; pts[k * 2 + 1] = v.get(k)[1]; }
                Raw raw = new Raw();
                raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "LEADER";
                raw.pts = pts;
                raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
                out.add(raw);
            }
            return nxt;
        }

        if (type.equals("SOLID") || type.equals("TRACE")) {
            double[] p = new double[8];
            for (int k = 0; k < 4; k++) {
                p[k * 2] = dval(findIn(s, nxt, String.valueOf(10 + k)));
                p[k * 2 + 1] = dval(findIn(s, nxt, String.valueOf(20 + k)));
            }
            // SOLID 顶点绘制顺序为 1,2,4,3
            double[] o = {p[0], p[1], p[2], p[3], p[6], p[7], p[4], p[5]};
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = ps ? "_PS" : type;
            raw.pts = o; raw.filled = true; raw.closed = true;
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            out.add(raw);
            return nxt;
        }

        if (type.equals("3DFACE")) {
            double[] p = new double[8];
            for (int k = 0; k < 4; k++) {
                p[k * 2] = dval(findIn(s, nxt, String.valueOf(10 + k)));
                p[k * 2 + 1] = dval(findIn(s, nxt, String.valueOf(20 + k)));
            }
            Raw raw = new Raw();
            raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "3DFACE";
            raw.pts = p; raw.closed = true;
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            out.add(raw);
            return nxt;
        }

        if (type.equals("POINT")) {
            Raw raw = new Raw();
            raw.type = T_POINT; raw.dxfType = ps ? "_PS" : "POINT";
            raw.x = dval(findIn(s, nxt, "10")); raw.y = dval(findIn(s, nxt, "20"));
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            out.add(raw);
            return nxt;
        }

        if (type.equals("TEXT") || type.equals("MTEXT") || type.equals("ATTRIB")) {
            Raw raw = new Raw();
            raw.type = T_TEXT; raw.dxfType = ps ? "_PS" : type;
            raw.layer = layerAt(s, nxt);
            raw.color = colorAt(s, nxt);
            // 文本内容：MTEXT 续行(code 3) + 最终行(code 1)；TEXT/ATTRIB 只有 code 1
            StringBuilder sb = new StringBuilder();
            for (int k = s; k < nxt; k++) {
                String c = codes.get(k);
                if (c.equals("3") || c.equals("1")) sb.append(val(k));
            }
            raw.text = cleanText(sb.toString());
            if (type.equals("MTEXT")) {
                raw.x = dval(findIn(s, nxt, "10"));
                raw.y = dval(findIn(s, nxt, "20"));
                raw.h = dval(findIn(s, nxt, "40"));
                // 71 附着点：1/4/7=左 2/5/8=中 3/6/9=右
                int p71 = findIn(s, nxt, "71");
                int a71 = p71 >= 0 ? ival(p71) : 1;
                raw.align = (a71 % 3 == 1) ? 0 : (a71 % 3 == 2 ? 1 : 2);
            } else {
                // TEXT/ATTRIB：对齐标志 72/73 非零时使用对齐点 11/21
                int h72 = findIn(s, nxt, "72"), h73 = findIn(s, nxt, "73");
                int a72 = h72 >= 0 ? ival(h72) : 0, a73 = h73 >= 0 ? ival(h73) : 0;
                int p11 = findIn(s, nxt, "11"), p21 = findIn(s, nxt, "21");
                if ((a72 != 0 || a73 != 0) && p11 >= 0 && p21 >= 0 && !val(p11).isEmpty()) {
                    raw.x = dval(p11); raw.y = dval(p21);
                } else {
                    raw.x = dval(findIn(s, nxt, "10"));
                    raw.y = dval(findIn(s, nxt, "20"));
                }
                raw.align = (a72 == 1) ? 1 : (a72 == 2 ? 2 : 0);
                raw.h = dval(findIn(s, nxt, "40"));
            }
            // 字高可省略（继承 STYLE）：h<=0 置 0，由 parse() 末尾统一回填，绝不丢弃文字
            if (raw.text != null && !raw.text.isEmpty()) {
                if (!(raw.h > 0)) raw.h = 0;
                out.add(raw);
            }
            return nxt;
        }

        if (type.equals("INSERT")) {
            Raw raw = new Raw();
            raw.type = T_INSERT; raw.dxfType = ps ? "_PS" : "INSERT";
            int bn = findIn(s, nxt, "2");
            raw.block = bn >= 0 ? val(bn) : "";
            raw.ix = dval(findIn(s, nxt, "10"));
            raw.iy = dval(findIn(s, nxt, "20"));
            int sxi = findIn(s, nxt, "41"), syi = findIn(s, nxt, "42");
            raw.sx = sxi >= 0 ? dval(sxi) : 1;
            raw.sy = syi >= 0 ? dval(syi) : raw.sx;
            int ri = findIn(s, nxt, "50");
            raw.rot = ri >= 0 ? dval(ri) : 0;
            int ci = findIn(s, nxt, "70"), ri2 = findIn(s, nxt, "71");
            raw.cols = ci >= 0 ? Math.min(Math.max(ival(ci), 1), 128) : 1;
            raw.rows = ri2 >= 0 ? Math.min(Math.max(ival(ri2), 1), 128) : 1;
            int csi = findIn(s, nxt, "44"), rsi = findIn(s, nxt, "45");
            raw.colSp = csi >= 0 ? (int) dval(csi) : 0;
            raw.rowSp = rsi >= 0 ? (int) dval(rsi) : 0;
            raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
            out.add(raw);
            return nxt;
        }

        if (type.equals("DIMENSION")) {
            // 尺寸标注的几何在匿名块（code 2 = *Dxx）中
            int bn = findIn(s, nxt, "2");
            if (bn >= 0 && !val(bn).isEmpty()) {
                Raw raw = new Raw();
                raw.type = T_INSERT; raw.dxfType = ps ? "_PS" : "DIMENSION";
                raw.block = val(bn);
                raw.ix = 0; raw.iy = 0; // 匿名块几何已是世界坐标
                raw.color = colorAt(s, nxt); raw.layer = layerAt(s, nxt);
                out.add(raw);
            }
            return nxt;
        }

        if (type.equals("HATCH")) {
            hatchToRaws(s, nxt, out, ps);
            return nxt;
        }

        // v1.28.0：白名单外实体的通用兜底解析。LibreDWG 转换高版本 DWG 时会输出
        // REGION / 3DSOLID / WIPEOUT / TOLERANCE / MULTILEADER / MLINE / ATTDEF 等实体，
        // 看图软件能显示它们，但旧版这里直接跳过——若整张图主要由此类实体构成，
        // 就会解析出空结果、被误判为「打不开」。这里尽力从组码 10/20 提取坐标点连成
        // 折线显示，至少保住轮廓，避免整图丢失。
        if (isFallbackEntity(type)) {
            fallbackToRaw(s, nxt, type, out, ps);
        }
        return nxt;
    }

    /** 可用通用坐标兜底的实体类型（都能从 10/20 组码提取轮廓点）。 */
    private static boolean isFallbackEntity(String t) {
        return t.equals("REGION") || t.equals("3DSOLID") || t.equals("SURFACE")
                || t.equals("WIPEOUT") || t.equals("TOLERANCE") || t.equals("MLEADER")
                || t.equals("MULTILEADER") || t.equals("MLINE") || t.equals("ATTDEF")
                || t.equals("XLINE") || t.equals("RAY") || t.equals("SHAPE");
    }

    /**
     * 通用兜底：收集实体的所有成对 10/20 坐标，连成折线（点少则按点显示）。
     * XLINE/RAY 为无界线：用起点(10/20)沿方向(11/21)延长到图幅量级。
     */
    private void fallbackToRaw(int s, int e, String type, List<Raw> out, boolean ps) {
        List<double[]> pts = new ArrayList<>();
        for (int k = s; k < e; k++) {
            if (codes.get(k).equals("10")) {
                int yk = -1;
                for (int m = k + 1; m < e && m <= k + 6; m++) {
                    if (codes.get(m).equals("20")) { yk = m; break; }
                    if (codes.get(m).equals("10")) break;
                }
                if (yk >= 0) {
                    double x = dval(k), y = dval(yk);
                    if (Math.abs(x) < 1e18 && Math.abs(y) < 1e18) pts.add(new double[]{x, y});
                }
            }
        }
        // XLINE / RAY：起点 + 方向向量延长（方向 11/21）
        if ((type.equals("XLINE") || type.equals("RAY")) && pts.size() >= 1) {
            int dxk = findIn(s, e, "11"), dyk = findIn(s, e, "21");
            if (dxk >= 0 && dyk >= 0) {
                double dx = dval(dxk), dy = dval(dyk);
                double len = Math.hypot(dx, dy);
                if (len > 1e-9) {
                    double base = pts.get(0)[0], basey = pts.get(0)[1];
                    double ex = base + dx / len * 1e5, ey = basey + dy / len * 1e5;
                    pts.clear();
                    pts.add(new double[]{base, basey});
                    pts.add(new double[]{ex, ey});
                }
            }
        }
        if (pts.isEmpty()) return;
        Raw raw = new Raw();
        raw.color = colorAt(s, e); raw.layer = layerAt(s, e);
        raw.dxfType = ps ? "_PS" : type;
        if (pts.size() == 1) {
            raw.type = T_POINT;
            raw.x = pts.get(0)[0]; raw.y = pts.get(0)[1];
        } else {
            raw.type = T_POLY;
            double[] arr = new double[pts.size() * 2];
            for (int i = 0; i < pts.size(); i++) {
                arr[i * 2] = pts.get(i)[0]; arr[i * 2 + 1] = pts.get(i)[1];
            }
            raw.pts = arr;
        }
        out.add(raw);
    }

    // ---------- HATCH 边界 ----------
    private void hatchToRaws(int s, int e, List<Raw> out, boolean ps) {
        int color = colorAt(s, e);
        String layer = layerAt(s, e);
        // 逐个扫描边界路径：路径以 92 开头（边数或标志），72=0 表示折线路径
        int k = s;
        while (k < e) {
            if (!codes.get(k).equals("92")) { k++; continue; }
            int loopEnd = k + 1;
            while (loopEnd < e && !codes.get(loopEnd).equals("92") && !codes.get(loopEnd).equals("97")) loopEnd++;
            // 在 [k+1, loopEnd) 内解析
            int hasEdge = -1;
            int h72 = findIn(k + 1, loopEnd, "72");
            if (h72 >= 0) hasEdge = ival(h72);
            if (hasEdge == 0) {
                // 折线路径：93 = 点数，其后逐点 10/20/42，最后 73 = 是否闭合
                List<double[]> v = new ArrayList<>();
                List<Double> bl = new ArrayList<>();
                double curB = 0; boolean hasB = false;
                boolean closedFlag = false;
                int nPts = 0;
                int n93 = findIn(k + 1, loopEnd, "93");
                if (n93 >= 0) nPts = ival(n93);
                int seen = 0;
                for (int m = k + 1; m < loopEnd && seen < nPts; m++) {
                    if (codes.get(m).equals("10")) {
                        double x = dval(m), y = 0;
                        for (int q = m + 1; q < loopEnd; q++) {
                            if (codes.get(q).equals("20")) { y = dval(q); m = q; break; }
                            if (codes.get(q).equals("10")) break;
                        }
                        v.add(new double[]{x, y});
                        bl.add(0.0);
                        seen++;
                    } else if (codes.get(m).equals("42")) {
                        if (!bl.isEmpty()) bl.set(bl.size() - 1, dval(m));
                    }
                }
                int c73 = findIn(k + 1, loopEnd, "73");
                if (c73 >= 0) closedFlag = ival(c73) == 1;
                if (v.size() >= 2) {
                    double[] pts = buildBulgePts(v, bl, closedFlag);
                    if (pts.length >= 4) {
                        Raw raw = new Raw();
                        raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "HATCH";
                        raw.pts = pts; raw.closed = closedFlag;
                        raw.color = color; raw.layer = layer;
                        out.add(raw);
                    }
                }
            } else if (hasEdge > 0) {
                // 边路径：逐边解析，72 = 边类型
                int m = k + 1;
                // 跳过 72(hasEdge) 与 93(边数)
                if (codes.get(m).equals("72")) m++;
                while (m < loopEnd && !codes.get(m).equals("72")) m++; // 找第一个边类型
                while (m < loopEnd) {
                    if (!codes.get(m).equals("72")) { m++; continue; }
                    int et = ival(m);
                    int eEnd = m + 1;
                    while (eEnd < loopEnd && !codes.get(eEnd).equals("72")) eEnd++;
                    addHatchEdge(m + 1, eEnd, et, out, ps, color, layer);
                    m = eEnd;
                }
            }
            k = loopEnd;
        }
    }

    private void addHatchEdge(int s, int e, int et, List<Raw> out, boolean ps, int color, String layer) {
        Raw raw = new Raw();
        raw.type = T_POLY; raw.dxfType = ps ? "_PS" : "HATCH";
        raw.color = color; raw.layer = layer;
        if (et == 1) { // LINE
            raw.pts = new double[]{dval(findIn(s, e, "10")), dval(findIn(s, e, "20")),
                    dval(findIn(s, e, "11")), dval(findIn(s, e, "21"))};
        } else if (et == 2) { // ARC
            double cx = dval(findIn(s, e, "10")), cy = dval(findIn(s, e, "20"));
            double rad = dval(findIn(s, e, "40"));
            double a1 = dval(findIn(s, e, "50")), a2 = dval(findIn(s, e, "51"));
            if (rad > 0) {
                double sweep = a2 - a1; if (sweep <= 0) sweep += 360;
                raw.pts = arcPts(cx, cy, rad, a1, a1 + sweep);
            }
        } else if (et == 3) { // ELLIPSE
            double cx = dval(findIn(s, e, "10")), cy = dval(findIn(s, e, "20"));
            double mx = dval(findIn(s, e, "11")), my = dval(findIn(s, e, "21"));
            double ratio = dval(findIn(s, e, "40"));
            double t1 = dval(findIn(s, e, "41")), t2 = dval(findIn(s, e, "42"));
            if (ratio <= 0) ratio = 1;
            if (t2 <= t1) t2 += Math.PI * 2;
            double major = Math.hypot(mx, my), ang = Math.atan2(my, mx);
            int n = 64;
            double[] dpts = new double[(n + 1) * 2];
            for (int k = 0; k <= n; k++) {
                double t = t1 + (t2 - t1) * k / n;
                double px = major * Math.cos(t), py = major * ratio * Math.sin(t);
                dpts[k * 2] = cx + px * Math.cos(ang) - py * Math.sin(ang);
                dpts[k * 2 + 1] = cy + px * Math.sin(ang) + py * Math.cos(ang);
            }
            raw.pts = dpts;
        } else {
            return; // SPLINE 边暂跳过
        }
        if (raw.pts != null && raw.pts.length >= 4) out.add(raw);
    }

    // ---------- SPLINE ----------
    private double[] splinePts(int s, int e) {
        List<double[]> fit = new ArrayList<>(), ctrl = new ArrayList<>();
        List<Double> knots = new ArrayList<>();
        int order = 4;
        for (int k = s; k < e; k++) {
            String c = codes.get(k);
            if (c.equals("10")) {
                double x = dval(k), y = 0;
                for (int m = k + 1; m < e; m++) {
                    if (codes.get(m).equals("20")) { y = dval(m); k = m; break; }
                    if (codes.get(m).equals("10")) break;
                }
                ctrl.add(new double[]{x, y});
            } else if (c.equals("11")) {
                double x = dval(k), y = 0;
                for (int m = k + 1; m < e; m++) {
                    if (codes.get(m).equals("21")) { y = dval(m); k = m; break; }
                    if (codes.get(m).equals("11")) break;
                }
                fit.add(new double[]{x, y});
            } else if (c.equals("40")) {
                knots.add(dval(k));
            } else if (c.equals("71")) {
                order = ival(k);
                if (order < 2) order = 2;
                if (order > 8) order = 8;
            }
        }
        if (fit.size() >= 2) { // 有拟合点：直接折线（近似）
            double[] pts = new double[fit.size() * 2];
            for (int k = 0; k < fit.size(); k++) { pts[k * 2] = fit.get(k)[0]; pts[k * 2 + 1] = fit.get(k)[1]; }
            return pts;
        }
        if (ctrl.size() < 2) return new double[0];
        int degree = order - 1;
        if (degree >= ctrl.size()) degree = ctrl.size() - 1;
        double[] kn;
        if (knots.size() == ctrl.size() + degree + 1) {
            kn = new double[knots.size()];
            for (int k = 0; k < kn.length; k++) kn[k] = knots.get(k);
        } else { // 节点缺失/不符：生成夹持均匀节点
            int n = ctrl.size();
            kn = new double[n + degree + 1];
            for (int k = 0; k <= degree; k++) kn[k] = 0;
            for (int k = 1; k <= n - degree - 1; k++) kn[degree + k] = (double) k / (n - degree);
            for (int k = 0; k <= degree; k++) kn[n + 1 + k] = 1;
        }
        int nSamples = Math.max(32, Math.min(256, ctrl.size() * 16));
        double[] pts = new double[(nSamples + 1) * 2];
        double u0 = kn[degree], u1 = kn[kn.length - 1 - degree];
        for (int k = 0; k <= nSamples; k++) {
            double u = u0 + (u1 - u0) * k / nSamples;
            double[] p = deBoor(ctrl, kn, degree, u);
            pts[k * 2] = p[0]; pts[k * 2 + 1] = p[1];
        }
        return pts;
    }

    /** de Boor 算法求 B 样条曲线上的点。 */
    private double[] deBoor(List<double[]> ctrl, double[] kn, int degree, double u) {
        int n = ctrl.size();
        // 找到节点区间
        int k = degree;
        while (k < n && u >= kn[k + 1]) k++;
        double[] x = new double[degree + 1], y = new double[degree + 1];
        for (int i = 0; i <= degree; i++) {
            int idx = k - degree + i;
            if (idx >= n) idx = n - 1;
            x[i] = ctrl.get(idx)[0]; y[i] = ctrl.get(idx)[1];
        }
        for (int r = 1; r <= degree; r++) {
            for (int i = degree; i >= r; i--) {
                int j = k - degree + i;
                double denom = kn[j + degree - r + 1] - kn[j];
                double alpha = denom > 1e-12 ? (u - kn[j]) / denom : 0;
                if (alpha < 0) alpha = 0;
                if (alpha > 1) alpha = 1;
                x[i] = x[i - 1] * (1 - alpha) + x[i] * alpha;
                y[i] = y[i - 1] * (1 - alpha) + y[i] * alpha;
            }
        }
        return new double[]{x[degree], y[degree]};
    }

    // ---------- 变换与输出 ----------
    /** 把 raw 列表经矩阵变换后写入 Result。 */
    private void emitList(List<Raw> list, double[] m, int colorInherit, Result r) {
        emitList(list, m, colorInherit, r, 0, false);
    }

    /**
     * v1.28.0：drawPS=true 时允许绘制图纸空间实体（组码 67=1，内部标记 _PS）。
     * 修复"实体全在图纸空间时被打不开"：旧实现无条件跳过 _PS，而 parse() 在模型空间
     * 为空时恰恰把图纸空间列表传进来，导致整张图被丢弃、判定为打不开。
     */
    private void emitList(List<Raw> list, double[] m, int colorInherit, Result r, boolean drawPS) {
        emitList(list, m, colorInherit, r, 0, drawPS);
    }

    private void emitList(List<Raw> list, double[] m, int colorInherit, Result r, int depth,
                          boolean drawPS) {
        if (depth > MAX_DEPTH) return;
        for (Raw w : list) {
            if (emitted > MAX_EMIT) return;
            if (!drawPS && w.dxfType.equals("_PS")) continue;
            int color = resolveColor(w.color, w.layer, colorInherit);
            if (w.type == T_INSERT) {
                List<Raw> blk = blocks.get(w.block);
                if (blk == null) continue;
                double[] base = blockBase.get(w.block);
                double bx = base != null ? base[0] : 0, by = base != null ? base[1] : 0;
                double sx = w.sx == 0 ? 1 : w.sx, sy = w.sy == 0 ? 1 : w.sy;
                int n = w.cols * w.rows;
                if (n > 512) n = 512;
                int insertColor = resolveColor(w.color, w.layer, colorInherit);
                for (int rc = 0; rc < n; rc++) {
                    int rr = rc / w.cols, cc = rc % w.cols;
                    double dx = w.ix + cc * w.colSp, dy = w.iy + rr * w.rowSp;
                    double[] im = mul(m, makeInsertMatrix(dx, dy, sx, sy, w.rot, bx, by));
                    emitList(blk, im, insertColor, r, depth + 1, false);
                    if (emitted > MAX_EMIT) return;
                }
                continue;
            }
            if (w.type == T_POLY) {
                float[] pts = new float[w.pts.length];
                for (int k = 0; k < w.pts.length; k += 2) {
                    double[] t = apply(m, w.pts[k], w.pts[k + 1]);
                    pts[k] = (float) t[0]; pts[k + 1] = (float) t[1];
                }
                addPolyline(r, w.dxfType, pts, color, w.layer, w.closed, w.filled);
            } else if (w.type == T_POINT) {
                double[] t = apply(m, w.x, w.y);
                Entity en = new Entity();
                en.type = "POINT"; en.isPoint = true;
                en.px = (float) t[0]; en.py = (float) t[1];
                en.color = color; en.layer = w.layer;
                addBounds(r, en.px, en.py);
                r.entities.add(en);
                emitted++;
            } else if (w.type == T_TEXT) {
                double[] t = apply(m, w.x, w.y);
                double sy2 = Math.hypot(m[1], m[3]); // y 方向缩放
                Entity en = new Entity();
                en.type = w.dxfType; en.isText = true;
                en.tx = (float) t[0]; en.ty = (float) t[1];
                en.theight = w.h > 0 ? (float) (w.h * Math.max(sy2, 1e-6)) : 0f;
                en.text = w.text;
                en.textAlign = w.align;
                en.color = color; en.layer = w.layer;
                addBounds(r, en.tx, en.ty);
                r.entities.add(en);
                emitted++;
            }
        }
    }

    private int resolveColor(int aci, String layer, int inherit) {
        if (aci == 256 || aci < 0) { // BYLAYER（负值=图层关闭，仍绘制）
            Integer lc = layerColors.get(layer);
            return lc != null ? aciColor(lc) : 0xFFFFFFFF;
        }
        if (aci == 0) return aciColor(Math.abs(inherit)); // BYBLOCK
        return aciColor(aci);
    }

    private double[] makeInsertMatrix(double ix, double iy, double sx, double sy, double rotDeg, double bx, double by) {
        double a = Math.cos(Math.toRadians(rotDeg)), b = Math.sin(Math.toRadians(rotDeg));
        // M = T(ix,iy) ∘ R ∘ S ∘ T(-bx,-by)
        double m0 = a * sx, m1 = b * sx, m2 = -b * sy, m3 = a * sy;
        double e = ix + m0 * (-bx) + m2 * (-by);
        double f = iy + m1 * (-bx) + m3 * (-by);
        return new double[]{m0, m1, m2, m3, e, f};
    }

    private static double[] mul(double[] x, double[] y) {
        return new double[]{
                x[0] * y[0] + x[2] * y[1],
                x[1] * y[0] + x[3] * y[1],
                x[0] * y[2] + x[2] * y[3],
                x[1] * y[2] + x[3] * y[3],
                x[0] * y[4] + x[2] * y[5] + x[4],
                x[1] * y[4] + x[3] * y[5] + x[5]
        };
    }

    private static double[] apply(double[] m, double x, double y) {
        return new double[]{m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]};
    }

    private void addPolyline(Result r, String type, float[] pts, int color, String layer, boolean closed, boolean filled) {
        if (pts == null || pts.length < 4) return;
        Entity en = new Entity();
        en.type = type;
        en.color = color; en.layer = layer; en.closed = closed; en.isFilled = filled;
        en.pts = pts;
        for (int k = 0; k < pts.length; k += 2) addBounds(r, pts[k], pts[k + 1]);
        r.entities.add(en);
        emitted++;
    }

    private void addBounds(Result r, double x, double y) {
        // v1.28.0：hasGeom 表示「图纸有实体」，与 entities 是否为空保持同义，
        // 便于 DwgParser.convertOffsets 的成功判定。1e20 / NaN / Inf 是 CAD 转换产物
        // 常见的「无穷」哨兵，只排除它参与包围盒，但实体本身依然有效——旧实现把哨兵
        // 坐标一并 return 且不打 hasGeom，导致「有实体却判无图元」，是打不开的诱因之一。
        r.hasGeom = true;
        if (!isFinite((float) x) || !isFinite((float) y)
                || Math.abs(x) >= 1e18 || Math.abs(y) >= 1e18) {
            return; // 哨兵不计入 min/max
        }
        if (x < r.minX) r.minX = (float) x;
        if (y < r.minY) r.minY = (float) y;
        if (x > r.maxX) r.maxX = (float) x;
        if (y > r.maxY) r.maxY = (float) y;
    }

    private void addBulgeArc(List<double[]> out, double x0, double y0, double x1, double y1, double bulge) {
        double theta = 4 * Math.atan(bulge);
        double dx = x1 - x0, dy = y1 - y0;
        double chord = Math.hypot(dx, dy);
        if (chord < 1e-12) return;
        double rad = chord / (2 * Math.sin(Math.abs(theta) / 2));
        double mx = (x0 + x1) / 2, my = (y0 + y1) / 2;
        double h = rad * Math.cos(theta / 2);
        double nx = -dy / chord, ny = dx / chord;
        if (theta < 0) { nx = -nx; ny = -ny; }
        double cx = mx + nx * h, cy = my + ny * h;
        double a0 = Math.atan2(y0 - cy, x0 - cx);
        int n = Math.max(4, (int) (Math.abs(theta) / (Math.PI / 24)));
        for (int k = 1; k < n; k++) {
            double a = a0 + theta * k / n;
            out.add(new double[]{cx + rad * Math.cos(a), cy + rad * Math.sin(a)});
        }
    }

    private String cleanText(String s) {
        if (s == null) return "";
        String out = s.replace("%%c", "⌀").replace("%%C", "⌀").replace("%%d", "°").replace("%%D", "°")
                .replace("%%p", "±").replace("%%P", "±").replace("%%u", "").replace("%%o", "")
                .replace("%%U", "").replace("%%O", "")
                .replaceAll("\\\\P", "\n");
        // 逐行清理 MTEXT 格式码，防止正则跨行吞掉正文（不用 String.join，兼容 API 24）
        String[] parts = out.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(parts[i].replaceAll("\\\\[A-Za-z][^;\\\\{\\}]*;", "")
                              .replaceAll("[{}]", ""));
        }
        return sb.toString();
    }

    private static double[] arcPts(double cx, double cy, double rad, double a0, double a1) {
        int n = Math.max(8, (int) (Math.abs(a1 - a0) / 2));
        double[] pts = new double[(n + 1) * 2];
        for (int k = 0; k <= n; k++) {
            double a = Math.toRadians(a0 + (a1 - a0) * k / n);
            pts[k * 2] = cx + rad * Math.cos(a);
            pts[k * 2 + 1] = cy + rad * Math.sin(a);
        }
        return pts;
    }

    // ---------- ACI 颜色 ----------
    public static int aciColor(int aci) {
        switch (aci) {
            case 1: return 0xFFFF0000;
            case 2: return 0xFFFFFF00;
            case 3: return 0xFF00FF00;
            case 4: return 0xFF00FFFF;
            case 5: return 0xFF0000FF;
            case 6: return 0xFFFF00FF;
            case 7: return 0xFFFFFFFF;
            case 8: return 0xFF808080;
            case 9: return 0xFFC0C0C0;
            default:
                if (aci >= 250 && aci <= 255) { // 灰阶
                    int g = 64 + (aci - 250) * 38;
                    return 0xFF000000 | (g << 16) | (g << 8) | g;
                }
                int idx = (aci - 10) % 24;
                float h = idx * 15f;
                return hsv(h, 0.85f, 1f);
        }
    }

    /** 自带 HSV→ARGB，避免依赖 android.graphics（便于桌面单元测试）。 */
    private static int hsv(float h, float s, float v) {
        float c = v * s, x = c * (1 - Math.abs((h / 60f) % 2 - 1)), m = v - c;
        float r, g, b;
        if (h < 60)      { r = c; g = x; b = 0; }
        else if (h < 120){ r = x; g = c; b = 0; }
        else if (h < 180){ r = 0; g = c; b = x; }
        else if (h < 240){ r = 0; g = x; b = c; }
        else if (h < 300){ r = x; g = 0; b = c; }
        else             { r = c; g = 0; b = x; }
        int ri = (int) ((r + m) * 255), gi = (int) ((g + m) * 255), bi = (int) ((b + m) * 255);
        return 0xFF000000 | (ri << 16) | (gi << 8) | bi;
    }
}
