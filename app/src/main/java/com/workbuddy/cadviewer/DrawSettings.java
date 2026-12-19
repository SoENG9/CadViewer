package com.workbuddy.cadviewer;

/**
 * 显示配置（纯 Java，便于 JVM 回归）：背景色、反色、线宽倍率、全屏、3D 线框。
 * 2D / 3D 共用一份，统一由 AppPrefs 持久化。
 */
public final class DrawSettings {

    public static final int BG_DARK  = 0xFF121212;
    public static final int BG_LIGHT = 0xFFF5F5F5;
    public static final int BG_BLUE  = 0xFF0C1A2B;

    public int bgColor = BG_DARK;
    /** 反色：实体/文字颜色按 RGB 取反，背景同步取反（浅色图纸避免刺眼）。 */
    public boolean invert = false;
    /** 线宽倍率 0.5–3.0。 */
    public float lineWidthScale = 1f;
    /** 全屏沉浸（隐藏顶栏与底部面板）。 */
    public boolean fullscreen = false;
    /** 3D 线框（全部三角形边）。 */
    public boolean wireframe = false;
    /** 3D 特征边描线：只勾台阶 / 端面 / 轮廓，默认开，手机小屏靠它看清结构。 */
    public boolean edges = true;
    /** v1.7.0：显示模型文件自带的颜色 / 材质色；关闭则统一灰白。 */
    public boolean modelColors = true;
    /** v1.9.0：测量结果并排显示第二套单位（mm ↔ inch，面积 / 体积同步换算）。 */
    public boolean dualUnits = true;

    public void clamp() {
        if (lineWidthScale < 0.5f) lineWidthScale = 0.5f;
        if (lineWidthScale > 3f) lineWidthScale = 3f;
        if (bgColor != BG_LIGHT && bgColor != BG_BLUE && bgColor != BG_DARK) bgColor = BG_DARK;
    }

    /** 实际画布背景色：反色时把背景 RGB 取反（深色↔浅色）。 */
    public int effectiveBg() {
        if (!invert) return bgColor;
        return 0xFF000000 | (~bgColor & 0x00FFFFFF);
    }

    /** 实际图元颜色：反色时对 RGB 取反，保留 alpha。
     *  v1.14.0：黑白模式下统一墨色——浅底（含蓝图反白）画黑，深底画白；
     *  颜色深浅按灰度决定，避免把亮色线画成墨色后和深底融在一起。 */
    public int effectiveColor(int c) {
        if (!invert) return c;
        return (c & 0xFF000000) | (~c & 0x00FFFFFF);
    }

    /** 3D 清屏色（0–1 浮点 RGB）。 */
    public float[] clearColor() {
        int c = effectiveBg();
        return new float[]{((c >> 16) & 0xFF) / 255f,
                ((c >> 8) & 0xFF) / 255f, (c & 0xFF) / 255f, 1f};
    }
}
