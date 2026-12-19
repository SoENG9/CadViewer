package com.workbuddy.cadviewer;

/**
 * 正交 / 极轴约束：把新取点投影到「相对上一点的水平或竖直方向」。
 *
 * <p>纯数学，不依赖 Android，便于桌面 JVM 回归。规则极简：
 * 比较 |Δx| 与 |Δy|，取位移更小的那个轴对齐——即用户往右偏上就锁水平，
 * 往右上偏得更竖就锁竖直，与 CAD 的「正交模式（F8）」直觉一致。
 *
 * <p>只作用于**轻点取点**。长按放大镜是精确吸附，取到的本来就是图纸真实特征，
 * 再把它挪到轴线上会破坏精度，因此那条链路不受约束影响。
 */
public final class OrthoSnap {

    public static final int AXIS_NONE = 0;
    public static final int AXIS_HORIZONTAL = 1;
    public static final int AXIS_VERTICAL = 2;

    private OrthoSnap() {}

    /**
     * @return {x, y, axis}，axis 取 {@link #AXIS_HORIZONTAL} / {@link #AXIS_VERTICAL}；
     *         关闭约束或两点重合时原样返回 {@link #AXIS_NONE}。
     */
    public static float[] snap(float ax, float ay, float px, float py, boolean enabled) {
        if (!enabled) return new float[]{px, py, AXIS_NONE};
        float dx = px - ax, dy = py - ay;
        if (Math.abs(dx) < 1e-9f && Math.abs(dy) < 1e-9f) {
            return new float[]{px, py, AXIS_NONE};
        }
        if (Math.abs(dy) <= Math.abs(dx)) {
            return new float[]{px, ay, AXIS_HORIZONTAL};
        }
        return new float[]{ax, py, AXIS_VERTICAL};
    }

    /** 屏幕夹角（度），用于提示「已锁定水平 0°/竖直 90°」。 */
    public static double angleDeg(float ax, float ay, float px, float py) {
        double a = Math.toDegrees(Math.atan2(py - ay, px - ax));
        if (a < 0) a += 360.0;
        return a;
    }
}
