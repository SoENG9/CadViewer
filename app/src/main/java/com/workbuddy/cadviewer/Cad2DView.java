package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 2D 图纸视图：单指平移、双指缩放、双击复位；
 * 测量模式提供两条取点路径：轻点直接反投影取点（快速测距，不吸附）；
 * 长按 300ms 走「放大镜 + 智能吸附 + 遮挡剔除」精确锁定特征。
 *
 * 图纸绘制到离屏缓存，放大镜直接以该缓存为源帧做局部放大，拖动时无需重绘整张图；
 * 候选特征索引在 setResult 时后台预处理，保证拾取响应在帧预算内。
 */
public class Cad2DView extends View {

    private DxfParser.Result result;
    // v1.8.0：图纸对比叠加（差异图元）与统计高亮
    private DrawingDiff.Result diffResult;
    private boolean diffShowAdd = true, diffShowDel = true, diffShowMod = true;
    private int[] statHighlight = null;
    private final Paint diffPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint statPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix viewMatrix = new Matrix();
    private final Matrix drawMatrix = new Matrix();
    /** v1.11.0：视口反变换（屏幕 → 图纸），用于分块查询。 */
    private final Matrix invMatrix = new Matrix();
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tmpPath = new Path();
    private final float[] tmpPts = new float[2];
    private final float[] matVals = new float[9];
    private final RectF boundsRect = new RectF();

    private float lastX, lastY;
    private float downX, downY;
    private float startDist = 0, startScale = 1;
    private boolean isMultiTouch = false;
    /** 本次手势是否出现过双指：用于区分「轻点」与「双指缩放后的抬手」。 */
    private boolean gestureHadMultiTouch = false;
    /** 双击的第二下已在 onDoubleTap 记点，抬手不再重复记，避免与轻点取点冲突。 */
    private boolean suppressTap = false;
    private final GestureDetector gestureDetector;

    // ---------- 离屏缓存（放大镜源帧） ----------
    private Bitmap cacheBmp;
    private Canvas cacheCanvas;
    private boolean cacheDirty = true;

    // ---------- 交互期快速变换 ----------
    // 手势进行中不重绘矢量图元，只把上一帧缓存按 viewMatrix 相对基准的差值做位图变换；
    // 手势结束（或累计位移/缩放过大）后再精确重绘一次，兼顾流畅度与清晰度。
    private final Matrix baseMatrix = new Matrix();   // 生成 cacheBmp 时的 viewMatrix
    private final Matrix deltaMatrix = new Matrix();
    private final float[] baseVals = new float[9];
    private final float[] viewVals = new float[9];
    private final float[] deltaVals = new float[9];
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private boolean baseValid = false;
    private boolean interacting = false;
    private float baseScale = 1f;
    private float panAccumX = 0f, panAccumY = 0f;
    private static final float REBUILD_PAN_PX = 240f;
    private static final float REBUILD_SCALE_HI = 2.2f;
    private static final float REBUILD_SCALE_LO = 0.45f;

    // ---------- 绘制复用缓冲（避免每帧大数组分配触发 GC） ----------
    private float[] mapBuf = new float[0];

    // ---------- 位图页模式（PDF 页 / 扫描图片） ----------
    // 复用同一套手势、离屏缓存与测量叠加层：图纸坐标即页面像素坐标。
    private volatile Bitmap pageBmp;
    /** 离屏渲染尺寸（>0 时 drawScene 用它做视口裁剪，而不是视图自身尺寸）。 */
    private int renderW = -1, renderH = -1;
    /** 打印 / 批量导出：不画测量、尺寸、搜索高亮，输出干净的图纸。 */
    private boolean printing = false;

    // ---------- 显示设置 / 图层 / 搜索 / 批注 ----------
    private DrawSettings display = new DrawSettings();
    /** 被隐藏的图层名；矢量图元绘制时按 en.layer 过滤。 */
    private final Set<String> hiddenLayers = new HashSet<>();
    /** 搜索命中位置（图纸坐标），绘制高亮圈。 */
    private final List<float[]> searchHits = new ArrayList<>();
    private AnnotationOverlay annotationOverlay;
    /** 双指旋转：上一帧两指连线角度（度）。 */
    private float lastTouchAngle = 0f;
    private boolean rotateArmed = false;
    /** 双指旋转开关：默认关闭（两指捏合缩放时手容易带出旋转，图纸歪了不好摆回）。 */
    private boolean rotationEnabled = false;

    /** 是否允许双指旋转图纸（默认关）。 */
    public boolean isRotationEnabled() { return rotationEnabled; }

    /** 打开 / 关闭双指旋转。关闭不会自动摆正已旋转的视图，可用「复位」。 */
    public void setRotationEnabled(boolean on) { rotationEnabled = on; }

    // ---------- 测量 ----------
    /**
     * 测量结果分两路回调：main 为主数值（顶栏右侧强调显示），
     * detail 为模式说明/明细（顶栏左侧辅助显示），便于二级信息左右分栏。
     */
    public interface MeasureListener { void onMeasureChanged(String main, String detail); }
    private final ArrayList<float[]> measurePts = new ArrayList<>(); // 图纸坐标

    // ---------- v1.9.0：面积模式的圆弧边界 ----------
    /** 以边界点索引 a 为起点、到 (a+1)%n 的圆弧段；无弧段时面积走原鞋带公式。 */
    private final ArrayList<Measure2D.ArcSeg> areaArcs = new ArrayList<>();
    /** 正在取一段圆弧：用户只需取 2 点（弧上点 + 终点），起点自动用当前边界末点。 */
    private boolean arcPicking = false;
    private final ArrayList<float[]> arcPts = new ArrayList<>();

    /** 清空测量点及其圆弧段，供换图 / 切模式 / 清点复用。 */
    private void clearMeasurePoints() {
        measurePts.clear();
        areaArcs.clear();
        arcPicking = false;
        arcPts.clear();
    }
    private boolean measureMode = false;
    private MeasureListener measureListener;
    private MeasureMode measureKind = MeasureMode.FREE;
    /** 图纸单位 → 实际单位换算系数；1.0 且单位为空表示按图纸原始单位显示。 */
    private double measureScale = 1.0;
    private String measureScaleUnit = "";
    private final Paint measureLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /** 正交辅助线：青色虚线。 */
    private final Paint orthoPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureTxtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureGuidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint measureVertexPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // ---------- 圆/圆弧与图元命中（半径测量、图元查询共用） ----------
    /** 单个图元的包围盒；圆/圆弧额外缓存圆心与半径，避免每次点击重算。 */
    private static final class EntBox {
        int ref;
        float minX, minY, maxX, maxY;
        boolean circle;
        float cx, cy, r;
    }
    private EntBox[] entBoxes;
    /** v1.11.0：绘制用空间分块索引，超大图纸只遍历视口内的块。 */
    private volatile EntityGrid entityGrid;
    /** 半径测量锁定的圆/圆弧。 */
    private static final class CircleHit {
        float cx, cy, r;
        boolean arc;
        double arcLen;
        float[] pts;
    }
    private CircleHit curCircle;
    /** 非测量模式下的轻点回调（图元查询用）。 */
    public interface TapListener { void onTap(float sx, float sy); }
    private TapListener tapListener;

    /** 正交 / 极轴约束：新取点相对上一点锁水平或竖直（仅轻点取点生效）。 */
    private boolean orthoSnap = false;

    // ---------- 尺寸标注固化（把测量结果钉在图纸上，随视图变换，可持久化） ----------
    public static final class DimNote {
        public float[] pts;   // 图纸坐标 [x0,y0,x1,y1,...]
        public String text;   // 固化时的结果文本
        public long time;
    }
    private final ArrayList<DimNote> dimNotes = new ArrayList<>();
    private String lastMain = "", lastDetail = "";

    // ---------- 显示单位换算（mm / cm / m / in） ----------
    private double unitFactor = 1.0;
    private String displayUnit = "";
    private final Path measurePath = new Path();

    // ---------- 智能拾取 ----------
    private PickConfig config = new PickConfig();
    private volatile PickIndex pickIndex;
    /** 防止上一张图纸的后台索引构建完成后回写，覆盖当前图纸（尤其位图页无索引）。 */
    private volatile int indexGeneration = 0;
    private MagnifierOverlay magnifier;
    private PickFeature.Result lastPick;
    /** 指尖屏幕坐标（选取十字在其上方，实际拾取点为十字位置）。 */
    private float pickFX, pickFY;
    private boolean picking = false;
    private PickTouchController pickCtl;

