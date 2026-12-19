package com.workbuddy.cadviewer;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/**
 * 放大镜绘制：把源帧（2D 缓存 Bitmap / 3D glReadPixels 局部帧）以指尖为中心放大 2–4 倍，
 * 圆形裁剪显示，叠加中心十字、吸附阈值圈、候选高亮与最佳特征标签。
 *
 * v1.0.16 交互改进（2D 与 3D 共用，外观一致）：
 *  1. 放大镜固定显示在左上角（自动避让顶部工具条 topInset），不再跟随手指——
 *     手指移到哪里放大镜都不晃，视线不用来回追；
 *  2. 选取十字画在手指上方约 72px 处（手指盖不到的位置），与指尖用细线关联；
 *     吸附到特征时十字下方以特征色高亮真实落点，并用虚线连到十字。
 */
final class MagnifierRenderer {

    private MagnifierRenderer() {}

    /** 选取十字相对指尖的上移距离（px），保证不被手指遮挡（约 1.5 个手指宽度）。 */
    private static final float CURSOR_OFFSET = 120f;

    /**
     * 选取十字的屏幕 Y：默认在指尖上方 CURSOR_OFFSET 处；
     * 若会落进放大镜圆内或顶部工具条内，则改到指尖下方。
     * 2D/3D 的拾取坐标也用本方法计算——十字位置就是实际选取点（v1.0.18）。
     *
     * @return 选取十字的屏幕 Y（X 与指尖相同）
     */
    /** 左侧竖排工具条宽度：放大镜与十字都从它右侧开始摆放（0 = 无侧条）。 */
    static volatile float sideInset = 0f;

    static float cursorY(float fx, float fy, float loupeR, float topInset, float viewH) {
        if (topInset < 0f) topInset = 0f;
        float up = fy - CURSOR_OFFSET;
        float loupeCx = sideInset + loupeR + 20f, loupeCy = topInset + loupeR + 20f;
        boolean overLoupe = Math.hypot(fx - loupeCx, up - loupeCy) < loupeR + 16f;
        boolean overTop = up < topInset + 16f;
        float y = (overLoupe || overTop) ? fy + CURSOR_OFFSET : up;
        return Math.max(topInset + 16f, Math.min(y, viewH - 16f));
    }

