package com.workbuddy.cadviewer;

import android.view.MotionEvent;
import android.view.View;

/**
 * 长按拾取状态机。
 *
 * 解决「手指面积远大于图纸顶点/交点」的问题：普通短按/拖动仍走原有的平移、缩放、旋转，
 * 只有按住超过 300ms 才进入拾取模式，此时放大镜出现、候选实时高亮，松手锁定最佳特征。
 *
 * 与宿主 View 的协作约定：
 *  - onTouchEvent 返回 true 表示本次事件已被拾取流程消费，宿主不再处理；
 *  - 返回 false 时宿主按原逻辑处理（长按未触发前的 DOWN/MOVE/UP）；
 *  - 长按触发的瞬间回调 onGestureReset()，宿主据此重置平移/旋转的基准点，避免残余位移。
 */
public final class PickTouchController {

    public interface Listener {
        void onPickStart(float x, float y);
        void onPickMove(float x, float y);
        void onPickEnd(float x, float y);
        void onPickCancel();
        void onGestureReset();
    }

    /** 长按判定期间允许的最大手指抖动（像素）。 */
    private static final float SLOP = 12f;

    private final View host;
    private final Listener listener;
    private final PickConfig cfg;
    private boolean enabled = false;
    private boolean pressed = false;
    private boolean picking = false;
    private float downX, downY, curX, curY;

    private final Runnable longPress = new Runnable() {
        @Override public void run() {
            if (!pressed || !enabled || picking) return;
            picking = true;
            listener.onGestureReset();
            listener.onPickStart(curX, curY);
        }
    };

    public PickTouchController(View host, Listener listener, PickConfig cfg) {
        this.host = host;
        this.listener = listener;
        this.cfg = cfg;
    }

    /** 仅测量模式下启用；关闭时若正在拾取则立即取消。 */
    public void setEnabled(boolean on) {
        if (!on) cancelAll();
        enabled = on;
    }

    public boolean isPicking() { return picking; }

    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        float x = e.getX(0), y = e.getY(0);

        if (picking) {
            curX = x; curY = y;
            switch (action) {
                case MotionEvent.ACTION_MOVE:
                    listener.onPickMove(x, y);
                    return true;
                case MotionEvent.ACTION_UP:
                    listener.onPickEnd(curX, curY);
                    reset();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_POINTER_DOWN:  // 拾取期间不允许再插入多指手势
                    listener.onPickCancel();
                    reset();
                    return true;
                default:
                    return true;
            }
        }

        if (!enabled) return false;

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                downX = curX = x;
                downY = curY = y;
                host.removeCallbacks(longPress);
                host.postDelayed(longPress, cfg.longPressMs);
                return false;                       // 同时交给宿主做手势起点
            case MotionEvent.ACTION_MOVE:
                curX = x; curY = y;
                if (pressed && Math.hypot(x - downX, y - downY) > SLOP) cancelTimer();
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                cancelTimer();                      // 短按或多指：不进入拾取
                return false;
        }
        return false;
    }

    /** View 从窗口移除时调用，避免残留回调。 */
    public void onDetach() {
        host.removeCallbacks(longPress);
        reset();
    }

    private void cancelTimer() {
        pressed = false;
        host.removeCallbacks(longPress);
    }

    private void cancelAll() {
        if (picking) listener.onPickCancel();
        cancelTimer();
        reset();
    }

    private void reset() {
        pressed = false;
        picking = false;
        host.removeCallbacks(longPress);
    }
}
