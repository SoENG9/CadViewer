package com.workbuddy.cadviewer;

/**
 * 3D 剖切平面（模型局部坐标系）：轴对齐平面 + 保留侧判定。
 *
 * 平面固定在正轴 s = pos × 半径 处；flip 只翻转保留侧，不移动平面位置：
 *   flip=false：保留 axis >= s（n = +axis，d = s）
 *   flip=true ：保留 axis <= s（n = -axis，d = -s）
 * 片元着色器按 dot(n,p) - d >= 0 保留、否则 discard；
 * 剖面填充盖放在 planePos() 处、法线取 normal()（恒指向保留侧）。
 * 纯 Java，不依赖 Android API，可在桌面 JVM 上回归验证。
 */
public final class ClipPlane {

    public final float nx, ny, nz, d;
    private final float planePos;

    public ClipPlane(int axis, float pos, boolean flip, float radius) {
        this.planePos = pos * Math.max(radius, 1e-6f);
        if (axis == 0) {
            nx = flip ? -1f : 1f; ny = 0f; nz = 0f;
        } else if (axis == 1) {
            nx = 0f; ny = flip ? -1f : 1f; nz = 0f;
        } else {
            nx = 0f; ny = 0f; nz = flip ? -1f : 1f;
        }
        this.d = flip ? -planePos : planePos;
    }

    /** 是否保留该点（剖切开启时拾取特征也用它过滤）。 */
    public boolean keeps(float x, float y, float z) {
        return nx * x + ny * y + nz * z - d >= 0f;
    }

    /** 平面法线（恒指向保留侧，供剖面填充盖受光与朝向使用）。 */
    public float[] normal() { return new float[]{nx, ny, nz}; }

    /** 平面在正轴上的位置（供填充盖四边形顶点使用，与 flip 无关）。 */
    public float planePos() { return planePos; }
}
