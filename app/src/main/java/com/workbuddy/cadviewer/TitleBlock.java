package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 标题栏识别：从 DXF 的文字实体里抽「图名 / 图号 / 比例 / 材料 / 日期 / 重量 / 张次」。
 *
 * <p>工程图标题栏是纯 TEXT 拼出来的表格，没有语义标记，因此走三条策略：
 * <ol>
 *   <li><b>拆行</b>：DXF 的 MTEXT 常把「名称 / 材料 / 比例」塞进同一个实体（多行），
 *       先按行拆开、按字高推算每行的基线，否则整块文字会被当成一条超长字符串丢弃；</li>
 *   <li><b>取值</b>：命中关键字后取其后内容（「比例 1:1」→「1:1」，遇双空格 / 竖线截断）；
 *       若关键字后面什么都没有（独立标签格），再找它右侧 / 下方最近的文字当值；</li>
 *   <li><b>兜底</b>：同一文字块里识别出字段时，把该块首行当图名——
 *       这类标题栏普遍是「第一行零件名、后面几行材料/比例」，但会排除「技术要求」这类误判。</li>
 * </ol>
 *
 * <p>不做 OCR：PDF / 扫描件不是矢量文字，猜出来的值比没有更糟，那类图纸这里直接返回空。
 * 纯 Java，无 Android 依赖，可桌面回归。
 */
public final class TitleBlock {

    public String name = "";
    public String number = "";
    public String scale = "";
    public String material = "";
    public String date = "";
    public String weight = "";
    public String sheet = "";

    private static final Pattern SCALE_PAT = Pattern.compile("(\\d+\\s*[:：]\\s*\\d+)");

    /** 名称兜底时排除的「不是图名」的首行。 */
    private static final String[] NAME_BLACKLIST =
            {"技术要求", "说明", "未注", "图框", "标题", "明细", "更改", "校对", "审核"};

    /** 字段顺序即输出顺序；长关键字在前，避免「名称」先于「零件名称」误配。 */
    private static final String[][] KEYS = {
            {"name", "零件名称", "图纸名称", "部件名称", "图名", "名称", "TITLE", "PART NAME", "NAME"},
            {"number", "图纸编号", "图样编号", "图号", "DRAWING NO", "DWG NO", "DRAWING NUMBER", "PART NO"},
            {"scale", "比例", "SCALE"},
            {"material", "材料", "材质", "MATERIAL"},
            {"weight", "重量", "WEIGHT", "MASS"},
            {"date", "日期", "DATE"},
            {"sheet", "张次", "SHEET"},
    };

    private static final class Line {
        String text;
        float x, y, h;
        int block;
    }

    public boolean isEmpty() {
        return name.isEmpty() && number.isEmpty() && scale.isEmpty() && material.isEmpty()
                && date.isEmpty() && weight.isEmpty() && sheet.isEmpty();
    }

    /** 「名称：法兰盘 · 图号：CV-001 …」单行描述；全空返回空串。 */
    public String describe() {
        StringBuilder b = new StringBuilder();
        append(b, "名称", name);
        append(b, "图号", number);
        append(b, "比例", scale);
        append(b, "材料", material);
        append(b, "重量", weight);
        append(b, "日期", date);
        append(b, "张次", sheet);
        return b.toString();
    }

    private static void append(StringBuilder b, String k, String v) {
        if (v == null || v.isEmpty()) return;
        if (b.length() > 0) b.append(" · ");
        b.append(k).append('：').append(v);
    }