    /**
     * @param src        源帧 Bitmap
     * @param srcLeft    src 左边缘对应的屏幕 X（2D 全屏缓存为 0；3D 局部帧为 patch 左边）
     * @param srcTop     src 上边缘对应的屏幕 Y
     * @param fx,fy      指尖屏幕坐标（绘制指尖圆圈用）
     * @param cursorY    选取十字的屏幕 Y（即实际选取点，X 与指尖相同；
     *                   放大镜内容与候选高亮均以它为中心）
     * @param scale      放大倍率
     * @param radius     放大镜半径（像素）
     * @param snapPx     吸附阈值，用于绘制阈值圈
     * @param cand       候选屏幕坐标 [x0,y0,x1,y1,...]
     * @param candType   每个候选的 PickFeature 类型
     * @param bestIdx    最佳候选下标，-1 表示无
     * @param topInset   顶部工具条高度（放大镜从其下方开始摆放，避免盖住按钮）
     */
    static void draw(Canvas c, int W, int H, Bitmap src, int srcLeft, int srcTop,
                     float fx, float fy, float cursorY, float scale, float radius,
                     float snapPx, float[] cand, int[] candType, int bestIdx, float topInset) {
        if (radius <= 0f || W <= 0 || H <= 0) return;
        if (topInset < 0f) topInset = 0f;

        // ---- 放大镜固定在左上角，自动避让顶部工具条与左侧工具条 ----
        float cx = sideInset + radius + 20f;
        float cy = topInset + radius + 20f;
        if (cy + radius > H) cy = Math.max(radius + 8f, H - radius - 8f);
        Path circle = new Path();
        circle.addCircle(cx, cy, radius, Path.Direction.CW);

        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setStyle(Paint.Style.FILL);
        bg.setColor(0xFF101418);
        c.drawCircle(cx, cy, radius, bg);

        c.save();
        c.clipPath(circle);

        if (src != null && !src.isRecycled()) {
            BitmapShader sh = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            Matrix m = new Matrix();
            // bmp 像素坐标 -> 屏幕坐标 -> 以选取点（十字）为锚放大 -> 锚平移到放大镜圆心
            m.setTranslate(-srcLeft, -srcTop);
            m.postScale(scale, scale, fx, cursorY);
            m.postTranslate(cx - fx, cy - cursorY);
            sh.setLocalMatrix(m);
            Paint img = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            img.setShader(sh);
            c.drawCircle(cx, cy, radius, img);
        }

        // 吸附阈值圈（放大后的范围）
        Paint dash = new Paint(Paint.ANTI_ALIAS_FLAG);
        dash.setStyle(Paint.Style.STROKE);
        dash.setColor(0x88FFFFFF);
        dash.setStrokeWidth(1.5f);
        dash.setPathEffect(new DashPathEffect(new float[]{6f, 6f}, 0f));
        c.drawCircle(cx, cy, Math.min(snapPx * scale, radius - 3f), dash);

        // 候选高亮（放大镜内）
        if (cand != null) {
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE);
            float lim = (radius - 4f) * (radius - 4f);
            for (int i = 0; i < cand.length / 2; i++) {
                float px = cx + (cand[i * 2] - fx) * scale;
                float py = cy + (cand[i * 2 + 1] - cursorY) * scale;
                float dx = px - cx, dy = py - cy;
                if (dx * dx + dy * dy > lim) continue;
                int type = (candType != null && i < candType.length) ? candType[i] : 0;
                int color = (type >= 0 && type < PickFeature.TYPE_COLOR.length)
                        ? PickFeature.TYPE_COLOR[type] : 0xFFFFFFFF;
                if (i == bestIdx) {
                    ring.setColor(color);
                    ring.setStrokeWidth(3f);
                    c.drawCircle(px, py, 11f, ring);
                    dot.setColor(0xFFFFFFFF);
                    c.drawCircle(px, py, 3f, dot);
                } else {
                    dot.setColor(color);
                    c.drawCircle(px, py, 4f, dot);
                    ring.setColor(0x99000000);
                    ring.setStrokeWidth(1f);
                    c.drawCircle(px, py, 5f, ring);
                }
            }
        }

        // 放大镜中心十字：对准指尖对应的放大内容中心
        Paint crossDark = new Paint(Paint.ANTI_ALIAS_FLAG);
        crossDark.setColor(0xCC000000);
        crossDark.setStrokeWidth(4f);
        Paint cross = new Paint(Paint.ANTI_ALIAS_FLAG);
        cross.setColor(0xFFFFFFFF);
        cross.setStrokeWidth(1.6f);
        float arm = 13f;
        c.drawLine(cx - arm, cy, cx + arm, cy, crossDark);
        c.drawLine(cx, cy - arm, cx, cy + arm, crossDark);
        c.drawLine(cx - arm, cy, cx + arm, cy, cross);
        c.drawLine(cx, cy - arm, cx, cy + arm, cross);
        c.restore();

