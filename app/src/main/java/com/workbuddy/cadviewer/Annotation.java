package com.workbuddy.cadviewer;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 一条批注。坐标一律存**图纸坐标**（不是屏幕坐标），
 * 因此平移/缩放/旋转后批注始终贴在图纸上，换设备分辨率也不漂移。
 */
public final class Annotation {

    public static final int FREE = 0;
    public static final int ARROW = 1;
    public static final int CLOUD = 2;
    public static final int TEXT = 3;
    public static final int ERASER = 4;
    /** 平移/缩放模式：叠加层不拦截触摸，事件透传给图纸 View。 */
    public static final int PAN = 5;
    /** v1.8.0 引线标注：起点箭头指向构件，末端带文字说明（对标「引线标注」）。 */
    public static final int LEADER = 6;

    public int type = FREE;
    public int color = 0xFFFF5252;
    public float[] pts = new float[0];   // [x0,y0,x1,y1,...] 图纸坐标
    public String text = "";
    public float width = 3f;

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("t", type);
            o.put("c", color);
            o.put("w", (double) width);
            o.put("s", text == null ? "" : text);
            JSONArray a = new JSONArray();
            for (float v : pts) a.put((double) v);
            o.put("p", a);
        } catch (Exception ignored) { }
        return o;
    }

    public static Annotation fromJson(JSONObject o) {
        Annotation a = new Annotation();
        try {
            a.type = o.optInt("t", FREE);
            a.color = o.optInt("c", 0xFFFF5252);
            a.width = (float) o.optDouble("w", 3.0);
            a.text = o.optString("s", "");
            JSONArray arr = o.optJSONArray("p");
            if (arr != null) {
                a.pts = new float[arr.length()];
                for (int i = 0; i < arr.length(); i++) a.pts[i] = (float) arr.optDouble(i, 0.0);
            }
        } catch (Exception ignored) { }
        return a;
    }
}
