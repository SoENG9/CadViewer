package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;

/**
 * v1.10.0：框选层——盖在图纸上拖一个矩形，抬手回调屏幕坐标区域用于局部截图。
 * 纯 Canvas 绘制（半透明遮罩 + 琥珀选框 + 尺寸提示），不依赖资源文件。
 */
public final class CropOverlay extends View {

    public interface Callback {
        /** 选框确定（视图坐标，已按本层原点）。 */
        void onCropped(Rect rect);
        /** 手指没拖出有效区域 / 按下返回键。 */
        void onCancelled();
    }

    private static final int MIN_DP = 24;

    private final Paint maskPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    private float downX, downY, curX, curY;
    private boolean dragging;
    private Callback callback;

    public CropOverlay(Context c) {
        super(c);
        density = getResources().getDisplayMetrics().density;
        maskPaint.setColor(0x99000000);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(dp(1.5f));
        borderPaint.setColor(0xFFFFC107);
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(dp(3f));
        cornerPaint.setColor(0xFFFFE082);
        tagBg.setColor(0xCC1A2129);
        tagText.setColor(0xFFFFE082);
        tagText.setTextSize(dp(12f));
        tagText.setAntiAlias(true);
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    }

    private float dp(float v) { return v * density; }

    public void setCallback(Callback cb) { callback = cb; }

    public void reset() {
        dragging = false;
        downX = downY = curX = curY = 0f;
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = curX = e.getX();
                downY = curY = e.getY();
                dragging = true;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                curX = e.getX();
                curY = e.getY();
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (!dragging) return false;
                dragging = false;
                curX = e.getX();
                curY = e.getY();
                Rect r = currentRect();
                invalidate();
                if (r.width() < dp(MIN_DP) || r.height() < dp(MIN_DP)) {
                    if (callback != null) callback.onCancelled();
                } else if (callback != null) {
                    callback.onCropped(r);
                }
                return true;
            }
            default:
                return super.onTouchEvent(e);
        }
    }

    private Rect currentRect() {
        return new Rect(Math.round(Math.min(downX, curX)), Math.round(Math.min(downY, curY)),
                Math.round(Math.max(downX, curX)), Math.round(Math.max(downY, curY)));
    }

    @Override protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (!dragging && downX == 0f && downY == 0f) {
            // 还没开始拖：只压一层淡遮罩 + 顶部提示
            cv.drawColor(0x66000000);
            drawHint(cv, w, h);
            return;
        }
        Rect r = currentRect();
        // 四块遮罩围出选框（不用 PorterDuff，兼容性最好）
        cv.drawRect(0, 0, w, r.top, maskPaint);
        cv.drawRect(0, r.bottom, w, h, maskPaint);
        cv.drawRect(0, r.top, r.left, r.bottom, maskPaint);
        cv.drawRect(r.right, r.top, w, r.bottom, maskPaint);

        cv.drawRect(r, borderPaint);
        float cl = dp(18f);
        // 四角加粗，像取景框
        cv.drawLine(r.left, r.top, r.left + cl, r.top, cornerPaint);
        cv.drawLine(r.left, r.top, r.left, r.top + cl, cornerPaint);
        cv.drawLine(r.right, r.top, r.right - cl, r.top, cornerPaint);
        cv.drawLine(r.right, r.top, r.right, r.top + cl, cornerPaint);
        cv.drawLine(r.left, r.bottom, r.left + cl, r.bottom, cornerPaint);
        cv.drawLine(r.left, r.bottom, r.left, r.bottom - cl, cornerPaint);
        cv.drawLine(r.right, r.bottom, r.right - cl, r.bottom, cornerPaint);
        cv.drawLine(r.right, r.bottom, r.right, r.bottom - cl, cornerPaint);

        String tag = r.width() + " × " + r.height() + " px · 抬手导出";
        float tw = tagText.measureText(tag);
        float pad = dp(6f);
        float ty = r.top - dp(12f);
        boolean below = ty - dp(16f) < 0;
        float bgTop = below ? r.top + dp(6f) : ty - dp(15f);
        cv.drawRoundRect(r.left, bgTop, r.left + tw + pad * 2, bgTop + dp(21f), dp(6f),
                dp(6f), tagBg);
        cv.drawText(tag, r.left + pad, bgTop + dp(15f), tagText);

        drawCancelHint(cv, w, h);
    }

    private void drawHint(Canvas cv, int w, int h) {
        String hint = "拖动框选要导出的区域";
        float tw = tagText.measureText(hint);
        float pad = dp(8f);
        float left = (w - tw) / 2f - pad;
        float top = h * 0.08f;
        cv.drawRoundRect(left, top, left + tw + pad * 2, top + dp(26f), dp(8f), dp(8f), tagBg);
        cv.drawText(hint, left + pad, top + dp(18f), tagText);
        drawCancelHint(cv, w, h);
    }

    /** 右下角「取消」提示：未拖出有效矩形时抬手即取消。 */
    private void drawCancelHint(Canvas cv, int w, int h) {
        String s = "轻点空白取消";
        float tw = tagText.measureText(s);
        float pad = dp(6f);
        float right = w - dp(12f);
        float bottom = h - dp(12f);
        cv.drawRoundRect(right - tw - pad * 2, bottom - dp(22f), right, bottom,
                dp(6f), dp(6f), tagBg);
        cv.drawText(s, right - tw - pad, bottom - dp(7f), tagText);
    }

    /** 供 Activity 判断是否处于框选态。 */
    public boolean isActive() { return getVisibility() == View.VISIBLE; }
}
