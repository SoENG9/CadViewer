package com.workbuddy.cadviewer;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;

/**
 * 视图书签：保存当前缩放/平移/旋转（2D 的 9 值视图矩阵），一键跳回。
 * 另存「上次退出时的视角」，再次打开同一图纸时自动恢复。
 * 纯 Java + org.json，便于 JVM 回归。
 */
public final class ViewBookmarks {

    public static final class Mark {
        public String name = "";
        public float[] m = new float[9];
    }

    public final ArrayList<Mark> marks = new ArrayList<>();
    /** 上次退出的视角；null 表示没有。 */
    public float[] last;

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            if (last != null && last.length == 9) o.put("last", arr(last));
            JSONArray a = new JSONArray();
            for (Mark k : marks) {
                JSONObject j = new JSONObject();
                j.put("n", k.name);
                j.put("m", arr(k.m));
                a.put(j);
            }
            o.put("marks", a);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    private static JSONArray arr(float[] v) throws Exception {
        JSONArray a = new JSONArray();
        for (int i = 0; i < v.length; i++) a.put((double) v[i]);
        return a;
    }

    private static float[] readArr(JSONArray a) {
        if (a == null || a.length() != 9) return null;
        float[] v = new float[9];
        for (int i = 0; i < 9; i++) {
            double d = a.optDouble(i, Double.NaN);
            if (Double.isNaN(d) || Double.isInfinite(d)) return null;
            v[i] = (float) d;
        }
        // 行列式必须非 0，否则是坏数据
        float det = v[0] * v[4] - v[1] * v[3];
        if (Math.abs(det) < 1e-9f) return null;
        return v;
    }

    public static ViewBookmarks load(String json) {
        ViewBookmarks b = new ViewBookmarks();
        if (json == null || json.trim().isEmpty()) return b;
        try {
            JSONObject o = new JSONObject(json);
            b.last = readArr(o.optJSONArray("last"));
            JSONArray a = o.optJSONArray("marks");
            if (a != null) {
                for (int i = 0; i < a.length() && b.marks.size() < 30; i++) {
                    JSONObject j = a.optJSONObject(i);
                    if (j == null) continue;
                    float[] m = readArr(j.optJSONArray("m"));
                    if (m == null) continue;
                    Mark k = new Mark();
                    String n = j.optString("n", "");
                    k.name = n == null || n.isEmpty() ? "书签 " + (b.marks.size() + 1) : n;
                    k.m = m;
                    b.marks.add(k);
                }
            }
        } catch (Exception ignored) {
        }
        return b;
    }
}
