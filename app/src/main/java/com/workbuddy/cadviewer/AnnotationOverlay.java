package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 批注叠加层：仅在批注模式拦截触摸；绘制时把图纸坐标按宿主视图矩阵映射到屏幕。
 * 支持自由画线、箭头、云线、文字与橡皮；可整体导出到快照 Bitmap。
 */
public final class AnnotationOverlay extends View {

    public interface TextRequest {
        /** 在屏幕点 (sx,sy) 请求输入一段文字批注。 */
        void onTextRequested(float sx, float sy);
        /** 批注列表变化（新增/删除/清空），宿主据此持久化。 */
        void onChanged();
    }

    /** v1.8.0：引线画完后请求输入说明文字，pts 已是图纸坐标。 */
    public interface LeaderRequest {
        void onLeaderRequested(float[] drawingPts);
    }

    private final Cad2DView host;
    private final List<Annotation> items = new ArrayList<>();
    private final ArrayList<Float> stroke = new ArrayList<>();   // 当前手势的屏幕点
    private int mode = Annotation.FREE;
    private boolean enabled = false;
    private int color = 0xFFFF5252;
    private TextRequest request;
    private LeaderRequest leaderRequest;

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tmpPath = new Path();

    public AnnotationOverlay(Context c, Cad2DView host) {
        super(c);
        this.host = host;
        setWillNotDraw(false);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        textPaint.setStyle(Paint.Style.FILL);
        textPaint.setTextSize(30f);
        bgPaint.setStyle(Paint.Style.FILL);
        bgPaint.setColor(0xCC212121);
    }

    public void setTextRequest(TextRequest r) { request = r; }
    public void setLeaderRequest(LeaderRequest r) { leaderRequest = r; }
    public void setMode(int m) { mode = m; stroke.clear(); invalidate(); }
    public int getMode() { return mode; }
    public void setColor(int c) { color = c; }
    public int getColor() { return color; }

    public void setEnabled(boolean on) {
        enabled = on;
        stroke.clear();
        invalidate();
    }

    public boolean isEnabled() { return enabled; }
    public int size() { return items.size(); }

    /** 只读访问全部批注（清单对话框用）。 */
    public List<Annotation> items() { return items; }

    /** 删除指定下标的批注（清单对话框用）。 */
    public void removeAt(int index) {
        if (index < 0 || index >= items.size()) return;
        items.remove(index);
        invalidate();
        notifyChanged();
    }

    /** 文字批注：由 Activity 在输入框回调后写入（坐标为屏幕点，内部转图纸坐标）。 */
    public void addText(float sx, float sy, String text) {
        if (text == null || text.trim().isEmpty()) return;
        float[] p = host.screenToDrawing(sx, sy);
        Annotation a = new Annotation();
        a.type = Annotation.TEXT;
        a.color = color;
        a.text = text.trim();
        a.pts = new float[]{p[0], p[1]};
        items.add(a);
        invalidate();
        notifyChanged();
    }

    /** v1.8.0：引线标注——画完折线后输入文字，由 Activity 回调写入（图纸坐标）。 */
    public void addLeader(float[] drawingPts, String text) {
        if (drawingPts == null || drawingPts.length < 4) return;
        Annotation a = new Annotation();
        a.type = Annotation.LEADER;
        a.color = color;
        a.width = 3f;
        a.text = text == null ? "" : text.trim();
        a.pts = drawingPts.clone();
        items.add(a);
        invalidate();
        notifyChanged();
    }

    public void undo() {
        if (!items.isEmpty()) {
            items.remove(items.size() - 1);
            invalidate();
            notifyChanged();
        }
    }

    public void clear() {
        items.clear();
        stroke.clear();
        invalidate();
        notifyChanged();
    }

    public String toJson() {
        JSONArray arr = new JSONArray();
        for (Annotation a : items) arr.put(a.toJson());
        return arr.toString();
    }

