package com.workbuddy.cadviewer;

/**
 * 2D 测量模式。对矢量图纸（DXF/DWG/SVG/…）与位图页（PDF/扫描图片）同样生效。
 * 位图页没有真实单位，需先用「设比例」标定，结果才会显示为实际尺寸。
 */
public enum MeasureMode {

    FREE("自由长度", "两点直线距离；连续取点自动累加折线总长", 2, 12),
    HORIZONTAL("水平长度", "取两点，只量水平投影 |ΔX|，自动画水平尺寸线与引导线", 2, 2),
    VERTICAL("竖直长度", "取两点，只量竖直投影 |ΔY|，自动画竖直尺寸线与引导线", 2, 2),
    ANGLE("角度", "依次取 起点 → 顶点 → 终点，量两边夹角", 3, 3),
    ARC("弧长", "依次取 起点 → 弧上一点 → 终点，按外接圆算弧长（优弧也支持）", 3, 3),
    AREA("面积", "依次取多边形各顶点，自动闭合，实时给出面积与周长", 3, 32),
    COORD("坐标", "取一点，显示该点图纸坐标 X / Y；再点一次开始新测量", 1, 1),
    RADIUS("半径/直径", "点选圆或圆弧，直接读半径、直径与圆心（无需取点）", 1, 1);

    public final String label;
    public final String hint;
    /** 得到结果所需的最少点数。 */
    public final int minPoints;
    /** 点数上限；达到后再取点即开始新一次测量（面积模式为顶点上限）。 */
    public final int maxPoints;

    MeasureMode(String label, String hint, int minPoints, int maxPoints) {
        this.label = label;
        this.hint = hint;
        this.minPoints = minPoints;
        this.maxPoints = maxPoints;
    }
}
