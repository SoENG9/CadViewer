package com.workbuddy.cadviewer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 测量记录：一次会话内逐条积累，可复制 / 导出 CSV。
 * 纯 Java（org.json 除外），便于 JVM 回归。
 */
public final class MeasureLog {

    public static final class Entry {
        public String mode = "";    // 模式名（自由长度 / 夹角 / 两点距离…）
        public String main = "";    // 主数值
        public String detail = "";  // 明细
        public long time;
    }

    private final List<Entry> items = new ArrayList<>();

    public int size() { return items.size(); }
    public List<Entry> entries() { return items; }

    public void add(String mode, String main, String detail) {
        if (main == null || main.isEmpty()) return;   // 只记有数值的完整结果
        Entry e = new Entry();
        e.mode = mode == null ? "" : mode;
        e.main = main;
        e.detail = detail == null ? "" : detail;
        e.time = System.currentTimeMillis();
        // 与上一条完全相同则不重复记录
        if (!items.isEmpty()) {
            Entry p = items.get(items.size() - 1);
            if (p.main.equals(e.main) && p.detail.equals(e.detail) && p.mode.equals(e.mode)) return;
        }
        items.add(e);
    }

    public void clear() { items.clear(); }

    /** v1.13.0：删除单条记录（记错一条不必清空全部）。 */
    public boolean remove(int index) {
        if (index < 0 || index >= items.size()) return false;
        items.remove(index);
        return true;
    }

