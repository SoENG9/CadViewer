package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * 3D 方向指示器（参考 CAD Assistant 右下角视图立方）：
 * 实时显示模型三轴在屏幕上的投影方向与当前朝向观察者的主轴。
 * 由宿主 Model3DView 在每帧渲染后刷新旋转矩阵快照并触发重绘。
 */
public final class OrientationGizmo extends View {

    private final Model3DView model;
    private final float[] m = new float[16];

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public OrientationGizmo(Context c, Model3DView model) {
        super(c);
        this.model = model;
        linePaint.setStrokeWidth(3f);
        txtPaint.setTextSize(22f);
        txtPaint.setTextAlign(Paint.Align.CENTER);
        bgPaint.setColor(0x66000000);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        model.snapshotRotation(m);
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(cx, cy) * 0.72f;

        canvas.drawCircle(cx, cy, Math.min(cx, cy), bgPaint);

        String[] names = {"X", "Y", "Z"};
        int[] colors = {0xFFEF5350, 0xFF66BB6A, 0xFF42A5F5};
        String bestName = "";
        float bestZ = -Float.MAX_VALUE;
        for (int a = 0; a < 3; a++) {
            float vx = a == 0 ? 1f : 0f;
            float vy = a == 1 ? 1f : 0f;
            float vz = a == 2 ? 1f : 0f;
            // 旋转矩阵（列主序）× 单位轴 → 屏幕投影（GL 的 y 向上，屏幕取反）
            float sx = m[0] * vx + m[4] * vy + m[8] * vz;
            float sy = m[1] * vx + m[5] * vy + m[9] * vz;
            float sz = m[2] * vx + m[6] * vy + m[10] * vz;
            linePaint.setColor(colors[a]);
            canvas.drawLine(cx, cy, cx + sx * r, cy - sy * r, linePaint);
            dotPaint.setColor(colors[a]);
            canvas.drawCircle(cx + sx * r, cy - sy * r, 8f, dotPaint);
            txtPaint.setColor(colors[a]);
            canvas.drawText(names[a], cx + sx * r * 1.22f, cy - sy * r * 1.22f + 8f, txtPaint);
            if (sz > bestZ) { bestZ = sz; bestName = "+" + names[a]; }
            if (-sz > bestZ) { bestZ = -sz; bestName = "-" + names[a]; }
        }
        // 当前朝向观察者的主轴（模型 Y 常为上，标注 TOP）
        if (bestName.equals("+Y")) bestName = "TOP";
        else if (bestName.equals("-Y")) bestName = "BOTTOM";
        else if (bestName.equals("+X")) bestName = "RIGHT";
        else if (bestName.equals("-X")) bestName = "LEFT";
        else if (bestName.equals("+Z")) bestName = "FRONT";
        else if (bestName.equals("-Z")) bestName = "BACK";
        txtPaint.setTextSize(17f);
        txtPaint.setColor(0xFFECEFF1);
        canvas.drawText(bestName, cx, cy - r * 0.18f, txtPaint);
    }
}
