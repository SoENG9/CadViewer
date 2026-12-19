package com.workbuddy.cadviewer;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地持久化：显示设置、最近打开、批注（按文件 key 单独存）。
 * 只用 SharedPreferences + org.json，不引入数据库或第三方库。
 */
public final class AppPrefs {

    private static final String PREF = "cadviewer";
    private static final int MAX_RECENT = 12;

    private AppPrefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    // ---------------- 显示设置 ----------------
    public static DrawSettings loadDisplay(Context c) {
        SharedPreferences p = sp(c);
        DrawSettings s = new DrawSettings();
        s.bgColor = p.getInt("bg", DrawSettings.BG_DARK);
        s.invert = p.getBoolean("invert", false);
        s.lineWidthScale = p.getFloat("lineWidth", 1f);
        s.fullscreen = p.getBoolean("fullscreen", false);
        s.wireframe = p.getBoolean("wireframe", false);
        s.edges = p.getBoolean("edges", true);
        s.modelColors = p.getBoolean("modelColors", true);
        s.dualUnits = p.getBoolean("dualUnits", true);
        s.clamp();
        return s;
    }

    public static void saveDisplay(Context c, DrawSettings s) {
        s.clamp();
        sp(c).edit()
                .putInt("bg", s.bgColor)
                .putBoolean("invert", s.invert)
                .putFloat("lineWidth", s.lineWidthScale)
                .putBoolean("fullscreen", s.fullscreen)
                .putBoolean("wireframe", s.wireframe)
                .putBoolean("edges", s.edges)
                .putBoolean("modelColors", s.modelColors)
                .putBoolean("dualUnits", s.dualUnits)
                .apply();
    }

    // ---------------- v1.9.0：公差判定（全局一份） ----------------
    public static Tolerance loadTolerance(Context c) {
        return Tolerance.fromJson(sp(c).getString("tolerance", ""));
    }

    public static void saveTolerance(Context c, Tolerance t) {
        sp(c).edit().putString("tolerance", t == null ? "" : t.toJson()).apply();
    }

    // ---------------- 最近打开 ----------------
    public static final class Recent {
        public String name;
        /** v1.24.0：友好显示名（真实文件名），本地化缓存名只用于内部打开。旧数据为空时回退 name。 */
        public String display = "";
        public String uri = "";
        public String asset = "";
        public boolean is3d;
        public long time;
    }

    public static List<Recent> loadRecent(Context c) {
        List<Recent> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(sp(c).getString("recent", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Recent r = new Recent();
                r.name = o.optString("name", "");
                r.display = o.optString("display", "");
                r.uri = o.optString("uri", "");
                r.asset = o.optString("asset", "");
                r.is3d = o.optBoolean("is3d", false);
                r.time = o.optLong("time", 0L);
                if (!r.name.isEmpty()) out.add(r);
            }
        } catch (Exception ignored) { }
        return out;
    }

    public static void addRecent(Context c, String name, String uri, String asset, boolean is3d) {
        addRecent(c, name, uri, asset, is3d, null);
    }

    /**
     * v1.24.0：displayName 为友好显示名（真实文件名）。本地化缓存名（in_ 时间戳）只作内部打开用，
     * 不进「最近打开」的显示，避免列表被一堆 in_1794… 污染。
     */
    public static void addRecent(Context c, String name, String uri, String asset, boolean is3d,
                                 String displayName) {
        if (name == null || name.isEmpty()) return;
        String disp = (displayName != null && !displayName.isEmpty()) ? displayName : name;
        List<Recent> list = loadRecent(c);
        // 同显示名或同 URI 去重，置顶
        List<Recent> kept = new ArrayList<>();
        String key = disp;
        for (Recent r : list) {
            String rk = (r.display != null && !r.display.isEmpty()) ? r.display : r.name;
            boolean same = rk.equals(key)
                    || (!uri.isEmpty() && !r.uri.isEmpty() && r.uri.equals(uri));
            if (!same) kept.add(r);
        }
        Recent top = new Recent();
        top.name = name;
        top.display = disp;
        top.uri = uri == null ? "" : uri;
        top.asset = asset == null ? "" : asset;
        top.is3d = is3d;
        top.time = System.currentTimeMillis();
        kept.add(0, top);
        while (kept.size() > MAX_RECENT) kept.remove(kept.size() - 1);

        JSONArray arr = new JSONArray();
        for (Recent r : kept) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", r.name);
                o.put("display", r.display == null ? "" : r.display);
                o.put("uri", r.uri);
                o.put("asset", r.asset);
                o.put("is3d", r.is3d);
                o.put("time", r.time);
                arr.put(o);
            } catch (Exception ignored) { }
        }
        sp(c).edit().putString("recent", arr.toString()).apply();
    }

    public static void clearRecent(Context c) {
        sp(c).edit().remove("recent").apply();
    }

    /**
     * v1.26.1：移除指定 URI 的「最近打开」记录（临时授权失效时自动清理坏记录）。
     * 用 uri 精确匹配；无匹配时保持原样。
     */
    public static void removeRecentByUri(Context c, String uri) {
        if (uri == null || uri.isEmpty()) return;
        List<Recent> list = loadRecent(c);
        List<Recent> kept = new ArrayList<>();
        for (Recent r : list) {
            if (uri.equals(r.uri)) continue;
            kept.add(r);
        }
        if (kept.size() == list.size()) return;
        JSONArray arr = new JSONArray();
        for (Recent r : kept) {
            try {
                JSONObject o = new JSONObject();
                o.put("name", r.name);
                o.put("display", r.display == null ? "" : r.display);
                o.put("uri", r.uri);
                o.put("asset", r.asset);
                o.put("is3d", r.is3d);
                o.put("time", r.time);
                arr.put(o);
            } catch (Exception ignored) { }
        }
        sp(c).edit().putString("recent", arr.toString()).apply();
    }

    // ---------------- 批注（按文件 key 存 JSON 数组） ----------------
    public static String loadAnnotations(Context c, String key) {
        return sp(c).getString("anno_" + key, "[]");
    }

    public static void saveAnnotations(Context c, String key, String json) {
        sp(c).edit().putString("anno_" + key, json == null ? "[]" : json).apply();
    }

    // ---------------- 固化尺寸标注（按文件 key） ----------------
    public static String loadDims(Context c, String key) {
        return sp(c).getString("dims_" + key, "[]");
    }

    public static void saveDims(Context c, String key, String json) {
        sp(c).edit().putString("dims_" + key, json == null ? "[]" : json).apply();
    }

    // ---------------- 测量记录（按文件 key） ----------------
    public static String loadMeasureLog(Context c, String key) {
        return sp(c).getString("mlog_" + key, "[]");
    }

    public static void saveMeasureLog(Context c, String key, String json) {
        sp(c).edit().putString("mlog_" + key, json == null ? "[]" : json).apply();
    }

    // ---------------- 视图书签 / 上次视角（按文件 key） ----------------
    public static String loadViewBookmarks(Context c, String key) {
        return sp(c).getString("vb_" + key, "");
    }

    public static void saveViewBookmarks(Context c, String key, String json) {
        sp(c).edit().putString("vb_" + key, json == null ? "" : json).apply();
    }

    // ---------------- v1.10.0：标注包（.cvproj） ----------------
    /** 各类成果的存储前缀，导出包时按前缀扫描同一图纸的所有页。 */



    // ---------------- 显示单位 ----------------
    public static String loadUnit(Context c) {
        return sp(c).getString("unit", "");
    }

    public static void saveUnit(Context c, String u) {
        sp(c).edit().putString("unit", u == null ? "" : u).apply();
    }


}