    /** 纯文本视图（复制用）。 */
    public String toText(String title) {
        StringBuilder sb = new StringBuilder();
        sb.append("CadViewer 测量记录");
        if (title != null && !title.isEmpty()) sb.append(" - ").append(title);
        sb.append('\n');
        SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.US);
        for (int i = 0; i < items.size(); i++) {
            Entry e = items.get(i);
            sb.append(i + 1).append(". [").append(e.mode).append("] ")
                    .append(e.main);
            if (!e.detail.isEmpty()) sb.append("  (").append(e.detail).append(')');
            sb.append("  @").append(f.format(new Date(e.time)));
            // v1.9.0：复制文本 / PDF 报告一并带上第二套单位
            String dual = Units.dual(e.main);
            if (!dual.isEmpty()) sb.append("  [").append(dual).append(']');
            sb.append('\n');
        }
        return sb.toString();
    }

    /** CSV（含表头；调用方负责写入 BOM）。 */
    public String toCsv(String title) {
        StringBuilder sb = new StringBuilder();
        sb.append("序号,图纸,模式,结果,明细,时间,换算\r\n");
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        for (int i = 0; i < items.size(); i++) {
            Entry e = items.get(i);
            sb.append(i + 1).append(',')
                    .append(csv(title)).append(',')
                    .append(csv(e.mode)).append(',')
                    .append(csv(e.main)).append(',')
                    .append(csv(e.detail)).append(',')
                    .append(f.format(new Date(e.time))).append(',')
                    .append(csv(Units.dual(e.main))).append("\r\n");
        }
        return sb.toString();
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }

    public String toJson() {
        JSONArray arr = new JSONArray();
        for (Entry e : items) {
            JSONObject o = new JSONObject();
            try {
                o.put("m", e.mode);
                o.put("a", e.main);
                o.put("d", e.detail);
                o.put("t", e.time);
                arr.put(o);
            } catch (Exception ignored) { }
        }
        return arr.toString();
    }

    public void loadJson(String json) {
        items.clear();
        try {
            JSONArray arr = new JSONArray(json == null || json.isEmpty() ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.mode = o.optString("m", "");
                e.main = o.optString("a", "");
                e.detail = o.optString("d", "");
                e.time = o.optLong("t", 0L);
                if (!e.main.isEmpty()) items.add(e);
            }
        } catch (Exception ignored) { }
    }

    // ================================================================
    // v1.8.0：测量统计汇总（对标「测量统计 → 结果导出表格」）
    // ================================================================

    /** 一条汇总行：同一模式、同一量纲的记录合并，给出条数与累计值。 */
    public static final class SummaryRow {
        public String category = "";   // 长度 / 面积 / 体积 / 角度 / 直径 / 坐标
        public String mode = "";
        public String unit = "";
        public int count;
        public double sum;
    }

    public static final class Summary {
        public final List<SummaryRow> rows = new ArrayList<>();
        public double totalLength, totalArea, totalVolume;
        public int totalEntries, angleCount, coordCount;

        public String toText(String title) {
            StringBuilder sb = new StringBuilder();
            sb.append("CadViewer 测量统计");
            if (title != null && !title.isEmpty()) sb.append(" - ").append(title);
            sb.append('\n');
            sb.append("共 ").append(totalEntries).append(" 条记录\n");
            for (SummaryRow r : rows) {
                sb.append("· ").append(r.category).append(" / ").append(r.mode)
                        .append("：").append(r.count).append(" 条，合计 ")
                        .append(String.format(java.util.Locale.US, "%.3f", r.sum))
                        .append(' ').append(r.unit).append('\n');
            }
            if (totalLength > 0) sb.append("长度合计：")
                    .append(String.format(java.util.Locale.US, "%.3f", totalLength)).append('\n');
            if (totalArea > 0) sb.append("面积合计：")
                    .append(String.format(java.util.Locale.US, "%.3f", totalArea)).append('\n');
            if (totalVolume > 0) sb.append("体积合计：")
                    .append(String.format(java.util.Locale.US, "%.3f", totalVolume)).append('\n');
            return sb.toString();
        }

        public String toCsv(String title) {
            StringBuilder sb = new StringBuilder();
            sb.append("序号,图纸,量纲,测量模式,记录数,累计值,单位\r\n");
            for (int i = 0; i < rows.size(); i++) {
                SummaryRow r = rows.get(i);
                sb.append(i + 1).append(',').append(csv(title)).append(',')
                        .append(csv(r.category)).append(',')
                        .append(csv(r.mode)).append(',')
                        .append(r.count).append(',')
                        .append(String.format(java.util.Locale.US, "%.4f", r.sum)).append(',')
                        .append(csv(r.unit)).append("\r\n");
            }
            sb.append("合计,").append(csv(title)).append(",长度,,,")
                    .append(String.format(java.util.Locale.US, "%.4f", totalLength)).append(",\r\n");
            sb.append("合计,").append(csv(title)).append(",面积,,,")
                    .append(String.format(java.util.Locale.US, "%.4f", totalArea)).append(",\r\n");
            sb.append("合计,").append(csv(title)).append(",体积,,,")
                    .append(String.format(java.util.Locale.US, "%.4f", totalVolume)).append(",\r\n");
            return sb.toString();
        }
    }

    /** 按量纲 / 模式汇总，长度、面积、体积分别给出合计。 */
    public Summary summary() {
        Summary s = new Summary();
        s.totalEntries = items.size();
        java.util.LinkedHashMap<String, SummaryRow> byKey = new java.util.LinkedHashMap<>();
        for (Entry e : items) {
            String cat = categoryOf(e.mode, e.main);
            double v = firstNumber(e.main);
            String unit = unitOf(e.main);
            if (Double.isNaN(v)) v = 0;
            if (cat.equals("长度")) s.totalLength += v;
            else if (cat.equals("面积")) s.totalArea += v;
            else if (cat.equals("体积")) s.totalVolume += v;
            else if (cat.equals("角度")) s.angleCount++;
            else if (cat.equals("坐标")) s.coordCount++;
            String key = cat + "|" + e.mode + "|" + unit;
            SummaryRow row = byKey.get(key);
            if (row == null) {
                row = new SummaryRow();
                row.category = cat; row.mode = e.mode; row.unit = unit;
                byKey.put(key, row);
            }
            row.count++;
            row.sum += v;
        }
        s.rows.addAll(byKey.values());
        return s;
    }

    /** 量纲判定：优先看单位后缀，其次看模式名。 */
    static String categoryOf(String mode, String main) {
        String m = mode == null ? "" : mode;
        String a = main == null ? "" : main;
        if (a.indexOf('³') >= 0 || a.contains("mm3") || a.contains("cm3")) return "体积";
        if (a.indexOf('²') >= 0 || a.contains("mm2") || a.contains("cm2")) return "面积";
        if (a.indexOf('°') >= 0) return "角度";
        if (m.contains("体积")) return "体积";
        if (m.contains("面积")) return "面积";
        if (m.contains("角度") || m.contains("夹角")) return "角度";
        if (m.contains("坐标")) return "坐标";
        if (m.contains("孔径") || m.contains("半径") || m.contains("直径")) return "直径";
        return "长度";
    }

    /** 取字符串中第一个数值（跳过「Ø」「R」等前缀符号）。 */
    static double firstNumber(String s) {
        if (s == null) return Double.NaN;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[-+]?\\d+(?:\\.\\d+)?").matcher(s);
        if (!m.find()) return Double.NaN;
        try { return Double.parseDouble(m.group()); }
        catch (NumberFormatException e) { return Double.NaN; }
    }

    /** 数值之后的单位（如 mm / mm² / °），取不到时留空。 */
    static String unitOf(String s) {
        if (s == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[-+]?\\d+(?:\\.\\d+)?\\s*([^\\s\\d,;]+)").matcher(s);
        return m.find() ? m.group(1) : "";
    }
}
