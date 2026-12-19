package com.workbuddy.cadviewer;

/** 拾取交互的可配置项（纯 Java，便于测试）。 */
public final class PickConfig {

    /** 吸附阈值（屏幕像素），默认 10px。 */
    public int snapPx = 10;
    /** 放大镜倍率，2–4 倍。 */
    public float magnify = 3f;
    /** 长按触发阈值（毫秒），固定 300ms。 */
    public long longPressMs = 300L;
    /** 放大镜半径（像素）。 */
    public float loupeRadius = 96f;
    /** 是否在放大镜内显示全部可见候选。 */
    public boolean showAllCandidates = true;

    /** 钳制到合法区间，避免配置界面/持久化写入越界值。 */
    public void clamp() {
        if (snapPx < 4) snapPx = 4;
        if (snapPx > 32) snapPx = 32;
        if (magnify < 2f) magnify = 2f;
        if (magnify > 4f) magnify = 4f;
        if (longPressMs < 100L) longPressMs = 100L;
        if (longPressMs > 1000L) longPressMs = 1000L;
        if (loupeRadius < 60f) loupeRadius = 60f;
        if (loupeRadius > 160f) loupeRadius = 160f;
    }
}