    public void loadJson(String json) {
        items.clear();
        try {
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) items.add(Annotation.fromJson(o));
            }
        } catch (Exception ignored) { }
        invalidate();
    }

    private void notifyChanged() {
        if (request != null) request.onChanged();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        // 平移模式下完全放行，让事件落到下层 Cad2DView（单指平移 / 双指缩放 / 旋转）
        if (!enabled || mode == Annotation.PAN) return false;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (mode == Annotation.ERASER) {
                    eraseAt(x, y);
                    return true;
                }
                if (mode == Annotation.TEXT) {
                    if (request != null) request.onTextRequested(x, y);
                    return true;
                }
                stroke.clear();
                stroke.add(x); stroke.add(y);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == Annotation.ERASER) { eraseAt(x, y); return true; }
                if (stroke.size() >= 2) {
                    float lx = stroke.get(stroke.size() - 2), ly = stroke.get(stroke.size() - 1);
                    if (Math.hypot(x - lx, y - ly) > 3f) {
                        stroke.add(x); stroke.add(y);
                        invalidate();
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                finishStroke();
                return true;
            case MotionEvent.ACTION_CANCEL:
                stroke.clear();
                invalidate();
                return true;
        }
        return false;
    }

    private void finishStroke() {
        int n = stroke.size() / 2;
        if (n == 0) return;
        if (n == 1 && mode != Annotation.FREE) {
            // 箭头/云线至少要两个点；单点退化为小圆点标记
            stroke.add(stroke.get(0) + 1f);
            stroke.add(stroke.get(1));
            n = 2;
        }
        float[] pts = new float[n * 2];
        for (int i = 0; i < n; i++) {
            float[] p = host.screenToDrawing(stroke.get(i * 2), stroke.get(i * 2 + 1));
            pts[i * 2] = p[0]; pts[i * 2 + 1] = p[1];
        }
        // 引线：折线画完先请求文字，拿到文字才落到批注列表
        if (mode == Annotation.LEADER) {
            stroke.clear();
            invalidate();
            if (leaderRequest != null) leaderRequest.onLeaderRequested(pts);
            return;
        }
        Annotation a = new Annotation();
        a.type = mode;
        a.color = color;
        a.width = 3f;
        a.pts = pts;
        items.add(a);
        stroke.clear();
        invalidate();
        notifyChanged();
    }

    /** 橡皮：删除所有顶点/文字离触点 28px 内的批注。 */
    private void eraseAt(float sx, float sy) {
        Matrix m = host.getViewMatrixCopy();
        boolean changed = false;
        for (int i = items.size() - 1; i >= 0; i--) {
            Annotation a = items.get(i);
            float[] s = a.pts.clone();
            m.mapPoints(s);
            for (int k = 0; k < s.length / 2; k++) {
                if (Math.hypot(s[k * 2] - sx, s[k * 2 + 1] - sy) < 28f) {
                    items.remove(i);
                    changed = true;
                    break;
                }
            }
        }
        if (changed) { invalidate(); notifyChanged(); }
    }

    /** 供导出快照调用：把批注画到指定 Canvas（与 onDraw 完全相同）。 */
    public void drawTo(Canvas canvas) { renderAll(canvas); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!enabled && items.isEmpty()) return;
        renderAll(canvas);
    }

    private void renderAll(Canvas canvas) {
        Matrix m = host.getViewMatrixCopy();
        for (Annotation a : items) drawOne(canvas, a, m);
        // 正在画的手势（屏幕坐标，直接绘制）
        if (stroke.size() >= 4) {
            strokePaint.setColor(color);
            strokePaint.setStrokeWidth(3f);
            tmpPath.reset();
            tmpPath.moveTo(stroke.get(0), stroke.get(1));
            for (int i = 1; i < stroke.size() / 2; i++)
                tmpPath.lineTo(stroke.get(i * 2), stroke.get(i * 2 + 1));
            canvas.drawPath(tmpPath, strokePaint);
        }
    }

    private void drawOne(Canvas canvas, Annotation a, Matrix m) {
        float[] s = a.pts.clone();
        if (s.length < 2) return;
        m.mapPoints(s);
        strokePaint.setColor(a.color);
        strokePaint.setStrokeWidth(a.width);
        int n = s.length / 2;
        switch (a.type) {
            case Annotation.TEXT: {
                if (a.text.isEmpty()) return;
                textPaint.setColor(a.color);
                float tw = textPaint.measureText(a.text);
                canvas.drawRoundRect(s[0] - 6f, s[1] - 32f, s[0] + tw + 10f, s[1] + 8f,
                        6f, 6f, bgPaint);
                canvas.drawText(a.text, s[0] + 2f, s[1], textPaint);
                break;
            }
            case Annotation.ARROW: {
                float ax = s[0], ay = s[1];
                float bx = s[(n - 1) * 2], by = s[(n - 1) * 2 + 1];
                canvas.drawLine(ax, ay, bx, by, strokePaint);
                double ang = Math.atan2(by - ay, bx - ax);
                float len = 16f;
                canvas.drawLine(bx, by,
                        (float) (bx - len * Math.cos(ang - 0.45)),
                        (float) (by - len * Math.sin(ang - 0.45)), strokePaint);
                canvas.drawLine(bx, by,
                        (float) (bx - len * Math.cos(ang + 0.45)),
                        (float) (by - len * Math.sin(ang + 0.45)), strokePaint);
                break;
            }
            case Annotation.LEADER: {
                // 起点画箭头（指向被标注处），沿折线到末端，末端加肩线与文字框
                float ax = s[0], ay = s[1];
                float nx = s.length >= 4 ? s[2] : s[0] + 1f;
                float ny = s.length >= 4 ? s[3] : s[1];
                double ang = Math.atan2(ay - ny, ax - nx);
                float len = 16f;
                canvas.drawLine(ax, ay,
                        (float) (ax - len * Math.cos(ang - 0.45)),
                        (float) (ay - len * Math.sin(ang - 0.45)), strokePaint);
                canvas.drawLine(ax, ay,
                        (float) (ax - len * Math.cos(ang + 0.45)),
                        (float) (ay - len * Math.sin(ang + 0.45)), strokePaint);
                tmpPath.reset();
                tmpPath.moveTo(s[0], s[1]);
                for (int i = 1; i < n; i++) tmpPath.lineTo(s[i * 2], s[i * 2 + 1]);
                canvas.drawPath(tmpPath, strokePaint);
                float ex = s[(n - 1) * 2], ey = s[(n - 1) * 2 + 1];
                canvas.drawLine(ex, ey, ex + 30f, ey, strokePaint);
                if (!a.text.isEmpty()) {
                    textPaint.setColor(a.color);
                    float tw = textPaint.measureText(a.text);
                    canvas.drawRoundRect(ex + 24f, ey - 32f,
                            ex + 34f + tw, ey + 8f, 6f, 6f, bgPaint);
                    canvas.drawText(a.text, ex + 30f, ey, textPaint);
                }
                break;
            }
            case Annotation.CLOUD: {
                // 沿路径均匀画小圆弧，形成云线效果
                float r = 8f;
                for (int i = 1; i < n; i++) {
                    float x0 = s[(i - 1) * 2], y0 = s[(i - 1) * 2 + 1];
                    float x1 = s[i * 2], y1 = s[i * 2 + 1];
                    double dist = Math.hypot(x1 - x0, y1 - y0);
                    int steps = Math.max(1, (int) (dist / (r * 1.6)));
                    for (int k = 0; k < steps; k++) {
                        float t = (k + 0.5f) / steps;
                        float cx = x0 + (x1 - x0) * t, cy = y0 + (y1 - y0) * t;
                        RectF rc = new RectF(cx - r, cy - r, cx + r, cy + r);
                        canvas.drawArc(rc, 0f, 180f, false, strokePaint);
                    }
                }
                break;
            }
            case Annotation.FREE:
            default: {
                tmpPath.reset();
                tmpPath.moveTo(s[0], s[1]);
                for (int i = 1; i < n; i++) tmpPath.lineTo(s[i * 2], s[i * 2 + 1]);
                canvas.drawPath(tmpPath, strokePaint);
                break;
            }
        }
    }
}
