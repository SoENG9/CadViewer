package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 图纸差异对比（对标 CAD快速看图 / 浩辰看图王的「图纸对比」）。
 *
 * <p>思路：把每个图元规范化成一条几何签名（类型 + 图层 + 颜色 + 量化后的顶点 /
 * 文字内容），用多重集比较两份图纸：
 * <ul>
 *   <li>A 有 B 无 → 删除（红）</li>
 *   <li>B 有 A 无 → 新增（绿）</li>
 *   <li>剩余的删除 / 新增若「同类型 + 位置接近 + 点数接近」→ 归为修改（橙），
 *       例如文字内容改写、线段端点微调、圆半径变化</li>
 * </ul>
 *
 * <p>可选「自动对齐」：按两份图纸的鲁棒包围盒把 B 线性映射到 A 坐标系，
 * 使整体被平移 / 缩放过的改版图纸也能正确对比。局部改动但包围盒变化较大时
 * 应关闭对齐（默认关闭），UI 提供开关。
 *
 * <p>纯 Java，不依赖 Android API，可在桌面 JVM 上回归。
 */
public final class DrawingDiff {

    private DrawingDiff() {}

    public static final int ADDED = 0;      // 新图纸新增
    public static final int REMOVED = 1;    // 旧图纸被删
    public static final int MODIFIED = 2;   // 同位置发生改动

    public static final class Change {
        public final int kind;
        /** 旧图纸图元（MODIFIED/REMOVED 有效），坐标已在 A 坐标系。 */
        public final DxfParser.Entity before;
        /** 新图纸图元（MODIFIED/ADDED 有效），坐标已变换到 A 坐标系。 */
        public final DxfParser.Entity after;

        Change(int k, DxfParser.Entity b, DxfParser.Entity a) {
            kind = k; before = b; after = a;
        }
    }

    public static final class Result {
        public final List<Change> changes = new ArrayList<>();
        public int added, removed, modified, unchanged;
        public double tolerance;
        public boolean aligned;
        public String nameA = "旧图", nameB = "新图";

        public int total() { return added + removed + modified; }

        public String summary() {
            return String.format(Locale.US,
                    "共 %d 处差异：新增 %d · 删除 %d · 修改 %d；未变 %d 个图元%s",
                    total(), added, removed, modified, unchanged,
                    aligned ? "（已按包围盒自动对齐）" : "");
        }

        public String toCsv() {
            StringBuilder sb = new StringBuilder();
            sb.append("序号,差异类型,图元类型,图层,旧值,新值,位置X,位置Y\r\n");
            int n = 0;
            for (Change c : changes) {
                DxfParser.Entity e = c.after != null ? c.after : c.before;
                if (e == null) continue;
                n++;
                String kind = c.kind == ADDED ? "新增" : c.kind == REMOVED ? "删除" : "修改";
                float[] p = center(e);
                sb.append(n).append(',')
                        .append(csv(kind)).append(',')
                        .append(csv(plainType(e))).append(',')
                        .append(csv(e.layer)).append(',')
                        .append(csv(c.before == null ? "" : valueOf(c.before))).append(',')
                        .append(csv(c.after == null ? "" : valueOf(c.after))).append(',')
                        .append(String.format(Locale.US, "%.3f", p[0])).append(',')
                        .append(String.format(Locale.US, "%.3f", p[1])).append("\r\n");
            }
            return sb.toString();
        }
    }