    public Cad2DView(Context c) { this(c, null); }
    public Cad2DView(Context c, AttributeSet a) {
        super(c, a);
        init();
        gestureDetector = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTap(MotionEvent e) {
                if (measureMode) {
                    // 双击的第二下也记一个取点：快速连续取点（<300ms）不再被
                    // 「双击清空」误清掉已取的点；清空统一走顶部「清除」按钮。
                    suppressTap = true;
                    addTapPoint(e.getX(), e.getY());
                    return true;
                }
                fitToScreen(); invalidateScene(); return true;
            }
        });
        pickCtl = new PickTouchController(this, new PickTouchController.Listener() {
            @Override public void onPickStart(float x, float y) {
                picking = true;
                lastX = x; lastY = y;          // 重置平移基准
                interacting = false;           // 拾取期间事件被控制器独占，退出位图增量路径
                if (magnifier != null) magnifier.show();
                updatePick(x, y);
            }
            @Override public void onPickMove(float x, float y) { updatePick(x, y); }
            @Override public void onPickEnd(float x, float y) { commitPick(x, y); }
            @Override public void onPickCancel() { endPick(); }
            @Override public void onGestureReset() {
                startDist = 0; isMultiTouch = false;
            }
        }, config);
    }

    private void init() {
        setBackgroundColor(0xFF121212);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
        textPaint.setStyle(Paint.Style.FILL);
        measureLinePaint.setStyle(Paint.Style.STROKE);
        measureLinePaint.setColor(0xFFFFB300);
        measureLinePaint.setStrokeWidth(3f);
        measureDotPaint.setStyle(Paint.Style.FILL);
        measureDotPaint.setColor(0xFFFFB300);
        measureBgPaint.setStyle(Paint.Style.FILL);
        measureBgPaint.setColor(0xDD212121);
        orthoPaint.setStyle(Paint.Style.STROKE);
        orthoPaint.setColor(0x664DD0E1);
        orthoPaint.setPathEffect(new DashPathEffect(new float[]{14f, 10f}, 0f));
        measureTxtPaint.setStyle(Paint.Style.FILL);
        measureTxtPaint.setColor(0xFFFFE082);
        measureTxtPaint.setTextSize(26f);
        measureTxtPaint.setTextAlign(Paint.Align.LEFT);
        measureGuidePaint.setStyle(Paint.Style.STROKE);
        measureGuidePaint.setColor(0xAAFFB300);
        measureGuidePaint.setStrokeWidth(1.5f);
        measureGuidePaint.setPathEffect(new DashPathEffect(new float[]{8f, 6f}, 0f));
        measureFillPaint.setStyle(Paint.Style.FILL);
        measureFillPaint.setColor(0x33FFB300);
        measureArcPaint.setStyle(Paint.Style.STROKE);
        measureArcPaint.setColor(0xFF4FC3F7);
        measureArcPaint.setStrokeWidth(4f);
        measureArcPaint.setStrokeCap(Paint.Cap.ROUND);
        measureVertexPaint.setStyle(Paint.Style.FILL);
        measureVertexPaint.setColor(0xFF4FC3F7);
    }

    public void setMagnifierOverlay(MagnifierOverlay o) {
        magnifier = o;
        if (o != null) o.setConfig(config);
    }

    /** 就地同步：controller / overlay / 拾取引擎共享同一个 config 对象，配置改动即时生效。 */
    public void setPickConfig(PickConfig c) {
        if (c == null) return;
        c.clamp();
        config.snapPx = c.snapPx;
        config.magnify = c.magnify;
        config.longPressMs = c.longPressMs;
        config.loupeRadius = c.loupeRadius;
        config.showAllCandidates = c.showAllCandidates;
        if (magnifier != null) magnifier.setConfig(config);
    }

    public PickConfig getPickConfig() { return config; }

    // ================================================================
    // 显示 / 图层 / 搜索 / 批注 / 导出（v1.1.0）
    // ================================================================
    public void setDrawSettings(DrawSettings s) {
        if (s == null) return;
        s.clamp();
        display = s;
        invalidateScene();
    }

    public DrawSettings getDrawSettings() { return display; }

    public void setAnnotationOverlay(AnnotationOverlay o) { annotationOverlay = o; }
    public AnnotationOverlay getAnnotationOverlay() { return annotationOverlay; }

    /** 图层清单（名称 → 图元数），按图元数降序，供图层面板展示。 */
    public Map<String, Integer> getLayerStats() {
        final Map<String, Integer> m = new LinkedHashMap<>();
        if (result == null || result.entities == null) return m;
        for (DxfParser.Entity en : result.entities) {
            String k = (en.layer == null || en.layer.isEmpty()) ? "0" : en.layer;
            Integer v = m.get(k);
            m.put(k, v == null ? 1 : v + 1);
        }
        List<Map.Entry<String, Integer>> list = new ArrayList<>(m.entrySet());
        java.util.Collections.sort(list, new java.util.Comparator<Map.Entry<String, Integer>>() {
            @Override public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                return b.getValue() - a.getValue();
            }
        });
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : list) out.put(e.getKey(), e.getValue());
        return out;
    }

    public boolean isLayerVisible(String layer) { return !hiddenLayers.contains(layer); }

    public void setLayerVisible(String layer, boolean visible) {
        if (visible) hiddenLayers.remove(layer); else hiddenLayers.add(layer);
        invalidateScene();
    }

    public void setAllLayersVisible(boolean visible) {
        if (visible) hiddenLayers.clear();
        else for (String k : getLayerStats().keySet()) hiddenLayers.add(k);
        invalidateScene();
    }

    /** v1.8.0：图层反选（显示变隐藏、隐藏变显示）。 */
    public void invertLayers() {
        Set<String> flip = new HashSet<>();
        for (String k : getLayerStats().keySet()) {
            if (!hiddenLayers.contains(k)) flip.add(k);
        }
        hiddenLayers.clear();
        hiddenLayers.addAll(flip);
        invalidateScene();
    }

    /** v1.8.0：只保留当前勾选（可见）的图层，其余全部隐藏。 */
    public void keepOnlyVisibleLayers() {
        Set<String> keep = new HashSet<>();
        for (String k : getLayerStats().keySet()) {
            if (!hiddenLayers.contains(k)) keep.add(k);
        }
        hiddenLayers.clear();
        for (String k : getLayerStats().keySet()) if (!keep.contains(k)) hiddenLayers.add(k);
        invalidateScene();
    }

    /** v1.8.0：隔离单个图层（只显示这一层）。 */
    public void isolateLayer(String layer) {
        hiddenLayers.clear();
        for (String k : getLayerStats().keySet()) {
            if (!k.equals(layer)) hiddenLayers.add(k);
        }
        invalidateScene();
    }

    /** 当前图纸数据（统计 / 对比面板读取，只读使用）。 */
    public DxfParser.Result getResult() { return result; }

    /** v1.8.0：设置图纸对比结果；差异图元叠加在底图之上，随视图变换。 */
    public void setDiff(DrawingDiff.Result d, boolean showAdd, boolean showDel, boolean showMod) {
        diffResult = d;
        diffShowAdd = showAdd; diffShowDel = showDel; diffShowMod = showMod;
        invalidateScene();
    }

    public void clearDiff() { setDiff(null, true, true, true); }
    public DrawingDiff.Result getDiff() { return diffResult; }
    public boolean isDiffShowing() { return diffResult != null; }

    /** v1.8.0：统计面板点选分组后高亮这些图元（传入 Result.entities 下标）。 */
    public void setStatHighlight(int[] indices) {
        statHighlight = indices;
        invalidateScene();
    }

    public void clearStatHighlight() { setStatHighlight(null); }

    /** 文字搜索命中项（图纸坐标），用于结果列表定位与画面高亮。 */
    public static final class TextHit {
        public final String text;
        public final float x, y;
        public TextHit(String t, float x, float y) { this.text = t; this.x = x; this.y = y; }
    }

    public List<TextHit> searchText(String query) {
        List<TextHit> out = new ArrayList<>();
        searchHits.clear();
        if (query == null || query.trim().isEmpty() || result == null || result.entities == null) {
            invalidateScene();
            return out;
        }
        String q = query.trim().toLowerCase(Locale.US);
        for (DxfParser.Entity en : result.entities) {
            if (!en.isText || en.text == null) continue;
            if (en.text.toLowerCase(Locale.US).contains(q)) {
                String t = en.text.replace('\n', ' ').trim();
                if (t.length() > 40) t = t.substring(0, 40) + "…";
                out.add(new TextHit(t, en.tx, en.ty));
                searchHits.add(new float[]{en.tx, en.ty});
            }
        }
        invalidateScene();
        return out;
    }

    public void clearSearchHighlight() {
        searchHits.clear();
        invalidateScene();
    }

    /** 把图纸坐标点平移到画面中心（保持当前缩放），用于搜索结果定位。 */
    public void focusDrawingPoint(float x, float y) {
        if (getWidth() == 0) return;
        float[] p = {x, y};
        drawMatrix.set(viewMatrix);
        drawMatrix.mapPoints(p);
        viewMatrix.postTranslate(getWidth() / 2f - p[0], getHeight() / 2f - p[1]);
        invalidateScene();
    }

    /** 屏幕坐标 → 图纸坐标（2×3 仿射求逆，与 computeDelta 同一套推导）。 */
    public float[] screenToDrawing(float sx, float sy) {
        viewMatrix.getValues(matVals);
        float a = matVals[0], c = matVals[1], e = matVals[2];
        float b = matVals[3], d = matVals[4], f = matVals[5];
        float det = a * d - b * c;
        if (Math.abs(det) < 1e-12f) return new float[]{0f, 0f};
        float px = sx - e, py = sy - f;
        return new float[]{(d * px - c * py) / det, (-b * px + a * py) / det};
    }

    /** 供批注叠加层把图纸坐标映射到屏幕。 */
    public Matrix getViewMatrixCopy() { return new Matrix(viewMatrix); }

    /** 导出前强制把最新矢量/测量叠加层刷进缓存，避免拿到旧帧或增量变换中的帧。 */
    public void renderNow() {
        if (cacheBmp == null || cacheCanvas == null) return;
        drawScene(cacheCanvas);
        baseMatrix.set(viewMatrix);
        baseValid = true;
        cacheDirty = false;
        interacting = false;
        invalidate();
    }

    /** 是否已加载到可显示的图纸内容（用于判断能否记忆/恢复视角）。 */
    public boolean hasContent() {
        return result != null && result.hasGeom;
    }

    /** 复位视图：重新按包围盒铺满视口（侧栏「复位」按钮 / 双击复位同效）。 */
    public void resetView() {
        fitToScreen();
        invalidateScene();
    }

    /** 导出整屏快照（含测量标注与批注叠加）。 */
    public Bitmap exportBitmap() {
        renderNow();
        if (cacheBmp == null || cacheBmp.isRecycled()) return null;
        Bitmap out = Bitmap.createBitmap(cacheBmp.getWidth(), cacheBmp.getHeight(),
                Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        cv.drawBitmap(cacheBmp, 0f, 0f, null);
        if (annotationOverlay != null) annotationOverlay.drawTo(cv);
        return out;
    }

    public void setResult(DxfParser.Result r) {
        this.result = r;
        this.pageBmp = null;
        hiddenLayers.clear();
        searchHits.clear();
        clearMeasurePoints();
        diffResult = null;          // 换图后旧对比结果失效
        statHighlight = null;
        curCircle = null;
        entBoxes = null;
        entityGrid = null;
        dimNotes.clear();      // 尺寸标注按文件 key 由 Activity 持久化后重新载入
        notifyMeasure();
        fitToScreen();
        invalidateScene();
        // 特征索引在后台预处理，避免大图纸阻塞 UI
        final DxfParser.Result src = r;
        final int gen = ++indexGeneration;
        new Thread(new Runnable() {
            @Override public void run() {
                final PickIndex idx = PickIndex.build2D(src);
                final Index2D ix = buildIndex2D(src);
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != indexGeneration) return;   // 已切换到别的图纸
                        pickIndex = idx;
                        entBoxes = ix.boxes;
                        entityGrid = ix.grid;
                        invalidateScene();                    // 索引就绪后按分块重绘一次
                        if (picking) updatePick(pickFX, pickFY);
                    }
                });
            }
        }, "cad-pick-index").start();
    }

    /**
     * 显示一张位图页（PDF 渲染结果或扫描图）。构造一个只有包围盒的空 Result，
     * 让 fit / 缩放钳制 / 测量反投影复用矢量图纸的同一套逻辑；单位为页面像素。
     */
    public void setPageBitmap(Bitmap b, String unit) {
        if (b == null) return;
        // v1.11.0：不再 recycle 上一页位图 —— 它可能仍被 PDF 页缓存持有，
        // 回收后翻回该页会拿到已销毁的 Bitmap。缓存自己按 LRU 回收。
        indexGeneration++;      // 作废上一张图纸的后台索引
        pickIndex = null;       // 位图页无矢量特征，长按只做回退取点
        this.pageBmp = b;
        hiddenLayers.clear();
        searchHits.clear();
        diffResult = null;          // 位图页没有矢量图元，不参与图纸对比
        statHighlight = null;
        DxfParser.Result r = new DxfParser.Result();
        r.hasGeom = true;
        r.units = (unit == null || unit.isEmpty()) ? "px" : unit;
        r.minX = 0f; r.minY = 0f;
        r.maxX = b.getWidth(); r.maxY = b.getHeight();
        this.result = r;
        entBoxes = null;
        entityGrid = null;
        curCircle = null;
        clearMeasurePoints();
        notifyMeasure();
        fitToScreen();
        // v1.26.3：外部跳转快速进入时，本 View 可能尚未完成首次测量（getWidth()==0），
        // fitToScreen 会提前返回、viewMatrix 停在单位阵，页位图按原始像素尺寸画到视口外 →
        // 屏幕只剩纯色背景（表现为"打开 PDF 一片黑"）。视图就绪后再兜一次重算。
        if (getWidth() <= 0 || getHeight() <= 0) {
            post(new Runnable() {
                @Override public void run() {
                    fitToScreen();
                    invalidateScene();
                }
            });
        }
        invalidateScene();
    }

    public void setMeasureMode(boolean on) {
        measureMode = on;
        pickCtl.setEnabled(on);
        if (!on) { clearMeasurePoints(); notifyMeasure(); endPick(); }
        invalidateScene();
    }

    public boolean isMeasureMode() { return measureMode; }

    /** v1.11.0：当前显示的页位图（PDF 页缓存回收时避开它）。 */
    public Bitmap currentPageBitmap() { return pageBmp; }

    public void clearMeasure() {
        clearMeasurePoints();
        curCircle = null;
        notifyMeasure();
        invalidateScene();
    }

    /** 撤销最后一个测量点（v1.6.6）：保留其余点，不必从头重取。 */
    public void removeLastPoint() {
        if (measurePts.isEmpty()) return;
        int n = measurePts.size();
        measurePts.remove(n - 1);
        // 删末尾点后，以 n−1 为起点的闭合段与以 n−2 为起点（终点即被删点）的弧段都失效
        for (int i = areaArcs.size() - 1; i >= 0; i--) {
            if (areaArcs.get(i).a >= n - 2) areaArcs.remove(i);
        }
        arcPicking = false;
        arcPts.clear();
        curCircle = null;
        notifyMeasure();
        invalidateScene();
    }

    public void setTapListener(TapListener l) { tapListener = l; }

    public void setMeasureListener(MeasureListener l) { measureListener = l; }

    /** v1.9.0：设置变更后让结果条立刻按新的公差 / 单位设置重算（不改动已取点）。 */
    public void refreshMeasure() { notifyMeasure(); invalidateScene(); }

    /** 切换测量模式：各模式点数语义不同，切换时清空已取点。 */
    public void setMeasureKind(MeasureMode k) {
        if (k == null) return;
        this.measureKind = k;
        clearMeasurePoints();
        curCircle = null;
        notifyMeasure();
        invalidateScene();
    }

    public MeasureMode getMeasureKind() { return measureKind; }

    public void setOrthoSnap(boolean on) { orthoSnap = on; invalidateScene(); }

    public boolean isOrthoSnap() { return orthoSnap; }

    public void setMeasureScale(double s, String unit) {
        if (!(s > 0) || Double.isNaN(s) || Double.isInfinite(s)) s = 1.0;
        this.measureScale = s;
        this.measureScaleUnit = unit == null ? "" : unit.trim();
        this.displayUnit = "";       // 标定后以标定单位为准，清除显示单位换算
        this.unitFactor = 1.0;
        notifyMeasure();
        invalidateScene();
    }

    public double getMeasureScale() { return measureScale; }
    public String getMeasureScaleUnit() { return measureScaleUnit; }

    /** 供「设比例」对话框读取当前已取点（扁平 [x0,y0,x1,y1,...]）。 */
    public float[] getMeasurePointsFlat() { return flatPts(); }

    /** 图纸原始单位：DXF 的 $INSUNITS，位图页为 px。 */
    public String getBaseUnit() {
        return (result != null && result.units != null && !result.units.isEmpty())
                ? result.units : "单位";
    }

    /** v1.13.0：图纸内容的世界坐标范围 {minX,minY,maxX,maxY}；无内容返回 null。 */
    public float[] worldBounds() {
        if (result == null || !result.hasGeom) return null;
        float x0 = result.fMinX(), y0 = result.fMinY();
        float x1 = result.fMaxX(), y1 = result.fMaxY();
        if (!(x1 > x0) || !(y1 > y0)) return null;
        return new float[]{x0, y0, x1, y1};
    }

    /**
     * v1.13.0：世界坐标 1 单位 = 多少毫米，供 1:1 打印。
     * 位图页按「设比例」的标定值换算；DXF 按 $INSUNITS。单位未知时返回 0（不能按比例出图）。
     */
    public double mmPerWorldUnit() {
        if (measureScale > 0 && !measureScaleUnit.isEmpty()) {
            double k = unitToMmOrZero(measureScaleUnit);
            if (k > 0) return measureScale * k;
        }
        return unitToMmOrZero(getBaseUnit());
    }

    /** 结果展示单位：显示单位选择 > 比例尺标定单位 > 图纸原始单位。 */
    private String unitSuffix() {
        if (!displayUnit.isEmpty()) return displayUnit;
        return measureScaleUnit.isEmpty() ? getBaseUnit() : measureScaleUnit;
    }

    private String areaUnit() { return unitSuffix() + "²"; }

    private double L(double v) {
        return Measure2D.scaledLength(v, measureScale * unitFactor);
    }

    /** 面积换算（含显示单位平方）。 */
    private double scaledAreaTotal(double rawArea) {
        return Measure2D.scaledArea(rawArea, measureScale * unitFactor * unitFactor);
    }

    private float[] flatPts() {
        int n = measurePts.size();
        float[] xy = new float[n * 2];
        for (int i = 0; i < n; i++) {
            xy[2 * i] = measurePts.get(i)[0];
            xy[2 * i + 1] = measurePts.get(i)[1];
        }
        return xy;
    }

    /** 统一取点入口：达到当前模式点数上限即开始新一次测量。 */
    private void addMeasurePoint(float[] p) {
        if (arcPicking && measureKind == MeasureMode.AREA) {
            addArcPoint(p);
            return;
        }
        if (orthoSnap && !measurePts.isEmpty()
                && (measureKind == MeasureMode.FREE || measureKind == MeasureMode.AREA
                    || measureKind == MeasureMode.ARC)) {
            float[] a = measurePts.get(measurePts.size() - 1);
            float[] q = OrthoSnap.snap(a[0], a[1], p[0], p[1], true);
            p = new float[]{q[0], q[1], q[2]};
        }
        if (measurePts.size() >= measureKind.maxPoints) clearMeasurePoints();
        measurePts.add(p);
        notifyMeasure();
        invalidateScene();
    }

    // ---------- v1.9.0：面积圆弧段 ----------

    public boolean isArcPicking() { return arcPicking; }
    public int arcSegmentCount() { return areaArcs.size(); }

    /** 开始一段圆弧边界：起点 = 当前最后一个边界点，接下来取「弧上点 + 终点」。 */
    public void startArcSegment() {
        if (measureKind != MeasureMode.AREA || measurePts.isEmpty()) return;
        arcPicking = true;
        arcPts.clear();
        notifyMeasure();
        invalidateScene();
    }

    /** 移除全部圆弧段（退回纯折线面积）。 */
    public void clearArcSegments() {
        areaArcs.clear();
        arcPicking = false;
        arcPts.clear();
        notifyMeasure();
        invalidateScene();
    }

    /**
     * 圆弧段取点：第 1 点为弧上点、第 2 点为终点；起点取当前边界末点。
     * 三点定弧成功后把终点加入边界并记录弧段；失败（共线）退化为普通折线两点。
     */
    private void addArcPoint(float[] p) {
        arcPts.add(new float[]{p[0], p[1]});
        if (arcPts.size() < 2) {
            notifyMeasure();
            invalidateScene();
            return;
        }
        float[] a = measurePts.get(measurePts.size() - 1);
        float[] m = arcPts.get(0);
        float[] b = arcPts.get(1);
        Measure2D.Arc arc = Measure2D.arc(new float[]{
                a[0], a[1], m[0], m[1], b[0], b[1]});
        int startIndex = measurePts.size() - 1;
        if (arc == null) {
            // 三点共线：把弧上点与终点都当普通边界点
            measurePts.add(new float[]{m[0], m[1]});
            measurePts.add(new float[]{b[0], b[1]});
        } else {
            measurePts.add(new float[]{b[0], b[1]});
            areaArcs.add(new Measure2D.ArcSeg(startIndex, arc));
        }
        arcPicking = false;
        arcPts.clear();
        notifyMeasure();
        invalidateScene();
    }

    private void fitToScreen() {
        if (result == null || !result.hasGeom || getWidth() <= 0) return;
        // 用鲁棒包围盒：避免 1e20 哨兵 / 远处废点把主图缩成一个点
        float w = result.fMaxX() - result.fMinX(), h = result.fMaxY() - result.fMinY();
        if (w <= 1e-6f) w = 1;
        if (h <= 1e-6f) h = 1;
        float vw = getWidth(), vh = getHeight();
        float pad = 40f;
        float scale = Math.min((vw - pad * 2) / w, (vh - pad * 2) / h);
        float cx = (result.fMinX() + result.fMaxX()) / 2, cy = (result.fMinY() + result.fMaxY()) / 2;
        viewMatrix.reset();
        viewMatrix.postTranslate(-cx, -cy);
        // DXF 数学坐标 Y 向上需翻转；位图页 Y 向下，保持正立
        viewMatrix.postScale(scale, pageBmp != null ? scale : -scale);
        viewMatrix.postTranslate(vw / 2f, vh / 2f);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && h > 0) {
            // 记录旧视口中心的图纸坐标（首次加载时 viewMatrix 尚未就绪，稍后 fitToScreen）
            float[] centerDoc = null;
            if (ow > 0 && oh > 0 && result != null && result.hasGeom) {
                centerDoc = new float[]{ow / 2f, oh / 2f};
                Matrix inv = new Matrix();
                viewMatrix.invert(inv);
                inv.mapPoints(centerDoc);
            }
            if (cacheBmp != null) cacheBmp.recycle();
            cacheBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            cacheCanvas = new Canvas(cacheBmp);
            cacheDirty = true;
            baseValid = false;
            interacting = false;
            if (centerDoc != null) {
                // 底部面板显隐等尺寸变化：保持当前浏览位置与缩放/旋转，不重置视图
                float[] np = {centerDoc[0], centerDoc[1]};
                viewMatrix.mapPoints(np);
                viewMatrix.postTranslate(w / 2f - np[0], h / 2f - np[1]);
            } else {
                fitToScreen();
            }
            invalidateScene();
        }
    }

    /** 图纸内容变化：重建缓存 + 重绘。 */
    private void invalidateScene() {
        cacheDirty = true;
        invalidate();
        syncAnnotationOverlay();
    }

    private float spacing(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    /** 两指连线角度（度），用于双指旋转摆正图纸。 */
    private float touchAngle(MotionEvent e) {
        return (float) Math.toDegrees(Math.atan2(
                e.getY(1) - e.getY(0), e.getX(1) - e.getX(0)));
    }

    private float midX(MotionEvent e) { return (e.getX(0) + e.getX(1)) / 2f; }
    private float midY(MotionEvent e) { return (e.getY(0) + e.getY(1)) / 2f; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (pickCtl.onTouchEvent(e)) return true;   // 长按放大镜流程独占
        gestureDetector.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX(); lastY = e.getY();
                downX = e.getX(); downY = e.getY();
                isMultiTouch = false;
                gestureHadMultiTouch = false;
                interacting = true;
                panAccumX = 0f; panAccumY = 0f;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() >= 2) {
                    isMultiTouch = true;
                    gestureHadMultiTouch = true;
                    startDist = spacing(e);
                    lastTouchAngle = touchAngle(e);
                    rotateArmed = true;
                    viewMatrix.getValues(matVals);
                    startScale = matVals[Matrix.MSCALE_X];
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() >= 2 && startDist > 0) {
                    float target = clampScale(startScale * spacing(e) / startDist);
                    viewMatrix.getValues(matVals);
                    float cur = matVals[Matrix.MSCALE_X];
                    if (cur > 1e-9f) {
                        float f = target / cur;
                        viewMatrix.postScale(f, f, e.getX(0), e.getY(0));
                    }
                    // 双指旋转：两指连线角度增量，绕两指中点旋转，与缩放同帧生效。
                    // 默认关闭——缩放手势带出的微小旋转会让图纸看起来「歪」。
                    if (rotateArmed && rotationEnabled) {
                        float ang = touchAngle(e);
                        float delta = ang - lastTouchAngle;
                        while (delta > 180f) delta -= 360f;
                        while (delta < -180f) delta += 360f;
                        if (Math.abs(delta) > 0.05f && Math.abs(delta) < 30f) {
                            viewMatrix.postRotate(delta, midX(e), midY(e));
                        }
                        lastTouchAngle = ang;
                    }
                    onViewChanged();
                } else if (!isMultiTouch) {
                    float dx = e.getX() - lastX, dy = e.getY() - lastY;
                    viewMatrix.postTranslate(dx, dy);
                    lastX = e.getX(); lastY = e.getY();
                    panAccumX += dx; panAccumY += dy;
                    onViewChanged();
                }
                return true;
            case MotionEvent.ACTION_UP:
                // 双击的第二下不记点；其余轻点（未触发长按、非多指、几乎未移动）
                // 直接反投影取一个图纸点测距，不做吸附，规避手指面积误吸。
                if (suppressTap) {
                    suppressTap = false;
                } else if (!gestureHadMultiTouch
                        && Math.hypot(e.getX() - downX, e.getY() - downY) < 12f) {
                    if (measureMode && !pickCtl.isPicking()) {
                        addTapPoint(e.getX(), e.getY());
                    } else if (!measureMode && tapListener != null) {
                        tapListener.onTap(e.getX(), e.getY());
                    }
                }
                startDist = 0;
                isMultiTouch = false;
                gestureHadMultiTouch = false;
                rotateArmed = false;
                endInteraction();
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                startDist = 0;
                isMultiTouch = false;
                rotateArmed = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                startDist = 0;
                isMultiTouch = false;
                endInteraction();
                return true;
        }
        return super.onTouchEvent(e);
    }

    /** 视图矩阵变化：交互期只请求一次 VSYNC 重绘（位图变换），不重绘矢量图元。
     *  累计平移/缩放超出阈值时重建基准，避免缓存边缘露白或位图被放大得过于模糊。 */
    private void onViewChanged() {
        viewMatrix.getValues(matVals);
        float cur = Math.abs(matVals[Matrix.MSCALE_X]);
        float ratio = baseScale > 1e-9f ? cur / baseScale : 1f;
        if (Math.abs(panAccumX) > REBUILD_PAN_PX || Math.abs(panAccumY) > REBUILD_PAN_PX
                || ratio > REBUILD_SCALE_HI || ratio < REBUILD_SCALE_LO) {
            cacheDirty = true;
        }
        postInvalidateOnAnimation();
        syncAnnotationOverlay();
    }

    /** 手势结束：恢复一次精确矢量重绘，线宽/文字重新按最终比例计算。 */
    private void endInteraction() {
        if (!interacting && !cacheDirty) return;
        interacting = false;
        cacheDirty = true;
        postInvalidateOnAnimation();
        syncAnnotationOverlay();
    }

    /**
     * v1.6.7 修复：批注层是叠在宿主上方的独立 View，视图矩阵变化时 Android 不会
     * 自动重绘它——平移 / 缩放 / 旋转后批注会停在原屏幕位置「不跟着走」。
     * 所有视图矩阵变化路径（手势、fitToScreen、复位、书签恢复、搜索定位）
     * 都经由 invalidateScene / onViewChanged / endInteraction，这里统一同步批注层。
     */
    private void syncAnnotationOverlay() {
        if (annotationOverlay != null) annotationOverlay.postInvalidateOnAnimation();
    }

    private float clampScale(float s) {
        if (result == null || !result.hasGeom || getWidth() == 0) return s;
        float span = Math.max(result.fMaxX() - result.fMinX(), result.fMaxY() - result.fMinY());
        if (span <= 1e-6f) span = 1;
        float base = Math.min(getWidth(), getHeight()) / span;
        return Math.max(base * 0.05f, Math.min(s, base * 500f));
    }

    // ================================================================
    // 智能拾取
    // ================================================================
    /** 选取十字的屏幕 Y：指尖上方约 120px，与放大镜/主画布绘制的十字同一位置。 */
    private float cursorY(float fy) {
        float inset = magnifier != null ? magnifier.getTopInset() : 0f;
        return MagnifierRenderer.cursorY(pickFX, fy, config.loupeRadius, inset, getHeight());
    }

    /**
     * 拾取坐标 = 选取十字位置（指尖上方），而不是被手指盖住的指尖；
     * 放大镜内容、候选高亮、松手锁定均以十字为中心。
     */
    private void updatePick(float fx, float fy) {
        pickFX = fx; pickFY = fy;
        float cy = cursorY(fy);
        viewMatrix.getValues(matVals);
        lastPick = PickEngine.pick2D(fx, cy, matVals, pickIndex, config);
        if (magnifier != null) magnifier.update(fx, fy, cy, lastPick);
        invalidate();
    }

    /** 松手锁定最佳特征；无特征时回退到反投影图纸点。 */
    private void commitPick(float x, float y) {
        if (measureKind == MeasureMode.RADIUS) {
            updatePick(x, y);
            float cy = cursorY(y);
            if (!pickCircleAt(x, cy) && !pickCircleAt(x, y) && measureListener != null) {
                measureListener.onMeasureChanged("",
                        "未选中圆/圆弧 · 请把十字对准圆周或圆弧线再松手");
            }
            endPick();
            invalidateScene();
            return;
        }
        updatePick(x, y);
        float[] p = null;
        if (lastPick != null) {
            if (lastPick.best != null) {
                p = new float[]{lastPick.best.x, lastPick.best.y};
            } else if (lastPick.fallback != null) {
                p = lastPick.fallback;
            }
        }
        if (p != null) {
            // v1.6.6：锁定成功给一次触感反馈（与 3D 一致）
            performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            addMeasurePoint(p);
        }
        endPick();
        invalidateScene();
    }

    /** 轻点取点：纯反投影，不吸附特征；索引未就绪或图纸无特征时同样可用。 */
    private void addTapPoint(float x, float y) {
        if (measureKind == MeasureMode.RADIUS) {
            if (!pickCircleAt(x, y) && measureListener != null) {
                measureListener.onMeasureChanged("",
                        "未选中圆/圆弧 · 请把十字对准圆周或圆弧线再点（可长按放大镜）");
            }
            return;
        }
        viewMatrix.getValues(matVals);
        PickFeature.Result r = PickEngine.pick2D(x, y, matVals, null, config);
        if (r.fallback == null) return;
        addMeasurePoint(r.fallback);
    }

    private void endPick() {
        picking = false;
        lastPick = null;
        interacting = false;   // 长按拾取的 UP 被控制器消费，宿主收不到，这里补齐状态
        if (magnifier != null) magnifier.hide();
        invalidate();
    }

    private static float dist(float[] a, float[] b) {
        return (float) Math.hypot(b[0] - a[0], b[1] - a[1]);
    }

    /** 按当前模式生成结果文本；单位与比例尺换算集中在 unitSuffix()/L() 处理。 */
    private void notifyMeasure() {
        if (measureListener == null) return;
        int n = measurePts.size();
        if (arcPicking && measureKind == MeasureMode.AREA) {
            String cur = "";
            if (n >= 3) {
                cur = String.format(Locale.US, "面积 %.2f %s",
                        scaledAreaTotal(Measure2D.boundaryArea(flatPts(), areaArcs)), areaUnit());
            }
            String step = arcPts.isEmpty() ? "请取弧上一点" : "请取圆弧终点";
            measureListener.onMeasureChanged(cur,
                    String.format(Locale.US, "圆弧段 · 已取 %d/2 点 · %s（起点为上一个边界点）",
                            arcPts.size(), step));
            return;
        }
        if (n == 0) {
            measureListener.onMeasureChanged("",
                    measureKind.label + " · " + measureKind.hint + "（轻点/长按取点）");
            return;
        }
        if (n < measureKind.minPoints) {
            measureListener.onMeasureChanged("",
                    String.format(Locale.US, "%s · 已取 %d/%d 点，请继续取点",
                            measureKind.label, n, measureKind.minPoints));
            return;
        }
        float[] xy = flatPts();
        String u = unitSuffix();
        String s;
        if (measureKind == MeasureMode.RADIUS) {
            CircleHit h = curCircle;
            if (h == null) {
                measureListener.onMeasureChanged("",
                        "半径/直径 · 点选圆或圆弧，直接读半径、直径与圆心");
                return;
            }
            s = String.format(Locale.US, "R %.2f %s · 直径 Ø %.2f %s",
                    L(h.r), u, L(2 * h.r), u);
            s += String.format(Locale.US, "\n圆心 (%.2f, %.2f) %s%s",
                    L(h.cx), L(h.cy), u,
                    h.arc ? String.format(Locale.US, " · 圆弧长 %.2f %s", L(h.arcLen), u) : "");
        } else switch (measureKind) {
            case HORIZONTAL:
                s = String.format(Locale.US,
                        "水平长度 %.2f %s · ΔY %.2f（两点高差，已忽略）",
                        L(Measure2D.horizontal(xy)), u,
                        L(Math.abs((double) xy[3] - xy[1])));
                break;
            case VERTICAL:
                s = String.format(Locale.US,
                        "竖直长度 %.2f %s · ΔX %.2f（水平偏差，已忽略）",
                        L(Measure2D.vertical(xy)), u,
                        L(Math.abs((double) xy[2] - xy[0])));
                break;
            case ANGLE: {
                double ang = Measure2D.angleAt(xy);
                if (Double.isNaN(ang)) {
                    s = "角度：顶点与端点重合，无法计算";
                } else {
                    s = String.format(Locale.US,
                            "夹角 %.2f° · 边1 %.2f %s · 边2 %.2f %s"
                                    + "\n方位 %.1f° / %.1f°（中间点为顶点）",
                            ang, L(Measure2D.distance(xy, 0, 1)), u,
                            L(Measure2D.distance(xy, 1, 2)), u,
                            Measure2D.bearing(xy, 1, 0), Measure2D.bearing(xy, 1, 2));
                }
                break;
            }
            case ARC: {
                Measure2D.Arc arc = Measure2D.arc(xy);
                if (arc == null) {
                    s = String.format(Locale.US,
                            "三点共线或退化，无法定圆弧 · 折线长 %.2f %s",
                            L(Measure2D.polylineLength(xy)), u);
                } else {
                    s = String.format(Locale.US,
                            "弧长 %.2f %s · 半径 %.2f %s · 弦长 %.2f %s"
                                    + "\n圆心角 %.1f°%s（起点→弧上点→终点）",
                            L(arc.length), u, L(arc.radius), u, L(arc.chord), u,
                            Math.toDegrees(arc.theta),
                            arc.sweep < 0 ? " · 优弧" : " · 劣弧");
                }
                break;
            }
            case AREA:
                s = String.format(Locale.US,
                        "面积 %.2f %s · 周长 %.2f %s · %d 顶点%s"
                                + "\n自动闭合；点「弧段」可把某边改成真实圆弧",
                        scaledAreaTotal(Measure2D.boundaryArea(xy, areaArcs)),
                        areaUnit(), L(Measure2D.boundaryPerimeter(xy, areaArcs)), u, n,
                        areaArcs.isEmpty() ? "" : "（" + areaArcs.size() + " 段圆弧）");
                break;
            case COORD:
                s = String.format(Locale.US,
                        "X %.3f · Y %.3f %s\n坐标相对图纸原点（%s）",
                        L(xy[0]), L(xy[1]), u, getBaseUnit());
                break;
            case FREE:
            default: {
                double total = Measure2D.polylineLength(xy);
                float[] a = measurePts.get(n - 2), b = measurePts.get(n - 1);
                double dx = b[0] - a[0], dy = b[1] - a[1];
                double ang = Math.toDegrees(Math.atan2(dy, dx));
                s = String.format(Locale.US,
                        "末段 %.2f %s · ΔX %.2f · ΔY %.2f · 角度 %.1f°",
                        L(Measure2D.distance(xy, n - 2, n - 1)), u,
                        L(dx), L(dy), ang);
                if (n > 2) s = String.format(Locale.US,
                        "累计 %.2f %s · ", L(total), u) + s;
                break;
            }
        }
        // 主数值放右侧（第一个 " · " 之前），其余明细与第二行放左侧，形成二级信息左右分栏
        String first = s, rest = "";
        int nl = s.indexOf('\n');
        if (nl >= 0) { first = s.substring(0, nl); rest = s.substring(nl + 1); }
        int sep = first.indexOf(" · ");
        String main = sep < 0 ? first : first.substring(0, sep);
        StringBuilder detail = new StringBuilder();
        if (sep >= 0) detail.append(first.substring(sep + 3));
        if (!rest.isEmpty()) {
            if (detail.length() > 0) detail.append(" · ");
            detail.append(rest);
        }
        lastMain = main;
        lastDetail = detail.toString();
        measureListener.onMeasureChanged(main, detail.toString());
    }

    /** 是否有完整的当前测量结果可供固化 / 记录。 */
    public boolean hasCompleteResult() {
        return !lastMain.isEmpty() && measurePts.size() >= measureKind.minPoints;
    }

    /** 当前结果主文本（供测量记录使用）。 */
    public String currentResultMain() { return lastMain; }
    public String currentResultDetail() { return lastDetail; }

    // ================================================================
    // 圆/圆弧命中 + 图元命中（半径测量 / 图元查询共用）
    // ================================================================
    /** 预处理每个图元的包围盒；圆/圆弧顺带解出圆心与半径（后台线程调用）。 */
    private static EntBox[] buildEntityIndex(DxfParser.Result r) {
        if (r == null || r.entities == null) return null;
        List<DxfParser.Entity> es = r.entities;
        ArrayList<EntBox> out = new ArrayList<>(es.size());
        for (int i = 0; i < es.size(); i++) {
            DxfParser.Entity e = es.get(i);
            if (e.pts == null || e.pts.length < 4) continue;
            float mnx = Float.MAX_VALUE, mny = Float.MAX_VALUE;
            float mxx = -Float.MAX_VALUE, mxy = -Float.MAX_VALUE;
            for (int k = 0; k + 1 < e.pts.length; k += 2) {
                float x = e.pts[k], y = e.pts[k + 1];
                if (x < mnx) mnx = x;
                if (x > mxx) mxx = x;
                if (y < mny) mny = y;
                if (y > mxy) mxy = y;
            }
            if (mnx > mxx) continue;
            EntBox b = new EntBox();
            b.ref = i;
            b.minX = mnx; b.maxX = mxx; b.minY = mny; b.maxY = mxy;
            boolean arc = "ARC".equals(e.type);
            if (arc || "CIRCLE".equals(e.type)) {
                CircleFit.Circle c = CircleFit.fromPolyline(e.pts, arc);
                if (c != null) {
                    b.circle = true;
                    b.cx = (float) c.cx; b.cy = (float) c.cy; b.r = (float) c.r;
                }
            }
            out.add(b);
        }
        return out.toArray(new EntBox[0]);
    }

    /**
     * v1.11.0：一次遍历同时产出「图元包围盒索引」与「绘制分块索引」。
     * 分块索引覆盖文字 / 点实体（它们的包围盒是点或字高方框），
     * 保证 drawScene 按块取图元时不会漏掉文字。
     */
    private static final class Index2D {
        EntBox[] boxes;
        EntityGrid grid;
    }

    /** 1e20 哨兵 / NaN / Inf 一律视为无效坐标。 */
    private static boolean badCoord(float v) {
        return !Float.isFinite(v) || Math.abs(v) > 1e19f;
    }

    private static Index2D buildIndex2D(DxfParser.Result r) {
        Index2D out = new Index2D();
        out.boxes = buildEntityIndex(r);
        if (r == null || r.entities == null || r.entities.isEmpty()) return out;
        List<DxfParser.Entity> es = r.entities;
        int n = es.size();
        float[] bb = new float[n * 4];
        java.util.Arrays.fill(bb, Float.NaN);
        for (int i = 0; i < n; i++) {
            DxfParser.Entity e = es.get(i);
            float mnx, mny, mxx, mxy;
            if (e.isText) {
                if (e.text == null || e.text.isEmpty()) continue;
                float h = Math.max(e.theight, 1e-4f);
                // 多行文字向下堆叠，按行数放宽方框，避免边缘文字被分块裁掉
                int lines = 1;
                for (int k = 0; k < e.text.length(); k++) if (e.text.charAt(k) == '\n') lines++;
                float w = h * Math.max(1f, e.text.length() * 0.75f);
                mnx = e.tx - h; mxx = e.tx + w;
                mny = e.ty - h; mxy = e.ty + h * (lines + 1);
            } else if (e.isPoint) {
                if (badCoord(e.px) || badCoord(e.py)) continue;
                mnx = mxx = e.px; mny = mxy = e.py;
            } else {
                if (e.pts == null || e.pts.length < 4) continue;
                mnx = Float.MAX_VALUE; mny = Float.MAX_VALUE;
                mxx = -Float.MAX_VALUE; mxy = -Float.MAX_VALUE;
                for (int k = 0; k + 1 < e.pts.length; k += 2) {
                    float x = e.pts[k], y = e.pts[k + 1];
                    if (!Float.isFinite(x) || !Float.isFinite(y)) continue;
                    if (x < mnx) mnx = x;
                    if (x > mxx) mxx = x;
                    if (y < mny) mny = y;
                    if (y > mxy) mxy = y;
                }
                if (mnx > mxx || mny > mxy) continue;
            }
            int o = i * 4;
            bb[o] = mnx; bb[o + 1] = mny; bb[o + 2] = mxx; bb[o + 3] = mxy;
        }
        float spanX = Math.max(r.fMaxX() - r.fMinX(), 1e-6f);
        float spanY = Math.max(r.fMaxY() - r.fMinY(), 1e-6f);
        out.grid = EntityGrid.build(n, bb, r.fMinX(), r.fMinY(), spanX, spanY);
        return out;
    }

    private static float polyLen(float[] pts, boolean closed) {
        if (pts == null || pts.length < 4) return 0f;
        double sum = 0;
        int n = pts.length / 2;
        for (int i = 0; i + 1 < n; i++)
            sum += Math.hypot(pts[2 * i + 2] - pts[2 * i], pts[2 * i + 3] - pts[2 * i + 1]);
        if (closed)
            sum += Math.hypot(pts[0] - pts[2 * (n - 1)], pts[1] - pts[2 * (n - 1) + 1]);
        return (float) sum;
    }

    private static float segDist(float ax, float ay, float bx, float by, float px, float py) {
        float dx = bx - ax, dy = by - ay;
        float len2 = dx * dx + dy * dy;
        if (len2 < 1e-12f) return (float) Math.hypot(px - ax, py - ay);
        float t = ((px - ax) * dx + (py - ay) * dy) / len2;
        if (t < 0) t = 0; else if (t > 1) t = 1;
        return (float) Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    private static float distToEntity(DxfParser.Entity e, float px, float py) {
        float[] q = e.pts;
        int n = q.length / 2;
        float best = Float.MAX_VALUE;
        for (int i = 0; i + 1 < n; i++) {
            float d = segDist(q[2 * i], q[2 * i + 1], q[2 * i + 2], q[2 * i + 3], px, py);
            if (d < best) best = d;
        }
        if (e.closed && n > 2) {
            float d = segDist(q[0], q[1], q[2 * (n - 1)], q[2 * (n - 1) + 1], px, py);
            if (d < best) best = d;
        }
        return best;
    }

    /**
     * 命中最靠近的图元。
     * @param tolPx 屏幕像素容差（按当前缩放折算到图纸单位）
     * @param onlyCircles 只认圆/圆弧
     * @return 实体下标，未命中返回 -1
     */
    private int hitEntityRef(float sx, float sy, float tolPx, boolean onlyCircles) {
        EntBox[] boxes = entBoxes;
        if (boxes == null || result == null || boxes.length == 0) return -1;
        viewMatrix.getValues(matVals);
        float scale = Math.abs(matVals[Matrix.MSCALE_X]);
        if (scale < 1e-9f) return -1;
        Matrix inv = new Matrix();
        if (!viewMatrix.invert(inv)) return -1;
        float[] p = {sx, sy};
        inv.mapPoints(p);
        float tol = tolPx / scale;
        int bestRef = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < boxes.length; i++) {
            EntBox b = boxes[i];
            if (onlyCircles && !b.circle) continue;
            if (p[0] < b.minX - tol || p[0] > b.maxX + tol
                    || p[1] < b.minY - tol || p[1] > b.maxY + tol) continue;
            DxfParser.Entity e = result.entities.get(b.ref);
            float d = distToEntity(e, p[0], p[1]);
            if (d < bestD) { bestD = d; bestRef = b.ref; }
        }
        return bestD <= tol ? bestRef : -1;
    }

    /** 半径测量：点选圆/圆弧。成功返回 true 并把圆心放进取点列表用于绘制。 */
    public boolean pickCircleAt(float sx, float sy) {
        int ref = hitEntityRef(sx, sy, 28f, true);
        if (ref < 0) return false;
        EntBox box = null;
        for (int i = 0; i < entBoxes.length; i++) {
            if (entBoxes[i].ref == ref) { box = entBoxes[i]; break; }
        }
        if (box == null || !box.circle) return false;
        DxfParser.Entity e = result.entities.get(ref);
        CircleHit h = new CircleHit();
        h.cx = box.cx; h.cy = box.cy; h.r = box.r;
        h.arc = "ARC".equals(e.type);
        h.pts = e.pts;
        h.arcLen = h.arc ? polyLen(e.pts, false) : 2 * Math.PI * h.r;
        curCircle = h;
        clearMeasurePoints();
        measurePts.add(new float[]{h.cx, h.cy});
        notifyMeasure();
        invalidateScene();
        return true;
    }

    /** 图元查询：返回该处图元的属性文本；未命中返回 null。 */
    public String entityInfoAt(float sx, float sy) {
        int ref = hitEntityRef(sx, sy, 26f, false);
        if (ref < 0) return null;
        DxfParser.Entity e = result.entities.get(ref);
        StringBuilder b = new StringBuilder();
        b.append("类型：").append(e.type == null ? "未知" : e.type);
        if (e.isText) b.append("（文字）");
        b.append("\n图层：").append(e.layer == null ? "0" : e.layer);
        b.append(String.format(Locale.US, "\n颜色：#%06X", e.color & 0xFFFFFF));
        if (e.isText) {
            b.append("\n内容：").append(e.text == null ? "" : e.text);
            b.append(String.format(Locale.US, "\n字高：%.2f %s", L(e.theight), unitSuffix()));
            return b.toString();
        }
        int n = e.pts == null ? 0 : e.pts.length / 2;
        b.append("\n顶点：").append(n);
        if ("CIRCLE".equals(e.type)) {
            for (int i = 0; i < entBoxes.length; i++) {
                if (entBoxes[i].ref == ref && entBoxes[i].circle) {
                    EntBox x = entBoxes[i];
                    b.append(String.format(Locale.US, "\n半径：%.2f %s", L(x.r), unitSuffix()));
                    b.append(String.format(Locale.US, "\n直径：%.2f %s", L(2 * x.r), unitSuffix()));
                    b.append(String.format(Locale.US, "\n圆心：%.2f, %.2f %s",
                            L(x.cx), L(x.cy), unitSuffix()));
                    break;
                }
            }
        } else if ("ARC".equals(e.type)) {
            for (int i = 0; i < entBoxes.length; i++) {
                if (entBoxes[i].ref == ref && entBoxes[i].circle) {
                    EntBox x = entBoxes[i];
                    b.append(String.format(Locale.US, "\n半径：%.2f %s", L(x.r), unitSuffix()));
                    b.append(String.format(Locale.US, "\n弧长：%.2f %s",
                            L(polyLen(e.pts, false)), unitSuffix()));
                    break;
                }
            }
        }
        if (n >= 2) {
            b.append(String.format(Locale.US, "\n长度：%.2f %s",
                    L(polyLen(e.pts, e.closed)), unitSuffix()));
            float mnx = Float.MAX_VALUE, mny = Float.MAX_VALUE;
            float mxx = -Float.MAX_VALUE, mxy = -Float.MAX_VALUE;
            for (int k = 0; k + 1 < e.pts.length; k += 2) {
                mnx = Math.min(mnx, e.pts[k]); mxx = Math.max(mxx, e.pts[k]);
                mny = Math.min(mny, e.pts[k + 1]); mxy = Math.max(mxy, e.pts[k + 1]);
            }
            b.append(String.format(Locale.US, "\n范围：X %.2f ~ %.2f · Y %.2f ~ %.2f %s",
                    L(mnx), L(mxx), L(mny), L(mxy), unitSuffix()));
        }
        return b.toString();
    }

    // ================= 视角存取（书签 / 自动记忆） =================
    /** 当前视图矩阵（9 个值），用于书签与退出时记忆。 */
    public float[] saveViewState() {
        float[] v = new float[9];
        viewMatrix.getValues(v);
        return v;
    }

    /** 恢复视图矩阵；null 或长度不符时忽略。 */
    public void restoreViewState(float[] v) {
        if (v == null || v.length != 9) return;
        viewMatrix.setValues(v);
        invalidateScene();
    }

    // ================= 尺寸标注固化 =================

    /** 把当前完整测量结果固化为图纸上的标注，返回是否成功。 */
    public boolean pinMeasurement() {
        if (!hasCompleteResult()) return false;
        DimNote d = new DimNote();
        if (measureKind == MeasureMode.RADIUS && curCircle != null) {
            // 半径固化画「圆心→圆周」，比只画一个点有意义
            d.pts = new float[]{curCircle.cx, curCircle.cy,
                    curCircle.cx + curCircle.r, curCircle.cy};
        } else {
            d.pts = flatPts();
        }
        d.text = measureKind.label + " " + lastMain;
        d.time = System.currentTimeMillis();
        dimNotes.add(d);
        invalidateScene();
        return true;
    }

    public int dimCount() { return dimNotes.size(); }

    /**
     * v1.13.0：屏幕点命中的固化标注下标（未命中返回 -1）。
     * 命中范围取「文本附近」与「标注折线附近」的较小距离，阈值随屏幕密度。
     */
    public int dimAt(float sx, float sy) {
        if (dimNotes.isEmpty()) return -1;
        final float tol = 36f * getResources().getDisplayMetrics().density;
        float best = Float.MAX_VALUE;
        int hit = -1;
        for (int i = 0; i < dimNotes.size(); i++) {
            DimNote d = dimNotes.get(i);
            if (d.pts == null || d.pts.length < 4) continue;
            float[] p = d.pts.clone();
            drawMatrix.mapPoints(p);
            int n = p.length / 2;
            // 文本锚点：最后一条边的中点上方 34px（与 drawDims 保持一致）
            float mx = (p[(n - 2) * 2] + p[(n - 1) * 2]) / 2f;
            float my = (p[(n - 2) * 2 + 1] + p[(n - 1) * 2 + 1]) / 2f - 34f;
            float dt = (float) Math.hypot(sx - mx, sy - my);
            if (dt < best) { best = dt; hit = i; }
            for (int k = 0; k + 1 < n; k++) {
                float dd = distToSeg(sx, sy, p[k * 2], p[k * 2 + 1],
                        p[k * 2 + 2], p[k * 2 + 3]);
                if (dd < best) { best = dd; hit = i; }
            }
        }
        return best <= tol ? hit : -1;
    }

    /** 固化标注的文本（列表 / 确认框展示用）。 */
    public String dimText(int i) {
        if (i < 0 || i >= dimNotes.size()) return "";
        return dimNotes.get(i).text;
    }

    /** 删除一条固化标注；返回是否删掉。 */
    public boolean removeDim(int i) {
        if (i < 0 || i >= dimNotes.size()) return false;
        dimNotes.remove(i);
        invalidateScene();
        return true;
    }

    private static float distToSeg(float px, float py, float x1, float y1, float x2, float y2) {
        float dx = x2 - x1, dy = y2 - y1;
        float len2 = dx * dx + dy * dy;
        if (len2 < 1e-9f) return (float) Math.hypot(px - x1, py - y1);
        float t = ((px - x1) * dx + (py - y1) * dy) / len2;
        t = Math.max(0f, Math.min(1f, t));
        return (float) Math.hypot(px - (x1 + t * dx), py - (y1 + t * dy));
    }

    public void clearDims() {
        if (dimNotes.isEmpty()) return;
        dimNotes.clear();
        invalidateScene();
    }

    public String dimsToJson() {
        org.json.JSONArray arr = new org.json.JSONArray();
        for (DimNote d : dimNotes) {
            org.json.JSONObject o = new org.json.JSONObject();
            try {
                o.put("s", d.text);
                o.put("t", d.time);
                org.json.JSONArray a = new org.json.JSONArray();
                for (float v : d.pts) a.put((double) v);
                o.put("p", a);
                arr.put(o);
            } catch (Exception ignored) { }
        }
        return arr.toString();
    }

    public void loadDimsJson(String json) {
        dimNotes.clear();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(json == null || json.isEmpty() ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                DimNote d = new DimNote();
                d.text = o.optString("s", "");
                d.time = o.optLong("t", 0L);
                org.json.JSONArray a = o.optJSONArray("p");
                if (a != null && a.length() >= 4 && a.length() % 2 == 0) {
                    d.pts = new float[a.length()];
                    for (int k = 0; k < a.length(); k++) d.pts[k] = (float) a.optDouble(k, 0.0);
                    dimNotes.add(d);
                }
            }
        } catch (Exception ignored) { }
        invalidateScene();
    }

    // ================= 显示单位换算 =================

    /**
     * 选择显示单位："" = 图纸/标定原始单位；mm/cm/m/in = 在当前标定基础上换算。
     * 面积按因子平方换算；下次启动由 Activity 恢复。
     */
    public void setDisplayUnit(String u) {
        if (u == null) u = "";
        u = u.trim();
        double target = unitToMm(u);
        if (u.isEmpty() || target <= 0) {
            displayUnit = "";
            unitFactor = 1.0;
        } else {
            double actualMm = unitToMm(unitSuffix());
            unitFactor = actualMm / target;
            displayUnit = u;
        }
        notifyMeasure();
        invalidateScene();
    }

    public String getDisplayUnit() { return displayUnit; }

    /** 单位名 → 毫米；未知（px/图纸原始单位）按 1mm 处理。 */
    private static double unitToMm(String u) {
        double k = unitToMmOrZero(u);
        return k > 0 ? k : 1.0;
    }

    /** 单位名 → 毫米；未知返回 0（1:1 打印要靠它判断能不能换算）。 */
    private static double unitToMmOrZero(String u) {
        if (u == null) return 0;
        u = u.trim().toLowerCase(Locale.US);
        if (u.isEmpty()) return 0;
        if (u.equals("mm") || u.equals("毫米")) return 1.0;
        if (u.equals("cm") || u.equals("厘米")) return 10.0;
        if (u.equals("m") || u.equals("米")) return 1000.0;
        if (u.equals("in") || u.equals("inch") || u.equals("英寸") || u.equals("\"")) return 25.4;
        return 0;
    }

    private void drawMeasureOverlay(Canvas canvas) {
        int n = measurePts.size();
        if (n == 0) return;
        if (orthoSnap && (measureKind == MeasureMode.FREE || measureKind == MeasureMode.AREA
                || measureKind == MeasureMode.ARC)) {
            float[] lp = {measurePts.get(n - 1)[0], measurePts.get(n - 1)[1]};
            drawMatrix.mapPoints(lp);
            float len = Math.max(getWidth(), getHeight());
            orthoPaint.setStrokeWidth(1.2f);
            canvas.drawLine(lp[0] - len, lp[1], lp[0] + len, lp[1], orthoPaint);
            canvas.drawLine(lp[0], lp[1] - len, lp[0], lp[1] + len, orthoPaint);
        }
        float[] screen = new float[n * 2];
        for (int i = 0; i < n; i++) {
            float[] p = {measurePts.get(i)[0], measurePts.get(i)[1]};
            drawMatrix.mapPoints(p);
            screen[2 * i] = p[0]; screen[2 * i + 1] = p[1];
        }
        float[] xy = flatPts();
        switch (measureKind) {
            case HORIZONTAL:
            case VERTICAL:
                if (n >= 2) drawAligned(canvas, screen, xy,
                        measureKind == MeasureMode.HORIZONTAL);
                break;
            case ANGLE:
                if (n >= 3) drawAngle(canvas, screen, xy);
                break;
            case ARC:
                if (n >= 3) drawArc(canvas, screen, xy);
                break;
            case AREA:
                if (n >= 3) drawArea(canvas, screen, xy);
                break;
            case COORD:
                drawCoord(canvas, screen, xy);
                break;
            case RADIUS:
                drawCircleMeasure(canvas);
                break;
            case FREE:
            default:
                drawFree(canvas, screen, xy, n);
                break;
        }
        // 端点统一画在最上层；角度模式的顶点用另一种颜色强调
        if (measureKind == MeasureMode.RADIUS) return;   // 圆心已由 drawCircleMeasure 画好
        for (int i = 0; i < n; i++) {
            boolean vertex = (measureKind == MeasureMode.ANGLE && i == 1);
            canvas.drawCircle(screen[2 * i], screen[2 * i + 1], vertex ? 9f : 7f,
                    vertex ? measureVertexPaint : measureDotPaint);
        }
    }

    /** 坐标模式：在该点画十字与 X/Y 读数。 */
    private void drawCoord(Canvas canvas, float[] s, float[] xy) {
        if (s.length < 2) return;
        float x = s[0], y = s[1], a = 16f;
        canvas.drawLine(x - a, y, x + a, y, measureLinePaint);
        canvas.drawLine(x, y - a, x, y + a, measureLinePaint);
        String label = String.format(Locale.US, "X %.2f  Y %.2f %s",
                L(xy[0]), L(xy[1]), unitSuffix());
        drawMeasureLabel(canvas, label, x + 14f, y - 14f);
    }

    /** 自由长度：逐段连线并标出每段长度。 */
    private void drawFree(Canvas canvas, float[] s, float[] xy, int n) {
        String u = unitSuffix();
        for (int i = 1; i < n; i++) {
            canvas.drawLine(s[2 * (i - 1)], s[2 * (i - 1) + 1],
                    s[2 * i], s[2 * i + 1], measureLinePaint);
            drawMeasureLabel(canvas, String.format(Locale.US, "%.2f %s",
                            L(Measure2D.distance(xy, i - 1, i)), u),
                    (s[2 * (i - 1)] + s[2 * i]) / 2f + 10f,
                    (s[2 * (i - 1) + 1] + s[2 * i + 1]) / 2f - 12f);
        }
    }

    /** 水平 / 竖直长度：只画投影后的尺寸线，第二点到投影点用虚线引导。 */
    private void drawAligned(Canvas canvas, float[] s, float[] xy, boolean horiz) {
        float ax = s[0], ay = s[1], bx = s[2], by = s[3];
        float qx = horiz ? bx : ax, qy = horiz ? ay : by;
        canvas.drawLine(ax, ay, qx, qy, measureLinePaint);
        canvas.drawLine(bx, by, qx, qy, measureGuidePaint);
        float cap = 9f;
        if (horiz) {
            canvas.drawLine(ax, ay - cap, ax, ay + cap, measureLinePaint);
            canvas.drawLine(qx, qy - cap, qx, qy + cap, measureLinePaint);
        } else {
            canvas.drawLine(ax - cap, ay, ax + cap, ay, measureLinePaint);
            canvas.drawLine(qx - cap, qy, qx + cap, qy, measureLinePaint);
        }
        double v = horiz ? Measure2D.horizontal(xy) : Measure2D.vertical(xy);
        drawMeasureLabel(canvas, String.format(Locale.US, "%s %.2f %s",
                        horiz ? "水平" : "竖直", L(v), unitSuffix()),
                (ax + qx) / 2f + 10f, (ay + qy) / 2f - 12f);
    }

    /** 角度：两条射线 + 顶点处的圆弧标记 + 夹角数值。 */
    private void drawAngle(Canvas canvas, float[] s, float[] xy) {
        float vx = s[2], vy = s[3];
        canvas.drawLine(s[0], s[1], vx, vy, measureLinePaint);
        canvas.drawLine(vx, vy, s[4], s[5], measureLinePaint);
        double a1 = Math.atan2(s[1] - vy, s[0] - vx);
        double a2 = Math.atan2(s[5] - vy, s[4] - vx);
        double sweep = a2 - a1;
        while (sweep > Math.PI) sweep -= 2 * Math.PI;
        while (sweep < -Math.PI) sweep += 2 * Math.PI;
        double l1 = Math.hypot(s[0] - vx, s[1] - vy);
        double l2 = Math.hypot(s[4] - vx, s[5] - vy);
        double rr = Math.max(24f, Math.min(l1, l2) * 0.32);
        measurePath.reset();
        for (int i = 0; i <= 24; i++) {
            double a = a1 + sweep * i / 24.0;
            float px = (float) (vx + rr * Math.cos(a));
            float py = (float) (vy + rr * Math.sin(a));
            if (i == 0) measurePath.moveTo(px, py); else measurePath.lineTo(px, py);
        }
        canvas.drawPath(measurePath, measureArcPaint);
        double ang = Measure2D.angleAt(xy);
        String label = Double.isNaN(ang) ? "角度无效"
                : String.format(Locale.US, "%.2f°", ang);
        double am = a1 + sweep / 2.0;
        drawMeasureLabel(canvas, label,
                (float) (vx + (rr + 26) * Math.cos(am)),
                (float) (vy + (rr + 26) * Math.sin(am)));
    }

    /** 弧长：三点外接圆弧线 + 圆心十字 + 半径虚线 + 弧长/半径标签。 */
    private void drawArc(Canvas canvas, float[] s, float[] xy) {
        Measure2D.Arc arc = Measure2D.arc(xy);
        if (arc == null) {
            canvas.drawLine(s[0], s[1], s[2], s[3], measureLinePaint);
            canvas.drawLine(s[2], s[3], s[4], s[5], measureLinePaint);
            drawMeasureLabel(canvas, "三点共线，无法定圆弧",
                    (s[0] + s[4]) / 2f + 10f, (s[1] + s[5]) / 2f - 12f);
            return;
        }
        float[] poly = Measure2D.sampleArc(arc, 72);   // 图纸坐标
        drawMatrix.mapPoints(poly);                    // 原地映射到屏幕
        measurePath.reset();
        measurePath.moveTo(poly[0], poly[1]);
        for (int i = 1; i < poly.length / 2; i++)
            measurePath.lineTo(poly[2 * i], poly[2 * i + 1]);
        canvas.drawPath(measurePath, measureArcPaint);

        float[] c = {(float) arc.cx, (float) arc.cy};
        drawMatrix.mapPoints(c);
        canvas.drawLine(c[0] - 9, c[1], c[0] + 9, c[1], measureGuidePaint);
        canvas.drawLine(c[0], c[1] - 9, c[0], c[1] + 9, measureGuidePaint);
        canvas.drawLine(c[0], c[1], s[0], s[1], measureGuidePaint);
        canvas.drawLine(c[0], c[1], s[4], s[5], measureGuidePaint);

        double mid = arc.startAngle + arc.sweep / 2.0;
        float[] mp = {(float) (arc.cx + arc.radius * 1.12 * Math.cos(mid)),
                (float) (arc.cy + arc.radius * 1.12 * Math.sin(mid))};
        drawMatrix.mapPoints(mp);
        drawMeasureLabel(canvas, String.format(Locale.US,
                        "弧长 %.2f %s · R %.2f", L(arc.length), unitSuffix(), L(arc.radius)),
                mp[0], mp[1]);
    }

    /** 半径/直径：高亮整段圆（弧）+ 圆心十字 + 半径引线 + R/Ø 标签。 */
    private void drawCircleMeasure(Canvas canvas) {
        CircleHit h = curCircle;
        if (h == null || h.pts == null || h.pts.length < 4) return;
        float[] s = new float[h.pts.length];
        System.arraycopy(h.pts, 0, s, 0, h.pts.length);
        drawMatrix.mapPoints(s);
        measurePath.reset();
        measurePath.moveTo(s[0], s[1]);
        for (int i = 1; i < s.length / 2; i++) measurePath.lineTo(s[2 * i], s[2 * i + 1]);
        if (!h.arc) measurePath.close();
        canvas.drawPath(measurePath, measureArcPaint);

        float[] c = {h.cx, h.cy};
        float[] e = {h.cx + h.r, h.cy};
        float[] pe = new float[4];
        drawMatrix.mapPoints(c);
        System.arraycopy(e, 0, pe, 0, 2);
        drawMatrix.mapPoints(pe);
        canvas.drawLine(c[0] - 10, c[1], c[0] + 10, c[1], measureGuidePaint);
        canvas.drawLine(c[0], c[1] - 10, c[0], c[1] + 10, measureGuidePaint);
        canvas.drawLine(c[0], c[1], pe[0], pe[1], measureLinePaint);

        String label = String.format(Locale.US, "R %.2f · Ø %.2f %s",
                L(h.r), L(2 * h.r), unitSuffix());
        float lx = pe[0] + 12f, ly = pe[1] - 12f;
        float w = measureTxtPaint.measureText(label);
        if (lx + w > getWidth() - 8) lx = pe[0] - w - 16f;
        drawMeasureLabel(canvas, label, lx, Math.max(40f, ly));
    }

    /** 面积：半透明填充闭合边界（直线段 + 真实圆弧段），标签放在顶点平均位置。 */
    private void drawArea(Canvas canvas, float[] s, float[] xy) {
        int n = s.length / 2;
        measurePath.reset();
        measurePath.moveTo(s[0], s[1]);
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            Measure2D.ArcSeg seg = Measure2D.arcAt(areaArcs, i, n);
            if (seg != null && seg.arc != null) {
                // 按真实圆弧采样后经视图矩阵变换，画出曲线边界而非折线弦
                float[] pts = Measure2D.sampleArc(seg.arc, 24);
                drawMatrix.mapPoints(pts);
                for (int k = 1; k < pts.length / 2; k++) {
                    measurePath.lineTo(pts[2 * k], pts[2 * k + 1]);
                }
            } else {
                measurePath.lineTo(s[2 * j], s[2 * j + 1]);
            }
        }
        measurePath.close();
        canvas.drawPath(measurePath, measureFillPaint);
        canvas.drawPath(measurePath, measureLinePaint);
        float[] c = Measure2D.centroid(xy);
        drawMatrix.mapPoints(c);
        String label = String.format(Locale.US,
                "面积 %.2f %s\n周长 %.2f %s",
                scaledAreaTotal(Measure2D.boundaryArea(xy, areaArcs)), areaUnit(),
                L(Measure2D.boundaryPerimeter(xy, areaArcs)), unitSuffix());
        drawMultiLineLabel(canvas, label, c[0], c[1]);
    }

    private void drawMeasureLabel(Canvas canvas, String s, float x, float y) {
        float w = measureTxtPaint.measureText(s);
        canvas.drawRoundRect(x - 6f, y - 28f, x + w + 8f, y + 8f, 6f, 6f, measureBgPaint);
        canvas.drawText(s, x, y, measureTxtPaint);
    }

    /** 固化的尺寸标注：青色折线 + 端点圆点 + 末段中点上方水平文本。 */
    private void drawDims(Canvas canvas) {
        if (dimNotes.isEmpty()) return;
        dimLinePaint.setColor(0xFF4DD0E1);
        dimLinePaint.setStrokeWidth(2f);
        dimDotPaint.setColor(0xFF4DD0E1);
        for (int i = 0; i < dimNotes.size(); i++) {
            DimNote d = dimNotes.get(i);
            if (d.pts == null || d.pts.length < 4) continue;
            float[] s = d.pts.clone();
            drawMatrix.mapPoints(s);
            int n = s.length / 2;
            tmpPath.reset();
            tmpPath.moveTo(s[0], s[1]);
            for (int k = 1; k < n; k++) tmpPath.lineTo(s[k * 2], s[k * 2 + 1]);
            canvas.drawPath(tmpPath, dimLinePaint);
            for (int k = 0; k < n; k++) canvas.drawCircle(s[k * 2], s[k * 2 + 1], 4f, dimDotPaint);
            float mx = (s[(n - 2) * 2] + s[(n - 1) * 2]) / 2f;
            float my = (s[(n - 2) * 2 + 1] + s[(n - 1) * 2 + 1]) / 2f - 34f;
            drawMeasureLabel(canvas, d.text, mx - measureTxtPaint.measureText(d.text) / 2f, my);
        }
    }

    /** 图纸统计信息（信息面板用）。 */
    /** 标题栏识别（图名 / 图号 / 比例 / 材料…）；识别不到返回空串。 */
    public String titleBlockText() {
        return TitleBlock.from(result).describe();
    }

    public String drawingStats(String fileName) {
        StringBuilder sb = new StringBuilder();
        int ents = 0, texts = 0;
        java.util.TreeSet<String> layers = new java.util.TreeSet<>();
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        if (result != null && result.entities != null) {
            for (DxfParser.Entity en : result.entities) {
                if (en.isText) texts++;
                layers.add(en.layer == null || en.layer.isEmpty() ? "0" : en.layer);
                if (en.pts != null && en.pts.length >= 4) {
                    ents++;
                    for (int k = 0; k < en.pts.length / 2; k++) {
                        minX = Math.min(minX, en.pts[k * 2]);
                        maxX = Math.max(maxX, en.pts[k * 2]);
                        minY = Math.min(minY, en.pts[k * 2 + 1]);
                        maxY = Math.max(maxY, en.pts[k * 2 + 1]);
                    }
                }
            }
        }
        sb.append("文件：").append(fileName == null ? "-" : fileName).append("\n");
        sb.append("图元：").append(ents).append(" 个 · 文字 ").append(texts)
                .append(" 处 · 图层 ").append(layers.size()).append(" 个\n");
        if (minX <= maxX) {
            sb.append(String.format(Locale.US, "图形范围：%.2f × %.2f %s%n",
                    L(maxX - minX), L(maxY - minY), unitSuffix()));
            sb.append(String.format(Locale.US, "　　（图纸坐标 %.2f,%.2f → %.2f,%.2f）%n",
                    minX, minY, maxX, maxY));
        }
        sb.append("单位：").append(unitSuffix())
                .append(displayUnit.isEmpty() ? "（原始）" : "（显示换算 " + displayUnit + "）").append("\n");
        sb.append("批注：").append(annotationOverlay != null ? annotationOverlay.size() : 0)
                .append(" 条 · 固化尺寸 ").append(dimNotes.size()).append(" 处");
        return sb.toString();
    }

    /** 两行标签，背景按最宽一行自适应。 */
    private void drawMultiLineLabel(Canvas canvas, String s, float cx, float cy) {
        String[] lines = s.split("\n", -1);
        float w = 0;
        for (String l : lines) w = Math.max(w, measureTxtPaint.measureText(l));
        final float lh = 30f;
        float x = cx - w / 2f - 8f;
        float y = cy - lines.length * lh / 2f - 22f;
        canvas.drawRoundRect(x, y, x + w + 16f, y + lines.length * lh + 10f,
                6f, 6f, measureBgPaint);
        for (int i = 0; i < lines.length; i++)
            canvas.drawText(lines[i], x + 8f, y + 26f + i * lh, measureTxtPaint);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (cacheBmp != null && cacheCanvas != null) {
            if (cacheDirty) {
                drawScene(cacheCanvas);
                baseMatrix.set(viewMatrix);
                baseValid = true;
                viewMatrix.getValues(matVals);
                baseScale = Math.abs(matVals[Matrix.MSCALE_X]);
                if (baseScale < 1e-9f) baseScale = 1f;
                panAccumX = 0f; panAccumY = 0f;
                cacheDirty = false;
            }
            if (interacting && baseValid && computeDelta()) {
                // 手势进行中：只做一次位图变换，不触碰任何矢量图元
                canvas.drawColor(display.effectiveBg());
                canvas.drawBitmap(cacheBmp, deltaMatrix, bitmapPaint);
            } else {
                canvas.drawBitmap(cacheBmp, 0f, 0f, null);
            }
            // 放大镜源帧始终指向最新缓存（Bitmap 对象复用）
            if (magnifier != null && magnifier.isActive()) magnifier.setFrame(cacheBmp, 0, 0);
        } else {
            drawScene(canvas);
        }
    }

    /**
     * delta = viewMatrix * inverse(baseMatrix)：把缓存像素映射到当前视图位置。
     * 直接按 2x3 仿射矩阵数值计算，避免依赖 Matrix.pre/postConcat 的乘法顺序歧义。
     * getValues 顺序：[sx, kx, tx, ky, sy, ty, p0, p1, p2]，即
     * x' = sx*x + kx*y + tx；y' = ky*x + sy*y + ty。
     */
    private boolean computeDelta() {
        baseMatrix.getValues(baseVals);
        viewMatrix.getValues(viewVals);
        float ba = baseVals[0], bk = baseVals[1], bt = baseVals[2];
        float bky = baseVals[3], bs = baseVals[4], bty = baseVals[5];
        float det = ba * bs - bk * bky;
        if (Math.abs(det) < 1e-12f) return false;
        // inverse(base) 的线性部分与平移部分
        float ia = bs / det, ik = -bk / det, iky = -bky / det, is = ba / det;
        float it = -(ia * bt + ik * bty), ity = -(iky * bt + is * bty);
        float va = viewVals[0], vk = viewVals[1], vt = viewVals[2];
        float vky = viewVals[3], vs = viewVals[4], vty = viewVals[5];
        deltaVals[0] = va * ia + vk * iky;
        deltaVals[1] = va * ik + vk * is;
        deltaVals[2] = va * it + vk * ity + vt;
        deltaVals[3] = vky * ia + vs * iky;
        deltaVals[4] = vky * ik + vs * is;
        deltaVals[5] = vky * it + vs * ity + vty;
        deltaVals[6] = 0f; deltaVals[7] = 0f; deltaVals[8] = 1f;
        deltaMatrix.setValues(deltaVals);
        return true;
    }

    private void drawScene(Canvas canvas) {
        canvas.drawColor(display.effectiveBg());
        if (result == null || !result.hasGeom) return;
        drawMatrix.set(viewMatrix);
        if (pageBmp != null) {
            // v1.26.3：页缓存 LRU 可能已回收该位图；drawBitmap 用到已回收的 Bitmap 会抛
            // "Canvas: trying to use a recycled bitmap" 直接崩溃退出（表现为打开后闪退回来源App）。
            if (pageBmp.isRecycled()) return;
            // PDF 页 / 扫描图：直接把位图按视图矩阵绘制，测量叠加层仍走同一套变换
            canvas.drawBitmap(pageBmp, drawMatrix, bitmapPaint);
            if (!printing) {
                drawMeasureOverlay(canvas);
                drawDims(canvas);
                drawSearchHits(canvas);
            }
            return;
        }
        drawMatrix.getValues(matVals);
        float scale = Math.abs(matVals[Matrix.MSCALE_X]);
        if (scale < 1e-9f) return;
        // 视图旋转角（双指旋转/摆正后文字需跟随；Y 翻转已在矩阵里，直接取方向角）
        float viewDeg = (float) Math.toDegrees(
                Math.atan2(matVals[Matrix.MSKEW_Y], matVals[Matrix.MSCALE_X]));
        int vw = renderW > 0 ? renderW : getWidth();
        int vh = renderH > 0 ? renderH : getHeight();

        List<DxfParser.Entity> list = result.entities;
        // v1.11.0：超大图纸按空间分块取「视口内图元」，不再每帧遍历全部实体。
        // 索引未就绪（刚打开/正在后台构建）时回退全量遍历，行为与旧版一致。
        EntityGrid grid = entityGrid;
        int[] ids = null;
        int total = list.size();
        if (grid != null && grid.total() == list.size()) {
            float[] corners = {0f, 0f, vw, 0f, 0f, vh, vw, vh};
            invMatrix.set(viewMatrix);
            if (invMatrix.invert(invMatrix)) {
                invMatrix.mapPoints(corners);
                float x0 = Math.min(Math.min(corners[0], corners[2]), Math.min(corners[4], corners[6]));
                float x1 = Math.max(Math.max(corners[0], corners[2]), Math.max(corners[4], corners[6]));
                float y0 = Math.min(Math.min(corners[1], corners[3]), Math.min(corners[5], corners[7]));
                float y1 = Math.max(Math.max(corners[1], corners[3]), Math.max(corners[5], corners[7]));
                // 屏幕外 64px 内的图元仍要参与（线宽 / 端点圆点会露出边缘）
                float pad = 64f / scale;
                ids = grid.query(x0 - pad, y0 - pad, x1 + pad, y1 + pad);
                total = grid.lastCount();
            }
        }
        for (int k = 0; k < total; k++) {
            int i = ids != null ? ids[k] : k;
            DxfParser.Entity en = list.get(i);
            if (!isLayerVisible(en.layer == null ? "0" : en.layer)) continue;
            int col = display.effectiveColor(en.color);
            linePaint.setColor(col);
            if (en.isText) {
                drawText(canvas, en, scale, vw, vh, col, viewDeg);
            } else if (en.isPoint) {
                tmpPts[0] = en.px; tmpPts[1] = en.py;
                drawMatrix.mapPoints(tmpPts);
                if (tmpPts[0] < -8f || tmpPts[0] > vw + 8f
                        || tmpPts[1] < -8f || tmpPts[1] > vh + 8f) continue;
                fillPaint.setColor(col);
                canvas.drawCircle(tmpPts[0], tmpPts[1], 3f, fillPaint);
            } else if (en.pts != null) {
                drawPolyline(canvas, en, scale, vw, vh, col);
            }
        }
        if (!printing) {
            drawMeasureOverlay(canvas);
            drawDims(canvas);
            drawSearchHits(canvas);
            drawStatHighlight(canvas, vw, vh);
            drawDiff(canvas, vw, vh);
        }
    }

    /**
     * v1.12.0 批量图框打印：把图纸上的一段矩形区域渲染成位图。
     *
     * <p>复用同一套绘制管线（含分块索引、图层开关、线宽 / 颜色），只是把视口换成给定区域，
     * 打印件里不画测量标注与高亮，保证输出干净。
     *
     * @param doc 图纸坐标区域 [x0,y0,x1,y1]
     */
    public Bitmap renderRegion(float x0, float y0, float x1, float y1, int outW, int outH) {
        if (outW <= 0 || outH <= 0 || result == null) return null;
        float w = Math.max(x1 - x0, 1e-6f), h = Math.max(y1 - y0, 1e-6f);
        Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Matrix saved = new Matrix(viewMatrix);
        int sw = renderW, sh = renderH;
        boolean sp = printing;
        try {
            printing = true;
            renderW = outW;
            renderH = outH;
            float k = Math.min(outW / w, outH / h);
            viewMatrix.reset();
            viewMatrix.postTranslate(-(x0 + x1) / 2f, -(y0 + y1) / 2f);
            viewMatrix.postScale(k, pageBmp != null ? k : -k);
            viewMatrix.postTranslate(outW / 2f, outH / 2f);
            drawScene(c);
        } catch (Throwable t) {
            bmp.recycle();
            return null;
        } finally {
            printing = sp;
            renderW = sw;
            renderH = sh;
            viewMatrix.set(saved);
        }
        return bmp;
    }

    /** v1.8.0：统计分组高亮——选中组的每个图元中心画琥珀圆环。 */
    private void drawStatHighlight(Canvas canvas, int vw, int vh) {
        if (statHighlight == null || statHighlight.length == 0
                || result == null || result.entities == null) return;
        statPaint.setStyle(Paint.Style.STROKE);
        statPaint.setStrokeWidth(2.5f);
        statPaint.setColor(0xFFFFB300);
        int drawn = 0;
        for (int idx : statHighlight) {
            if (idx < 0 || idx >= result.entities.size()) continue;
            float[] c = entityCenter(result.entities.get(idx));
            float[] s = {c[0], c[1]};
            drawMatrix.mapPoints(s);
            if (s[0] < -20 || s[0] > vw + 20 || s[1] < -20 || s[1] > vh + 20) continue;
            canvas.drawCircle(s[0], s[1], 12f, statPaint);
            if (++drawn >= 600) break;   // 大图纸上限，避免卡顿
        }
    }

    /** 图元包围盒中心（文字 / 点取自身位置）。 */
    private static float[] entityCenter(DxfParser.Entity e) {
        if (e == null) return new float[]{0, 0};
        if (e.isText) return new float[]{e.tx, e.ty};
        if (e.isPoint) return new float[]{e.px, e.py};
        if (e.pts == null || e.pts.length < 2) return new float[]{0, 0};
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = 0; i + 1 < e.pts.length; i += 2) {
            float x = e.pts[i], y = e.pts[i + 1];
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        return new float[]{(minX + maxX) / 2, (minY + maxY) / 2};
    }

    /** v1.8.0：图纸差异叠加——绿=新增、红=删除、琥珀=修改（旧/新各画一份）。 */
    private void drawDiff(Canvas canvas, int vw, int vh) {
        if (diffResult == null || diffResult.changes.isEmpty()) return;
        diffPaint.setStyle(Paint.Style.STROKE);
        diffPaint.setStrokeWidth(5f);
        diffPaint.setStrokeCap(Paint.Cap.ROUND);
        diffPaint.setStrokeJoin(Paint.Join.ROUND);
        for (DrawingDiff.Change c : diffResult.changes) {
            if (c.kind == DrawingDiff.ADDED) {
                if (diffShowAdd) drawDiffEntity(canvas, c.after, 0xFF4CAF50, vw, vh);
            } else if (c.kind == DrawingDiff.REMOVED) {
                if (diffShowDel) drawDiffEntity(canvas, c.before, 0xFFEF5350, vw, vh);
            } else if (diffShowMod) {
                drawDiffEntity(canvas, c.before, 0xFFFFB300, vw, vh);
                drawDiffEntity(canvas, c.after, 0xFFE040FB, vw, vh);
            }
        }
    }

    private void drawDiffEntity(Canvas canvas, DxfParser.Entity e, int color, int vw, int vh) {
        if (e == null) return;
        diffPaint.setColor(color);
        if (e.isText || e.isPoint || e.pts == null || e.pts.length < 4) {
            float[] c = entityCenter(e);
            float[] s = {c[0], c[1]};
            drawMatrix.mapPoints(s);
            if (s[0] < -30 || s[0] > vw + 30 || s[1] < -30 || s[1] > vh + 30) return;
            canvas.drawCircle(s[0], s[1], 9f, diffPaint);
            canvas.drawCircle(s[0], s[1], 19f, diffPaint);
            return;
        }
        int n = e.pts.length / 2;
        ensureMapBuf(n * 2);
        drawMatrix.mapPoints(mapBuf, 0, e.pts, 0, n);
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            float x = mapBuf[i * 2], y = mapBuf[i * 2 + 1];
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        if (maxX < -40 || minX > vw + 40 || maxY < -40 || minY > vh + 40) return;
        tmpPath.reset();
        tmpPath.moveTo(mapBuf[0], mapBuf[1]);
        for (int i = 1; i < n; i++) tmpPath.lineTo(mapBuf[i * 2], mapBuf[i * 2 + 1]);
        if (e.closed) tmpPath.close();
        canvas.drawPath(tmpPath, diffPaint);
    }

    /** 搜索命中：橙色圆环 + 中心点，随视图矩阵变换。 */
    private void drawSearchHits(Canvas canvas) {
        if (searchHits.isEmpty()) return;
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3f);
        ring.setColor(0xFFFF7043);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(0xFFFFAB91);
        for (float[] p : searchHits) {
            float[] s = {p[0], p[1]};
            drawMatrix.mapPoints(s);
            canvas.drawCircle(s[0], s[1], 18f, ring);
            canvas.drawCircle(s[0], s[1], 4f, dot);
        }
    }

    /** 复用一块足够大的缓冲区做坐标映射，避免每帧为每个图元分配数组触发 GC。 */
    private void ensureMapBuf(int floats) {
        if (mapBuf.length < floats) mapBuf = new float[floats];
    }

    private void drawPolyline(Canvas canvas, DxfParser.Entity en, float scale,
                              int vw, int vh, int col) {
        int n = en.pts.length / 2;
        if (n < 2) return;
        ensureMapBuf(n * 2);
        drawMatrix.mapPoints(mapBuf, 0, en.pts, 0, n);

        // 视口裁剪：完全在屏幕外的图元不构建 Path、不做描边
        final float margin = 48f;
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            float x = mapBuf[2 * i], y = mapBuf[2 * i + 1];
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        if (maxX < -margin || minX > vw + margin
                || maxY < -margin || minY > vh + margin) return;

        // LOD：样条/填充边界离散出的上万点，在屏幕上相邻点常不足 0.01px；
        // 按 0.75px 屏幕距离抽稀，强制保留首尾。亚像素级的折角本就不可见，
        // 对含高频抖动的密集点也不做方向保护（否则几乎每个点都会被判为"尖角"）。
        int m = 1;
        float keepX = mapBuf[0], keepY = mapBuf[1];
        final float minDist2 = 0.75f * 0.75f;
        for (int i = 1; i < n; i++) {
            float x = mapBuf[2 * i], y = mapBuf[2 * i + 1];
            float dx = x - keepX, dy = y - keepY;
            if (dx * dx + dy * dy >= minDist2 || i == n - 1) {
                mapBuf[2 * m] = x; mapBuf[2 * m + 1] = y;
                m++;
                keepX = x; keepY = y;
            }
        }
        if (m < 2) return;

        tmpPath.reset();
        tmpPath.moveTo(mapBuf[0], mapBuf[1]);
        for (int i = 1; i < m; i++) tmpPath.lineTo(mapBuf[2 * i], mapBuf[2 * i + 1]);
        if (en.closed) tmpPath.close();
        if (en.strokeWidth > 0) {
            linePaint.setStrokeWidth(Math.max(0.5f, en.strokeWidth * scale * display.lineWidthScale));
        } else {
            linePaint.setStrokeWidth(Math.max(0.6f, 1.2f / scale * display.lineWidthScale));
        }
        if (en.isFilled) {
            fillPaint.setColor(col);
            canvas.drawPath(tmpPath, fillPaint);
        }
        canvas.drawPath(tmpPath, linePaint);
    }

    private void drawText(Canvas canvas, DxfParser.Entity en, float scale,
                          int vw, int vh, int col, float viewDeg) {
        if (en.text == null || en.text.isEmpty()) return;
        tmpPts[0] = en.tx; tmpPts[1] = en.ty;
        drawMatrix.mapPoints(tmpPts);
        // 屏幕外文字直接跳过；超大字高钳制，避免极端缩放下绘制巨型文字拖慢整帧
        if (tmpPts[0] < -200f || tmpPts[0] > vw + 200f
                || tmpPts[1] < -200f || tmpPts[1] > vh + 200f) return;
        float size = en.theight * scale;
        if (size < 8f) size = 8f;
        if (size > 300f) size = 300f;
        int c = col;
        int rr = (c >> 16) & 0xFF, gg = (c >> 8) & 0xFF, bb = c & 0xFF;
        int lumBg = (display.effectiveBg() >> 16) & 0xFF;
        // 与背景亮度接近的文字自动提亮/压暗，保证可读
        if (Math.abs((rr * 299 + gg * 587 + bb * 114) / 1000 - lumBg) < 55) {
            c = lumBg < 128 ? 0xFFE0E0E0 : 0xFF202020;
        }
        textPaint.setColor(c);
        textPaint.setTextSize(size);
        switch (en.textAlign) {
            case 1: textPaint.setTextAlign(Paint.Align.CENTER); break;
            case 2: textPaint.setTextAlign(Paint.Align.RIGHT); break;
            default: textPaint.setTextAlign(Paint.Align.LEFT);
        }
        // 手工切行，避免每帧 String.split 正则产生大量临时对象
        String s = en.text;
        float lh = size * 1.25f;
        boolean rotated = Math.abs(viewDeg) > 0.01f;
        if (rotated) canvas.save();
        // 逐行绘制；旋转时整块文字（含行偏移）一起跟随视图角度
        int start = 0, line = 0;
        while (start <= s.length()) {
            int nl = s.indexOf('\n', start);
            int end = (nl < 0) ? s.length() : nl;
            if (end > start) {
                float ly = tmpPts[1] + line * lh;
                if (rotated) canvas.rotate(viewDeg, tmpPts[0], tmpPts[1]);
                canvas.drawText(s, start, end, tmpPts[0], ly, textPaint);
                if (rotated) canvas.rotate(-viewDeg, tmpPts[0], tmpPts[1]);
            }
            line++;
            if (nl < 0) break;
            start = nl + 1;
        }
        if (rotated) canvas.restore();
        textPaint.setTextAlign(Paint.Align.LEFT);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        pickCtl.onDetach();
        if (cacheBmp != null) { cacheBmp.recycle(); cacheBmp = null; }
    }
}