        // 外圈阴影与边框
        Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        shadow.setStyle(Paint.Style.STROKE);
        shadow.setStrokeWidth(8f);
        shadow.setColor(0x66000000);
        c.drawCircle(cx, cy, radius + 2f, shadow);
        Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2.5f);
        border.setColor(0xFFECEFF1);
        c.drawCircle(cx, cy, radius, border);

        // 最佳特征类型标签（紧贴放大镜下缘；顶部空间不足时移到放大镜上方）
        if (bestIdx >= 0 && candType != null && bestIdx < candType.length) {
            int type = candType[bestIdx];
            String label = (type >= 0 && type < PickFeature.TYPE_NAME.length)
                    ? PickFeature.TYPE_NAME[type] + " · 松手锁定" : "特征 · 松手锁定";
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(0xFFFFE082);
            tp.setTextSize(24f);
            tp.setTextAlign(Paint.Align.CENTER);
            Paint lb = new Paint(Paint.ANTI_ALIAS_FLAG);
            lb.setColor(0xDD161616);
            lb.setStyle(Paint.Style.FILL);
            float tw = tp.measureText(label) + 28f;
            float lx = Math.max(tw / 2f + 4f, Math.min(cx, W - tw / 2f - 4f));
            float ly = cy + radius + 34f;
            if (ly > H - 12f) ly = cy - radius - 18f;
            c.drawRoundRect(lx - tw / 2f, ly - 28f, lx + tw / 2f, ly + 8f, 8f, 8f, lb);
            c.drawText(label, lx, ly, tp);
        }

        drawPickCursor(c, W, H, fx, fy, cursorY, cand, candType, bestIdx);
    }

    /**
     * 主画布上的选取十字：画在 cursorY 处（实际选取点，指尖上方约 120px），手指完全遮挡不到。
     * 吸附到特征时，在特征真实屏幕位置画特征色圆环，并用虚线连到十字；
     * 指尖位置用细圆圈标出，方便确认十字与手指的对应关系。
     */
    private static void drawPickCursor(Canvas c, int W, int H, float fx, float fy,
                                       float cursorY, float[] cand, int[] candType,
                                       int bestIdx) {
        float ux = fx, uy = cursorY;

        // 指尖细圆圈：标记手指中心
        Paint tip = new Paint(Paint.ANTI_ALIAS_FLAG);
        tip.setStyle(Paint.Style.STROKE);
        tip.setStrokeWidth(1.5f);
        tip.setColor(0x8CFFFFFF);
        c.drawCircle(fx, fy, 11f, tip);

        // 十字与指尖的关联竖线（细、半透明）
        Paint link = new Paint(Paint.ANTI_ALIAS_FLAG);
        link.setStyle(Paint.Style.STROKE);
        link.setStrokeWidth(1f);
        link.setColor(0x55FFFFFF);
        c.drawLine(ux, uy + 16f, fx, fy - 13f, link);

        // 选取十字：深色描边 + 白色主线，比放大镜内的十字稍大
        Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        halo.setStyle(Paint.Style.STROKE);
        halo.setStrokeWidth(5f);
        halo.setColor(0xB3000000);
        Paint cur = new Paint(Paint.ANTI_ALIAS_FLAG);
        cur.setStyle(Paint.Style.STROKE);
        cur.setStrokeWidth(2f);
        cur.setColor(0xFFFFFFFF);
        float a = 18f;
        c.drawLine(ux - a, uy, ux + a, uy, halo);
        c.drawLine(ux, uy - a, ux, uy + a, halo);
        c.drawLine(ux - a, uy, ux + a, uy, cur);
        c.drawLine(ux, uy - a, ux, uy + a, cur);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(0xFFFFFFFF);
        c.drawCircle(ux, uy, 2.5f, dot);

        // 吸附高亮：最佳特征的真实屏幕位置（特征色圆环 + 虚线连到十字）
        if (bestIdx >= 0 && cand != null && bestIdx * 2 + 1 < cand.length) {
            int type = (candType != null && bestIdx < candType.length) ? candType[bestIdx] : 0;
            int color = (type >= 0 && type < PickFeature.TYPE_COLOR.length)
                    ? PickFeature.TYPE_COLOR[type] : 0xFF40C4FF;
            float sx2 = cand[bestIdx * 2], sy2 = cand[bestIdx * 2 + 1];
            Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
            guide.setStyle(Paint.Style.STROKE);
            guide.setStrokeWidth(1.2f);
            guide.setColor(0xAAFFFFFF);
            guide.setPathEffect(new DashPathEffect(new float[]{5f, 5f}, 0f));
            c.drawLine(ux, uy, sx2, sy2, guide);
            Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(3f);
            ring.setColor(color);
            c.drawCircle(sx2, sy2, 12f, ring);
            dot.setColor(color);
            c.drawCircle(sx2, sy2, 3.5f, dot);
        }
    }
}