    /** 从解析结果里识别标题栏；无法判断时返回空对象（各字段为空串）。 */
    public static TitleBlock from(DxfParser.Result r) {
        TitleBlock t = new TitleBlock();
        if (r == null || r.entities == null) return t;

        List<Line> lines = splitLines(r);
        if (lines.isEmpty()) return t;

        // 标题栏通常在右下角：该区域的行走在前面、命中优先；其余仍然参与，
        // 避免漏掉右上 / 左下的标题栏，或被角落里的无关文字抢先。
        float minX = r.hasFitBounds ? r.fitMinX : r.minX;
        float minY = r.hasFitBounds ? r.fitMinY : r.minY;
        float maxX = r.hasFitBounds ? r.fitMaxX : r.maxX;
        float maxY = r.hasFitBounds ? r.fitMaxY : r.maxY;
        List<Line> ordered = new ArrayList<>(lines.size());
        if (maxX > minX && maxY > minY) {
            float x0 = minX + (maxX - minX) * 0.55f;
            float y0 = minY + (maxY - minY) * 0.45f;
            for (Line l : lines) if (l.x >= x0 && l.y <= y0) ordered.add(l);
        }
        for (Line l : lines) if (!ordered.contains(l)) ordered.add(l);

        ArrayList<Integer> hitBlocks = new ArrayList<>();
        for (Line l : ordered) {
            String work = normalize(l.text);
            if (work.isEmpty()) continue;
            for (String[] row : KEYS) {
                if (filled(t, row[0])) continue;
                String key = null;
                int at = -1;
                for (int i = 1; i < row.length; i++) {
                    int p = indexOfKeyword(work, row[i]);
                    if (p >= 0) { key = row[i]; at = p; break; }
                }
                if (key == null) continue;
                String rest = stripLead(work.substring(at + key.length()));
                String val = cutTail(rest);
                if (val.isEmpty()) val = neighborValue(ordered, l);
                val = cleanup(val);
                if (val.isEmpty()) continue;
                put(t, row[0], val);
                if (!hitBlocks.contains(l.block)) hitBlocks.add(l.block);
            }
        }

        // 图名兜底：同一文字块里出现了字段，则首行多半就是零件名。
        // 若整块没有任何关键字，但含「单位 mm」这类栏格标注且至少两行，也按标题栏处理。
        if (t.name.isEmpty()) {
            for (int id : hitBlocks) {
                String first = firstLineOfBlock(lines, id);
                if (!first.isEmpty()) { t.name = first; break; }
            }
        }
        if (t.name.isEmpty()) collectUnitBlocks(lines, hitBlocks);
        if (t.name.isEmpty()) {
            for (int id : hitBlocks) {
                String first = firstLineOfBlock(lines, id);
                if (!first.isEmpty()) { t.name = first; break; }
            }
        }

        // 比例兜底：标题栏里常直接写「1:2」而没有「比例」二字
        if (t.scale.isEmpty()) {
            for (Line l : lines) {
                Matcher m = SCALE_PAT.matcher(normalize(l.text));
                if (m.find()) { t.scale = m.group(1).replace("：", ":").replace(" ", ""); break; }
            }
        }
        return t;
    }

