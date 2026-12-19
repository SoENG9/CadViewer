package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;

/**
 * 放大镜叠加层：覆盖在 2D/3D 视图之上，不拦截触摸事件。
 *
 * 源帧由宿主提供（2D 为整屏缓存 Bitmap，3D 为指尖附近的 glReadPixels 局部帧），
 * 帧对象可被复用，宿主每次更新像素后调用 setFrame + invalidate 即可。
 */
public final class MagnifierOverlay extends View {

    private Bitmap src;
    private int srcLeft, srcTop;
    private float fx, fy;
    /** 选取十字的屏幕 Y（实际选取点）；fx/fy 为指尖位置，用于绘制指尖圆圈。 */
    private float cursorY;
    private float[] cand = new float[0];
    private int[] candType = new int[0];
    private int bestIdx = -1;
    private boolean active = false;
    private PickConfig cfg = new PickConfig();
    /** 顶部工具条高度：放大镜固定左上角时从工具条下方开始摆放。 */
    private float topInset = 0f;

    public MagnifierOverlay(Context c) {
        super(c);
        setWillNotDraw(false);
    }

    public void setConfig(PickConfig config) { this.cfg = config; }

    /** 设置顶部工具条高度（px），放大镜与提示标签都从其下方开始布局。 */
    public void setTopInset(float px) {
        float v = px < 0f ? 0f : px;
        if (v != topInset) {
            topInset = v;
            if (active) invalidate();
        }
    }

    /** 当前记录的顶部工具条高度，供宿主计算选取十字位置（拾取坐标 = 十字位置）。 */
    public float getTopInset() { return topInset; }

    /** 设置左侧竖排工具条宽度（px）：放大镜与选取十字从其右侧开始摆放。 */
    public void setSideInset(float px) {
        MagnifierRenderer.sideInset = px < 0f ? 0f : px;
        if (active) invalidate();
    }

    public void setFrame(Bitmap b, int left, int top) {
        this.src = b;
        this.srcLeft = left;
        this.srcTop = top;
        invalidate();
    }

    /** 帧内容已就地更新（复用同一 Bitmap）时仅需触发重绘。 */
    public void refreshFrame() { invalidate(); }

    /**
     * res 为 null 时只更新位置、保留上一次候选（拖动中保持实时跟随）。
     * fx/fy 为指尖屏幕坐标，cursorY 为选取十字的 Y（实际选取点，由
     * MagnifierRenderer.cursorY 计算，2D/3D 拾取与放大镜共用同一坐标）。
     */
    public void update(float fx, float fy, float cursorY, PickFeature.Result res) {
        this.fx = fx;
        this.fy = fy;
        this.cursorY = cursorY;
        if (res != null) {
            PickFeature[] arr = res.candidates;
            cand = new float[arr.length * 2];
            candType = new int[arr.length];
            for (int i = 0; i < arr.length; i++) {
                cand[i * 2] = arr[i].sx;
                cand[i * 2 + 1] = arr[i].sy;
                candType[i] = arr[i].type;
            }
            bestIdx = (res.best != null && arr.length > 0) ? 0 : -1;
        }
        invalidate();
    }

    public void show() {
        active = true;
        invalidate();
    }

    public void hide() {
        active = false;
        cand = new float[0];
        candType = new int[0];
        bestIdx = -1;
        invalidate();
    }

    public boolean isActive() { return active; }

    @Override public boolean onTouchEvent(MotionEvent e) { return false; }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!active) return;
        MagnifierRenderer.draw(canvas, getWidth(), getHeight(),
                src, srcLeft, srcTop, fx, fy, cursorY,
                cfg.magnify, cfg.loupeRadius, cfg.snapPx,
                cand, candType, bestIdx, topInset);
    }
}