    /** 对比两份图纸；align=true 时把 B 按包围盒映射到 A 坐标系。 */
    public static Result compare(DxfParser.Result a, DxfParser.Result b, boolean align) {
        Result out = new Result();
        List<DxfParser.Entity> la = a == null ? new ArrayList<DxfParser.Entity>() : safe(a.entities);
        List<DxfParser.Entity> lb = b == null ? new ArrayList<DxfParser.Entity>() : safe(b.entities);
        out.aligned = align;

        double[] t = align ? alignTransform(a, b) : new double[]{1, 1, 0, 0};
        List<DxfParser.Entity> nb = new ArrayList<>(lb.size());
        for (DxfParser.Entity e : lb) nb.add(transform(e, t[0], t[1], t[2], t[3]));

        double q = quant(a, b);
        out.tolerance = q;

        // 多重集签名计数
        Map<String, Integer> ca = new HashMap<>(), cb = new HashMap<>();
        Map<String, List<DxfParser.Entity>> ea = new LinkedHashMap<>(), eb = new LinkedHashMap<>();
        for (DxfParser.Entity e : la) {
            String k = sig(e, q);
            ca.put(k, cnt(ca, k) + 1);
            bucket(ea, k).add(e);
        }
        for (DxfParser.Entity e : nb) {
            String k = sig(e, q);
            cb.put(k, cnt(cb, k) + 1);
            bucket(eb, k).add(e);
        }

        // 完全相同的部分
        for (Map.Entry<String, Integer> en : ca.entrySet()) {
            int common = Math.min(en.getValue(), cnt(cb, en.getKey()));
            out.unchanged += common;
        }

        // 未被匹配上的旧图元 / 新图元
        List<DxfParser.Entity> restA = new ArrayList<>(), restB = new ArrayList<>();
        for (Map.Entry<String, List<DxfParser.Entity>> en : ea.entrySet()) {
            int common = Math.min(en.getValue().size(),
                    eb.get(en.getKey()) == null ? 0 : eb.get(en.getKey()).size());
            for (int i = common; i < en.getValue().size(); i++) restA.add(en.getValue().get(i));
        }
        for (Map.Entry<String, List<DxfParser.Entity>> en : eb.entrySet()) {
            int common = Math.min(en.getValue().size(),
                    ea.get(en.getKey()) == null ? 0 : ea.get(en.getKey()).size());
            for (int i = common; i < en.getValue().size(); i++) restB.add(en.getValue().get(i));
        }

        // 把「位置接近的同类型改动」配对成修改，而不是各报一条新增+一条删除
        Map<String, List<DxfParser.Entity>> pa = groupLoose(restA, q);
        Map<String, List<DxfParser.Entity>> pb = groupLoose(restB, q);
        java.util.Set<DxfParser.Entity> usedA = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<DxfParser.Entity, Boolean>());
        java.util.Set<DxfParser.Entity> usedB = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<DxfParser.Entity, Boolean>());
        for (Map.Entry<String, List<DxfParser.Entity>> en : pa.entrySet()) {
            List<DxfParser.Entity> mates = pb.get(en.getKey());
            if (mates == null) continue;
            for (DxfParser.Entity x : en.getValue()) {
                DxfParser.Entity y = null;
                for (DxfParser.Entity cand : mates) {
                    if (!usedB.contains(cand)) { y = cand; break; }
                }
                if (y == null) break;
                usedA.add(x); usedB.add(y);
                out.changes.add(new Change(MODIFIED, x, y));
                out.modified++;
            }
        }
        for (DxfParser.Entity e : restA) {
            if (usedA.contains(e)) continue;
            out.changes.add(new Change(REMOVED, e, null));
            out.removed++;
        }
        for (DxfParser.Entity e : restB) {
            if (usedB.contains(e)) continue;
            out.changes.add(new Change(ADDED, null, e));
            out.added++;
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 签名与分组
    // ------------------------------------------------------------------

    /** 去掉图纸空间前缀，统一图元类型写法。 */
    public static String plainType(DxfParser.Entity e) {
        String t = e.type == null ? "" : e.type;
        if (t.startsWith("_PS")) t = t.substring(3);
        return t.isEmpty() ? "图元" : t;
    }

    /** 量化步长：图纸尺度的 1/2000，兼顾精度与浮点抖动。 */
    private static double quant(DxfParser.Result a, DxfParser.Result b) {
        double w = Math.max(extentX(a), extentX(b));
        double h = Math.max(extentY(a), extentY(b));
        double q = Math.max(w, h) / 2000.0;
        return Math.max(q, 1e-6);
    }

    private static double extentX(DxfParser.Result r) {
        if (r == null || !r.hasGeom) return 1;
        return Math.max(1e-6, r.fMaxX() - r.fMinX());
    }

    private static double extentY(DxfParser.Result r) {
        if (r == null || !r.hasGeom) return 1;
        return Math.max(1e-6, r.fMaxY() - r.fMinY());
    }

    private static String sig(DxfParser.Entity e, double q) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(plainType(e)).append('|').append(e.layer).append('|')
                .append(e.color).append('|').append(e.closed ? 1 : 0).append('|');
        if (e.isText) {
            sb.append('T').append(e.text == null ? "" : e.text.trim())
                    .append('@').append(qi(e.tx, q)).append(',').append(qi(e.ty, q));
        } else if (e.isPoint) {
            sb.append('P').append(qi(e.px, q)).append(',').append(qi(e.py, q));
        } else if (e.pts != null) {
            float[] p = normalizeDirection(e.pts);
            for (int i = 0; i + 1 < p.length; i += 2) {
                sb.append(qi(p[i], q)).append(',').append(qi(p[i + 1], q)).append(';');
            }
        }
        return sb.toString();
    }

    /** 消除同一条线段 A→B / B→A 的方向差异（闭合环不做反转）。 */
    private static float[] normalizeDirection(float[] p) {
        if (p.length < 4 || p.length > 8) return p;   // 只对两点线段做
        float a = p[0] + p[1] * 0.001f, b = p[2] + p[3] * 0.001f;
        if (a <= b) return p;
        return new float[]{p[2], p[3], p[0], p[1]};
    }

    /** 粗分组键：同类型 + 位置接近 + 点数接近，用于把新增/删除配对成「修改」。 */
    private static String looseKey(DxfParser.Entity e, double q) {
        float[] c = center(e);
        double cq = q * 24;
        int n = e.pts == null ? 0 : e.pts.length / 2;
        return plainType(e) + '|' + qi(c[0], cq) + ',' + qi(c[1], cq) + '|' + (n / 4);
    }

    private static Map<String, List<DxfParser.Entity>> groupLoose(List<DxfParser.Entity> list, double q) {
        Map<String, List<DxfParser.Entity>> m = new LinkedHashMap<>();
        for (DxfParser.Entity e : list) bucket(m, looseKey(e, q)).add(e);
        return m;
    }

    private static float[] center(DxfParser.Entity e) {
        if (e.isText) return new float[]{e.tx, e.ty};
        if (e.isPoint) return new float[]{e.px, e.py};
        if (e.pts == null || e.pts.length < 2) return new float[]{0, 0};
        double x = 0, y = 0;
        int n = e.pts.length / 2;
        for (int i = 0; i < n; i++) { x += e.pts[i * 2]; y += e.pts[i * 2 + 1]; }
        return new float[]{(float) (x / n), (float) (y / n)};
    }

    private static String valueOf(DxfParser.Entity e) {
        if (e.isText) return e.text == null ? "" : e.text.replace('\n', ' ').trim();
        float[] c = center(e);
        return String.format(Locale.US, "%.2f, %.2f", c[0], c[1]);
    }

    private static long qi(float v, double q) { return Math.round((double) v / q); }

    private static int cnt(Map<String, Integer> m, String k) {
        Integer v = m.get(k);
        return v == null ? 0 : v;
    }

    private static List<DxfParser.Entity> bucket(Map<String, List<DxfParser.Entity>> m, String k) {
        List<DxfParser.Entity> l = m.get(k);
        if (l == null) { l = new ArrayList<>(); m.put(k, l); }
        return l;
    }

    private static List<DxfParser.Entity> safe(List<DxfParser.Entity> l) {
        return l == null ? new ArrayList<DxfParser.Entity>() : l;
    }

    // ------------------------------------------------------------------
    // 坐标对齐与变换
    // ------------------------------------------------------------------

    /** 返回 {sx, sy, tx, ty}：把 B 坐标线性映射到 A 坐标系。 */
    private static double[] alignTransform(DxfParser.Result a, DxfParser.Result b) {
        if (a == null || b == null || !a.hasGeom || !b.hasGeom) return new double[]{1, 1, 0, 0};
        double bw = b.fMaxX() - b.fMinX(), bh = b.fMaxY() - b.fMinY();
        if (bw < 1e-9 || bh < 1e-9) return new double[]{1, 1, 0, 0};
        double sx = (a.fMaxX() - a.fMinX()) / bw;
        double sy = (a.fMaxY() - a.fMinY()) / bh;
        // 缩放差异过大时不做对齐，避免把局部改动误判成整图变化
        if (sx < 0.2 || sx > 5 || sy < 0.2 || sy > 5) return new double[]{1, 1, 0, 0};
        return new double[]{sx, sy,
                a.fMinX() - b.fMinX() * sx,
                a.fMinY() - b.fMinY() * sy};
    }

    /** 深拷贝并变换图元坐标（不改原图纸数据）。 */
    private static DxfParser.Entity transform(DxfParser.Entity s,
                                              double sx, double sy, double tx, double ty) {
        DxfParser.Entity e = new DxfParser.Entity();
        e.type = s.type; e.color = s.color; e.layer = s.layer;
        e.strokeWidth = s.strokeWidth; e.closed = s.closed; e.text = s.text;
        e.theight = s.theight; e.textAlign = s.textAlign;
        e.isText = s.isText; e.isPoint = s.isPoint; e.isFilled = s.isFilled;
        e.tx = (float) (s.tx * sx + tx); e.ty = (float) (s.ty * sy + ty);
        e.px = (float) (s.px * sx + tx); e.py = (float) (s.py * sy + ty);
        if (s.pts != null) {
            e.pts = new float[s.pts.length];
            for (int i = 0; i + 1 < s.pts.length; i += 2) {
                e.pts[i] = (float) (s.pts[i] * sx + tx);
                e.pts[i + 1] = (float) (s.pts[i + 1] * sy + ty);
            }
        }
        return e;
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }
}