    /** 多行文字按行拆开；换行后每行基线按字高的 1.35 倍下移（DXF 的 Y 向上）。 */
    private static List<Line> splitLines(DxfParser.Result r) {
        ArrayList<Line> out = new ArrayList<>();
        int block = 0;
        for (DxfParser.Entity e : r.entities) {
            if (!e.isText || e.text == null) continue;
            block++;
            String[] parts = e.text.split("\n");
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i].trim();
                if (s.isEmpty()) continue;
                Line l = new Line();
                l.text = s;
                l.x = e.tx;
                l.y = e.ty - i * Math.max(e.theight, 1f) * 1.35f;
                l.h = e.theight > 0 ? e.theight : 3f;
                l.block = block;
                out.add(l);
            }
        }
        return out;
    }

    /** 把「含单位标注且至少两行」的文字块也视作标题栏（很多图只写图名 + 未注圆角 + 单位）。 */
    private static void collectUnitBlocks(List<Line> lines, List<Integer> out) {
        for (Line l : lines) {
            if (!normalize(l.text).contains("单位")) continue;
            int count = 0;
            for (Line q : lines) if (q.block == l.block) count++;
            if (count >= 2 && !out.contains(l.block)) out.add(l.block);
        }
    }

    private static boolean filled(TitleBlock t, String f) {
        switch (f) {
            case "name": return !t.name.isEmpty();
            case "number": return !t.number.isEmpty();
            case "scale": return !t.scale.isEmpty();
            case "material": return !t.material.isEmpty();
            case "weight": return !t.weight.isEmpty();
            case "date": return !t.date.isEmpty();
            case "sheet": return !t.sheet.isEmpty();
            default: return true;
        }
    }

    private static void put(TitleBlock t, String f, String v) {
        switch (f) {
            case "name": if (t.name.isEmpty()) t.name = v; break;
            case "number": if (t.number.isEmpty()) t.number = v; break;
            case "scale": if (t.scale.isEmpty()) t.scale = v; break;
            case "material": if (t.material.isEmpty()) t.material = v; break;
            case "date": if (t.date.isEmpty()) t.date = v; break;
            case "weight": if (t.weight.isEmpty()) t.weight = v; break;
            case "sheet": if (t.sheet.isEmpty()) t.sheet = v; break;
            default: break;
        }
    }

    /** 全角转半角冒号、压缩空白，便于关键字匹配。 */
    private static String normalize(String s) {
        if (s == null) return "";
        return s.replace('：', ':').replace('\u3000', ' ').replaceAll("\\s+", " ").trim();
    }

    /** 关键字定位：ASCII 关键字不区分大小写；中文直接包含判断。 */
    private static int indexOfKeyword(String s, String k) {
        boolean ascii = k.matches("[A-Z0-9 .]+");
        if (ascii) return s.toUpperCase(Locale.US).indexOf(k);
        return s.indexOf(k);
    }

    /** 去掉关键字后紧跟的分隔符：「比例 1:1」「比例:1:1」「比例－1:1」。 */
    private static String stripLead(String s) {
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == ':' || c == '=' || c == ' ' || c == '-' || c == '　' || c == '·') i++;
            else break;
        }
        return s.substring(i).trim();
    }

    /** 截断到下一个栏格：双空格、竖线、分隔点都视为值的结束。 */
    private static String cutTail(String s) {
        String out = s;
        int cut = out.length();
        int a = out.indexOf("  ");
        if (a >= 0 && a < cut) cut = a;
        int b = out.indexOf('|');
        if (b >= 0 && b < cut) cut = b;
        int c = out.indexOf(" · ");
        if (c >= 0 && c < cut) cut = c;
        out = out.substring(0, cut).trim();
        while (out.endsWith(",") || out.endsWith(";") || out.endsWith("。") || out.endsWith("，")) {
            out = out.substring(0, out.length() - 1).trim();
        }
        return out;
    }

    /**
     * 标签右侧 / 下方最近的文字当值。工程图标题栏里值与标签同高、紧邻右侧，
     * 少数竖排栏格值在标签下方，所以两种方向都试，右侧优先。
     */
    private static String neighborValue(List<Line> lines, Line label) {
        float hRef = label.h > 0 ? label.h : 3f;
        Line best = null;
        float bestScore = Float.MAX_VALUE;
        for (Line e : lines) {
            if (e == label) continue;
            float dx = e.x - label.x, dy = e.y - label.y;
            boolean right = dx > 0 && dx < hRef * 14 && Math.abs(dy) < hRef * 1.2f;
            boolean below = dy < 0 && Math.abs(dy) < hRef * 4 && Math.abs(dx) < hRef * 1.5f;
            if (!right && !below) continue;
            if (isLabelOnly(e.text)) continue;    // 别把下一栏的标签当值
            float score = right ? dx : Math.abs(dy) * 3f + 1f;
            if (score < bestScore) { bestScore = score; best = e; }
        }
        return best == null ? "" : normalize(best.text);
    }

    private static boolean isLabelOnly(String s) {
        String n = normalize(s);
        for (String[] row : KEYS) {
            for (int i = 1; i < row.length; i++) {
                if (n.equalsIgnoreCase(row[i])) return true;
            }
        }
        return false;
    }

    /** 同一文字块的首行，作为图名候选；命中黑名单直接放弃。 */
    private static String firstLineOfBlock(List<Line> lines, int block) {
        String first = "";
        for (Line l : lines) {
            if (l.block != block) continue;
            first = normalize(l.text);
            break;
        }
        if (first.isEmpty() || first.length() > 28) return "";
        for (String bad : NAME_BLACKLIST) if (first.contains(bad)) return "";
        if (isLabelOnly(first)) return "";
        for (String[] row : KEYS) {
            for (int i = 1; i < row.length; i++) {
                if (indexOfKeyword(first, row[i]) >= 0) return "";
            }
        }
        return first;
    }

    /** 去掉值里残留的标签前缀与多余符号（「图号:AB-9」→「AB-9」，「1:5」保持原样）。 */
    private static String cleanup(String v) {
        String s = normalize(v);
        if (s.isEmpty()) return "";
        int c = s.indexOf(':');
        if (c > 0 && c < 12 && isLabelOnly(s.substring(0, c))) {
            s = s.substring(c + 1).trim();
        }
        while (s.startsWith("-") || s.startsWith("_")) s = s.substring(1).trim();
        if (s.length() > 36) s = s.substring(0, 36);
        return s;
    }
}
