package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.Matrix;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * 3D 模型查看：单指旋转、双指缩放；
 * 测量采用「长按 300ms + 放大镜 + 智能吸附 + BVH 遮挡剔除」拾取模型表面特征。
 *
 * 拾取查询在 GL 线程按帧执行（连续渲染下每帧最多一次），放大镜源帧用 glReadPixels
 * 只读取指尖附近 192×192 的小块，避免全屏回读拖慢帧率。
 *
 * 坐标统一：measurePts / 特征索引 / BVH 均使用「居中后的模型局部坐标」，
 * project() 直接用 proj*view*model 投影，避免旧版把世界坐标再乘一次 model 的双重变换。
 */
public class Model3DView extends GLSurfaceView {

    /** v1.13.0：爆炸图会额外拷一份顶点 + 法线，超过这个面数不启用（内存优先）。 */
    public static final int EXPLODE_MAX_TRIS = 150000;

    private final Renderer renderer = new Renderer();

    // ---------- 测量状态 ----------
    public interface MeasureListener { void onMeasureChanged(String main, String detail); }
    private final ArrayList<float[]> measurePts = new ArrayList<>(); // 模型局部坐标
    private volatile boolean measureMode = false;
    private boolean multiTouchUsed = false;
    private float downX, downY;
    private MeasureListener measureListener;
    private MeasureOverlay overlay;

    // ---------- 智能拾取 ----------
    private PickConfig config = new PickConfig();
    private volatile PickIndex pickIndex;
    private MagnifierOverlay magnifier;
    private volatile boolean picking = false;
    private volatile float pickX, pickY;
    private volatile boolean pickDirty = false;
    private volatile PickFeature.Result lastResult;
    private PickTouchController pickCtl;

    // ---------- 显示 / 测量模式 / 视图预设（v1.1.0） ----------
    private DrawSettings display3d = new DrawSettings();
    private MeshParser.Mesh currentMesh;
    /** v1.11.0：当前网格的性能档位（FULL / REDUCED / MINIMAL），由内存水位自动判定。 */
    private int lastLevel = Perf.FULL;
    /** v1.10.0：3D 差异对比态——对比着色时记住模型原色，退出时还原。 */
    private float[] diffBackupColors;
    private volatile boolean diffActive;
    /** 0=两点距离 1=坐标 2=三点夹角 3=累计折线长度 4=孔径 5=面距 6=壁厚
     *  7=孔距（轴线-轴线） 8=点面距 9=轴面距 10=体积/表面积 11=垂直距离
     *  12=点到线距离 13=任意方向垂直距离（三点定面）。 */
    private volatile int measureKind3D = 0;
    /** 居中后的顶点坐标（与拾取索引同一套局部坐标），供实体测量用。 */
    private float[] centeredPos;
    /** 模型包围半径，用于确定邻域大小。 */
    private float modelRadius = 1f;
    /** 网格代次：快速连续打开两个模型时，丢弃上一份网格的异步增强结果。 */
    private volatile int meshGen = 0;
    /** 最近一次拾取点的法线（孔径 / 壁厚 / 面距都要用）。 */
    private final float[] pickNormal = {0, 0, 1};
    /** 两点面距：第一点 / 第二点法线。 */
    private final float[] gapNormal1 = {0, 0, 1};
    private final float[] gapNormal2 = {0, 0, 1};
    /** 面距 / 点面距：聚合平面（面积加权，比单面片法线稳得多）。 */
    private volatile SolidMeasure.Plane facePlane1, facePlane2;
    /** 垂直段两端点（模型坐标）：[0..2]=第二拾取点，[3..5]=垂足（已截断到实体）。 */
    private volatile float[] perpModel = new float[0];
    // v1.12.0 分屏多视图：左上=当前视角，右上=前视，左下=顶视，右下=右视
    private volatile boolean splitMode = false;
    private int splitActiveQ = 0;

    /** v1.12.0 面周长：面轮廓结果与叠加层折线（模型坐标）。 */
    private volatile FaceOutline outline;
    private volatile float[] outlineLine = new float[0];
    private volatile String outlineHint = "";
    /** v1.14.0 多面面积：逐面累计的面积与提示。 */
    private final java.util.ArrayList<Float> multiAreas = new java.util.ArrayList<>();
    private volatile String multiHint = "";
    /** v1.14.0 多面面积：每面折线占用的 float 数（撤销时按它裁剪 outlineLine）。 */
    private final java.util.ArrayList<Integer> multiSegLen = new java.util.ArrayList<>();
    /** 拾取时的原始面片法线（聚合平面种子，旧兜底路径用）。 */
    private final float[] seedN1 = {0, 0, 1};
    private final float[] seedN2 = {0, 0, 1};
    /** v1.6.3：自动测厚——第一个面到最近对侧平行面的距离；NaN 表示未找到。 */
    private volatile float autoThickness = Float.NaN;
    /** v1.6.3：自动测厚的尺寸线两端点（模型坐标）：[0..2]=拾取点，[3..5]=对侧足点。 */
    private volatile float[] autoThickSeg = new float[0];
    /** v1.6.3：平面聚合用的自适应共面容差。 */
    private volatile float faceTol = 1e-3f;
    /** v1.6.3：孔径结果来源 0=孔壁拟合 1=端面识别（结果文案会注明）。 */
    private volatile int apertureSrc = 0;
    /** v1.6.3：面距拾取到曲面 / 找不到对侧面时的原因说明。 */
    private volatile String faceHint = "";
    /** v1.6.3：自动板厚的来源（空=平面法线 / 孔轴两端面）。 */
    private volatile String autoThickSrc = "";
    /** 孔径 / 壁厚结果。 */
    private volatile SolidMeasure.Cylinder aperture;
    private volatile float wallThickness = Float.NaN;
    private volatile String solidHint = "";
    /** 孔距 / 轴面距：第一拾取点拟合出的圆柱（[0] 第一个孔，[1] 第二个孔）。 */
    private final SolidMeasure.Cylinder[] axisPicks = new SolidMeasure.Cylinder[2];
    /** 体积 / 表面积：0 未算 1 计算中 2 已就绪（每个网格只算一次）。 */
    private volatile int volumeState = 0;
    private volatile double meshVolume = 0, meshArea = 0;
    /** 待应用的正交视图预设，-1 表示无。 */
    private volatile int pendingPreset = -1;

    // ---------- 剖面（类似 CAD Assistant：轴对齐剖切平面 + 位置滑块 + 填充盖） ----------
    private volatile boolean clipOn = false;
    private volatile int clipAxis = 0;      // 0=X 1=Y 2=Z（模型局部坐标）
    private volatile float clipPos = 0f;    // -1..1 × 模型半径
    private volatile boolean clipFlip = false;
    private volatile boolean clipCap = true;

    /** 设置剖面状态；参数在 UI 线程可变，GL 线程每帧读取快照。 */
    public void setClip(boolean on, int axis, float pos, boolean flip, boolean cap) {
        clipOn = on;
        clipAxis = Math.max(0, Math.min(2, axis));
        clipPos = Math.max(-1f, Math.min(1f, pos));
        clipFlip = flip;
        clipCap = cap;
    }

    public boolean isClipOn() { return clipOn; }
    public int getClipAxis() { return clipAxis; }
    public float getClipPos() { return clipPos; }
    public boolean isClipFlip() { return clipFlip; }
    public boolean isClipCap() { return clipCap; }

    public Model3DView(Context c) {
        super(c);
        setEGLContextClientVersion(2);
        // 显式要求 16 位深度 + 8 位模板缓冲：深度防止穿模，模板供剖面填充盖做差分计数
        setEGLConfigChooser(8, 8, 8, 8, 16, 8);
        setRenderer(renderer);
        setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        pickCtl = new PickTouchController(this, new PickTouchController.Listener() {
            @Override public void onPickStart(float x, float y) {
                picking = true;
                pickX = x; pickY = y;
                pickDirty = true;
                prevX = x; prevY = y;              // 重置旋转基准
                if (magnifier != null) { magnifier.show(); magnifier.update(x, y, cursorY(x, y), null); }
            }
            @Override public void onPickMove(float x, float y) {
                pickX = x; pickY = y;
                pickDirty = true;
                if (magnifier != null) magnifier.update(x, y, cursorY(x, y), null); // 立即跟随，不等 GL 结果
            }
            @Override public void onPickEnd(float x, float y) { finalPick(x, y); }
            @Override public void onPickCancel() { endPick(); }
            @Override public void onGestureReset() {
                startDist = 0;
                multiTouchUsed = false;
            }
        }, config);
    }

    /** 由 Activity 创建并加入布局的测量标注层。 */
    public MeasureOverlay createOverlay(Context c) {
        overlay = new MeasureOverlay(c);
        return overlay;
    }

    public void setMagnifierOverlay(MagnifierOverlay o) {
        magnifier = o;
        if (o != null) o.setConfig(config);
    }

    /** 就地同步：controller / overlay / GL 线程拾取共享同一个 config 对象。 */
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

    /** 3D 显示设置（背景色 / 线框）；设置对话框修改后立即保存并刷新。 */
    public void setDrawSettings(DrawSettings s) {
        if (s == null) return;
        s.clamp();
        display3d = s;
        requestRender();
    }

    public DrawSettings getDrawSettings() { return display3d; }

    public String getModelInfo() {
        return ModelInfo.report(currentMesh);
    }

    public void setMeasureKind3D(int k) {
        measureKind3D = Math.max(0, Math.min(17, k));
        clearMeasure();
        if (measureKind3D == 10) ensureVolume();
    }

    public int getMeasureKind3D() { return measureKind3D; }

    /** 正交视图预设：0 前 1 后 2 上 3 下 4 右 5 左 6 等轴测。 */
    public void setViewPreset(int p) {
        pendingPreset = Math.max(0, Math.min(6, p));
        queueEvent(new Runnable() {
            @Override public void run() { renderer.applyPendingPreset(); }
        });
    }

    /** 选取十字的屏幕 Y（实际拾取点在十字处，不在被手指盖住的指尖）。 */
    private float cursorY(float fx, float fy) {
        float inset = magnifier != null ? magnifier.getTopInset() : 0f;
        return MagnifierRenderer.cursorY(fx, fy, config.loupeRadius, inset, getHeight());
    }

    public void setMeasureMode(boolean on) {
        if (on && splitMode) setSplitView(false);   // 分屏下不测量：进入测量自动回单视图
        measureMode = on;
        pickCtl.setEnabled(on);
        if (!on) { clearMeasure(); endPick(); }
    }

    public boolean isMeasureMode() { return measureMode; }

    public void setMeasureListener(MeasureListener l) { measureListener = l; }

    /** v1.9.0：设置变更后让结果条立刻按新的公差 / 单位设置重算。 */
    public void refreshMeasure() { notifyMeasure(); }

    public void clearMeasure() {
        synchronized (measurePts) { measurePts.clear(); }
        solidGen++;              // 作废还在后台跑的孔径 / 壁厚结果
        aperture = null;
        wallThickness = Float.NaN;
        solidHint = "";
        axisPicks[0] = null;
        axisPicks[1] = null;
        facePlane1 = null;
        facePlane2 = null;
        perpModel = new float[0];
        outline = null;
        outlineLine = new float[0];
        outlineHint = "";
        multiAreas.clear();
        multiHint = "";
        circCyl = null;
        circLoop = new float[0];
        circLen = 0;
        circKind = "";
        circHint = "";
        profKind = "";
        profLoop = new float[0];
        profLen = 0;
        profHint = "";
        autoThickness = Float.NaN;
        autoThickSeg = new float[0];
        faceTol = 1e-3f;
        apertureSrc = 0;
        faceHint = "";
        autoThickSrc = "";
        notifyMeasure();
        if (overlay != null) overlay.setData(new float[0], new float[0], "");
    }

    /**
     * 撤销最后一个测量点（v1.6.6）。
     * 此前点错只能多按一次触发「新一轮」清空重取——不符合直觉；保留其余点，
     * 派生状态（拟合轴线 / 平面 / 垂直段）按剩余点数重算。
     */
    public void removeLastPoint() {
        synchronized (measurePts) {
            if (measurePts.isEmpty()) return;
            measurePts.remove(measurePts.size() - 1);
        }
        solidGen++;                  // 作废还在后台跑的拟合结果
        aperture = null;
        apertureSrc = 0;
        solidHint = "";
        wallThickness = Float.NaN;
        axisPicks[0] = null;
        axisPicks[1] = null;
        facePlane1 = null;
        facePlane2 = null;
        perpModel = new float[0];
        outline = null;
        outlineLine = new float[0];
        outlineHint = "";
        if (!multiAreas.isEmpty()) {          // 撤销点 = 撤最后一个面的累计
            multiAreas.remove(multiAreas.size() - 1);
            int cut = multiSegLen.isEmpty() ? 0 : multiSegLen.remove(multiSegLen.size() - 1);
            if (cut > 0 && outlineLine.length >= cut) {
                outlineLine = java.util.Arrays.copyOf(outlineLine, outlineLine.length - cut);
            }
            multiHint = multiAreas.isEmpty() ? "" : "已撤销最后一个面";
        }
        circCyl = null;                       // 圈长：撤销点即作废本次结果
        circLoop = new float[0];
        circLen = 0;
        circKind = "";
        circHint = "";
        profKind = "";                        // 胶条周长：撤销点同样作废
        profLoop = new float[0];
        profLen = 0;
        profHint = "";
        autoThickness = Float.NaN;
        autoThickSeg = new float[0];
        faceHint = "";
        autoThickSrc = "";
        float[] p1 = null, p2 = null;
        int sz;
        synchronized (measurePts) {
            sz = measurePts.size();
            if (sz >= 1) p1 = measurePts.get(0);
            if (sz >= 2) p2 = measurePts.get(1);
        }
        int kind = measureKind3D;
        if (kind == 5 || (kind == 8 && sz == 2)) computeFacePlanes();
        else if (kind == 7 || kind == 9) {
            if (p1 != null) computeAxisPick(0, p1);
            if (kind == 7 && p2 != null) computeAxisPick(1, p2);
        } else if (kind == 4 && sz == 1) {
            computeAperture(p1);
        } else if (kind == 11) {
            computeVerticalSeg();
        } else if (kind == 12 && sz >= 3) {
            computePointLineSeg();
        } else if (kind == 13 && sz >= 4) {
            computePlanePointSeg();
        }
        notifyMeasure();
    }

    // 旋转累积矩阵
    private final float[] rotAccum = new float[16];
    // v1.8.0：自动旋转演示（对标 eDrawings 动画演示）；手势操作时短暂暂停
    private volatile boolean autoRotate = false;
    private volatile long autoRotatePauseUntil = 0L;

    public void setAutoRotate(boolean on) {
        autoRotate = on;
        if (on) autoRotatePauseUntil = 0L;
    }

    public boolean isAutoRotate() { return autoRotate; }

    /** v1.12.0：2×2 分屏（左上当前视角 / 右上前视 / 左下顶视 / 右下右视），各格独立旋转缩放。 */
    public void setSplitView(boolean on) {
        final boolean f = on;
        splitMode = on;          // 同步置位：紧接的 buildSides() 才能读到新状态
        if (on && explodeT > 0.001f) {
            // 分屏与爆炸互斥：四格里再逐件平移，画面会糊成一团
            explodeT = 0f;
            queueEvent(new Runnable() {
                @Override public void run() { renderer.setExplodeT(0f); }
            });
        }
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setSplitView(f); }
        });
        if (on) {
            clearMeasure();
            pickCtl.setEnabled(false);
        } else {
            pickCtl.setEnabled(measureMode);
        }
    }

    public boolean isSplitView() { return splitMode; }

    // ---------------- v1.13.0 爆炸图 ----------------
    /** 当前爆炸程度 0..1；>0 时逐件分离绘制。 */
    private volatile float explodeT = 0f;
    /** 最近一次拆件结果（透明显示要按件重排缓冲，没开过爆炸时按需补建）。 */
    private AssemblyTree.Result explodeTree;

    /** 装配拆件结果变了才重建逐件缓冲（换模型会清空）。 */
    public void setExplodeTree(final AssemblyTree.Result tree) {
        if (tree == null || tree.parts.size() < 2) return;
        explodeTree = tree;
        final float r = modelRadius;
        queueEvent(new Runnable() {
            @Override public void run() { renderer.buildExplode(tree, r); }
        });
    }

    // ---------------- v1.14.0 零件透明 ----------------
    /** 当前透明件的零件序号（AssemblyTree.Part.index）。 */
    private final java.util.HashSet<Integer> partTrans = new java.util.HashSet<>();

    /** 把某件设为透明 / 恢复实心（index 来自装配树，从 1 开始）。 */
    public void setPartTransparent(int index, boolean on) {
        if (on) partTrans.add(index); else partTrans.remove(index);
        applyPartTrans();
    }

    /** 恢复全部实心。 */
    public void clearPartTransparent() {
        if (partTrans.isEmpty()) return;
        partTrans.clear();
        applyPartTrans();
    }

    public boolean isPartTransparent(int index) { return partTrans.contains(index); }

    public int transCount() { return partTrans.size(); }

    /** 把 UI 线程的透明集合同步到 GL 线程；逐件缓冲没建过时按需补建。 */
    private void applyPartTrans() {
        final java.util.HashSet<Integer> ids = new java.util.HashSet<>(partTrans);
        if (ids.isEmpty()) {
            queueEvent(new Runnable() {
                @Override public void run() { renderer.clearTransparency(); }
            });
            return;
        }
        if (renderer.isExplodeReady()) {
            queueEvent(new Runnable() {
                @Override public void run() { renderer.applyTransparency(ids); }
            });
        } else if (explodeTree != null) {
            final float r = modelRadius;
            final AssemblyTree.Result tree = explodeTree;
            queueEvent(new Runnable() {
                @Override public void run() {
                    renderer.buildExplode(tree, r);
                    renderer.applyTransparency(ids);
                }
            });
        }
    }

    // ---------------- v1.14.0 视点书签 ----------------
    /** 3 个书签槽位：旋转矩阵 + 缩放倍率，会话内有效。 */
    private final float[][] bookmarks = new float[3][];
    private final float[] bookmarkZoom = new float[3];

    /** 把当前视角存进槽位（0..2）。 */
    public void saveBookmark(int slot) {
        if (slot < 0 || slot >= bookmarks.length) return;
        float[] r = new float[16];
        synchronized (renderer.bookmarkSnap) { System.arraycopy(renderer.bookmarkSnap, 0, r, 0, 16); }
        bookmarks[slot] = r;
        bookmarkZoom[slot] = zoom;
    }

    public boolean hasBookmark(int slot) {
        return slot >= 0 && slot < bookmarks.length && bookmarks[slot] != null;
    }

    /** 恢复槽位视角；分屏时只作用于主视图。 */
    public void loadBookmark(final int slot) {
        if (!hasBookmark(slot)) return;
        zoom = bookmarkZoom[slot];
        final float[] r = bookmarks[slot];
        queueEvent(new Runnable() {
            @Override public void run() {
                System.arraycopy(r, 0, rotAccum, 0, 16);
                requestRender();
            }
        });
    }

    /** 清空槽位。 */
    public void clearBookmark(int slot) {
        if (slot >= 0 && slot < bookmarks.length) bookmarks[slot] = null;
    }

    /** 设置爆炸程度；开启时自动退出分屏与测量（逐件矩阵会让拾取对不上）。 */
    public void setExplode(float t) {
        final float f = Math.max(0f, Math.min(1f, t));
        explodeT = f;
        if (f > 0.001f) {
            if (splitMode) setSplitView(false);
            if (measureMode) {
                measureMode = false;
                pickCtl.setEnabled(false);
                clearMeasure();
            }
        }
        queueEvent(new Runnable() {
            @Override public void run() { renderer.setExplodeT(f); }
        });
    }

    public float getExplode() { return explodeT; }

    public boolean isExplode() { return explodeT > 0.001f; }

    /** 手指落在哪一格（0 左上 / 1 右上 / 2 左下 / 3 右下）。 */
    private int quadrantOf(float x, float y) {
        int w = getWidth(), h = getHeight();
        int col = x < w / 2f ? 0 : 1;
        int row = y < h / 2f ? 0 : 1;
        return row * 2 + col;
    }

    /** v1.12.0 装配树：只画这个零件的三角形；keep 为 null 恢复整机。
     *  v1.14.0：隔离显示与透明互斥（透明走逐件缓冲，隔离改的是整块缓冲），进入隔离先清透明。 */
    public void showPartMask(final boolean[] keep) {
        if (keep != null && !partTrans.isEmpty()) {
            partTrans.clear();
            queueEvent(new Runnable() {
                @Override public void run() { renderer.clearTransparency(); }
            });
        }
        queueEvent(new Runnable() {
            @Override public void run() { renderer.applyMask(keep); }
        });
        if (keep == null) restartEnhance();   // 过滤时丢掉的平滑法线 / 特征边重建
    }

    /** 重跑平滑法线与特征边（恢复整机显示后调用，参数与 setMesh 一致）。 */
    private void restartEnhance() {
        final MeshParser.Mesh m = currentMesh;
        final float[] pos = centeredPos;
        if (m == null || pos == null || m.normals == null) return;
        final int level = lastLevel;
        if (!Perf.smoothNormals(level) && !Perf.featureEdges(level)) return;
        final int gen = ++meshGen;
        final float[] raw = m.normals;
        new Thread(new Runnable() {
            @Override public void run() {
                float[] sm = null, ed = null;
                try {
                    if (Perf.smoothNormals(level))
                        sm = MeshEnhance.smoothNormals(pos, raw, 35f);
                    if (Perf.featureEdges(level))
                        ed = MeshEnhance.featureEdges(pos, raw, 25f);
                } catch (Throwable ignore) {
                    // 增强失败保持原样
                }
                final float[] fsm = sm, fed = ed;
                queueEvent(new Runnable() {
                    @Override public void run() {
                        if (gen != meshGen) return;
                        renderer.applyEnhance(fsm, fed);
                    }
                });
            }
        }, "mesh-enhance").start();
    }

    // 方向指示器：GL 线程每帧快照模型旋转矩阵，UI 线程读取绘制
    private final float[] rotSnapshot = new float[16];
    private volatile OrientationGizmo gizmo;
    private boolean gizmoPending = false;

    public void setOrientationGizmo(OrientationGizmo g) { gizmo = g; }

    /** 供指示器在 UI 线程取当前模型旋转矩阵快照。 */
    public void snapshotRotation(float[] out) {
        synchronized (rotSnapshot) { System.arraycopy(rotSnapshot, 0, out, 0, 16); }
    }
    private float prevX, prevY;
    private float startDist = 0, startZoom = 1;
    private volatile float zoom = 1f;

    /** 双击复位视图（v1.6.6：2D 已有双击复位，3D 缺失不符合直觉，补齐对称交互）。 */
    private final GestureDetector gestures = new GestureDetector(getContext(),
            new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDoubleTap(MotionEvent e) {
                    if (splitMode) {
                        final int q = quadrantOf(e.getX(), e.getY());
                        splitActiveQ = q;
                        queueEvent(new Runnable() {
                            @Override public void run() { renderer.resetQuadrant(q); }
                        });
                        Toast.makeText(getContext(), "已复位第 " + (q + 1) + " 格视角",
                                Toast.LENGTH_SHORT).show();
                    } else {
                        resetView();
                    }
                    return true;
                }
            });

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (pickCtl.onTouchEvent(e)) return true;   // 拾取模式独占
        gestures.onTouchEvent(e);                   // 双击复位（长按拾取已在上行被消费）
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                prevX = e.getX(); prevY = e.getY();
                downX = e.getX(); downY = e.getY();
                startDist = 0;
                multiTouchUsed = false;
                if (splitMode) splitActiveQ = quadrantOf(e.getX(), e.getY());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (e.getPointerCount() >= 2) {
                    startDist = spacing(e);
                    startZoom = zoom;
                    multiTouchUsed = true;
                    if (splitMode) {
                        final int q = splitActiveQ;
                        queueEvent(new Runnable() {
                            @Override public void run() { renderer.zoomQuadrantStart(q); }
                        });
                    }
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() >= 2 && startDist > 0) {
                    if (splitMode) {
                        final int q = splitActiveQ;
                        final float ratio = spacing(e) / startDist;
                        queueEvent(new Runnable() {
                            @Override public void run() { renderer.zoomQuadrant(q, ratio); }
                        });
                    } else {
                        zoom = clampZoom(startZoom * spacing(e) / startDist);
                    }
                } else {
                    float dx = e.getX() - prevX, dy = e.getY() - prevY;
                    prevX = e.getX(); prevY = e.getY();
                    if (Math.abs(dx) > 0.001f || Math.abs(dy) > 0.001f) {
                        final float fx = dx, fy = dy;
                        if (splitMode) {
                            final int q = splitActiveQ;
                            queueEvent(new Runnable() {
                                @Override public void run() { renderer.rotateQuadrant(q, fx, fy); }
                            });
                        } else {
                            queueEvent(new Runnable() {
                                @Override public void run() { renderer.rotateBy(fx, fy); }
                            });
                        }
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
                startDist = 0;
                multiTouchUsed = false;
                return true;
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                startDist = 0;
                multiTouchUsed = false;
                return true;
        }
        return true;
    }

    /** 松手时在 GL 线程做一次权威查询，保证锁定的是当前帧的最终结果。 */
    private void finalPick(final float x, final float y) {
        picking = false;
        pickDirty = false;
        final float cy = cursorY(x, y);   // 拾取点 = 选取十字位置
        queueEvent(new Runnable() {
            @Override public void run() {
                final PickFeature.Result r = renderer.pickFeature(x, cy);
                post(new Runnable() {
                    @Override public void run() { commitPick(r); }
                });
            }
        });
    }

    private void commitPick(PickFeature.Result r) {
        float[] p = null;
        float[] nrm = null;
        if (r != null) {
            if (r.best != null) {
                p = new float[]{r.best.x, r.best.y, r.best.z};
                nrm = new float[]{r.best.nx, r.best.ny, r.best.nz};
            } else if (r.fallback != null) {
                p = r.fallback;
            }
        }
        if (p == null) {
            Toast.makeText(getContext(), "未命中可见特征，请长按模型表面", Toast.LENGTH_SHORT).show();
        } else {
            // v1.6.6：锁定成功给一次触感反馈——此前取到点毫无反馈，用户不知道松手是否生效
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (nrm == null || (nrm[0] == 0 && nrm[1] == 0 && nrm[2] == 0)) {
                nrm = normalAt(p);        // 回退点没有面法线，取最近顶点的法线
            }
            System.arraycopy(nrm, 0, pickNormal, 0, 3);
            if (measureKind3D == 10) {    // 体积 / 表面积：无需取点
                notifyMeasure();
                endPick();
                return;
            }
            synchronized (measurePts) {
                int kind = measureKind3D;
                int max;
                if (kind == 12) max = 3;            // 点线距：2 点定线 + 1 待测点
                else if (kind == 13) max = 4;       // 任意垂距：3 点定面 + 1 待测点
                else if (kind == 15) max = 9999;    // 多面面积：点多少面都累计，撤销 / 清点才退
                else if (kind == 1 || kind == 6 || kind == 14 || kind == 16 || kind == 17) max = 1;
                else if (kind == 2) max = 3;
                else if (kind == 3) max = 12;
                else if (kind == 4 && aperture != null) max = 1;  // 已出孔径：点一下重新量
                else max = 2;                       // 4/7/9 允许第 2 点做「两点直读」兜底
                if (measurePts.size() >= max) {
                    measurePts.clear();
                    if (kind == 7) axisPicks[0] = null;
                    perpModel = new float[0];      // 新一轮：清掉上一轮的垂直段与平面
                    facePlane1 = null;
                    facePlane2 = null;
                    autoThickness = Float.NaN;
                    autoThickSeg = new float[0];
                    faceHint = "";
                    autoThickSrc = "";
                    aperture = null;
                    solidHint = "";
                    axisPicks[0] = null;
                    axisPicks[1] = null;
                }
                if (kind == 5 && measurePts.isEmpty()) {
                    System.arraycopy(nrm, 0, gapNormal1, 0, 3);
                    System.arraycopy(nrm, 0, seedN1, 0, 3);
                } else if (kind == 5 && measurePts.size() == 1) {
                    System.arraycopy(nrm, 0, gapNormal2, 0, 3);
                    System.arraycopy(nrm, 0, seedN2, 0, 3);
                } else if (kind == 8 && measurePts.isEmpty()) {
                    System.arraycopy(nrm, 0, gapNormal1, 0, 3);   // 第一点选面
                    System.arraycopy(nrm, 0, seedN1, 0, 3);
                }
                measurePts.add(p);
            }
            int sz;
            synchronized (measurePts) { sz = measurePts.size(); }
            if (measureKind3D == 4) {
                // 第一点仍走圆柱拟合；拟合失败时用户可再取一点直接读孔宽
                if (sz == 1) computeAperture(p);
            } else if (measureKind3D == 6) computeThickness(p, nrm);
            else if (measureKind3D == 7 || measureKind3D == 9) {
                // 第一个点必须在圆柱面 / 孔壁上（拟合轴线）；孔距的第二个点同样要求
                if (sz == 1) computeAxisPick(0, p);
                else if (measureKind3D == 7 && sz == 2) computeAxisPick(1, p);
            } else if (measureKind3D == 5) {
                // v1.6.3：取一个面就自动量板厚，不必去点被挡住的下表面
                computeFacePlanes();
            } else if (measureKind3D == 8) {
                synchronized (measurePts) {
                    if (measurePts.size() == 2) computeFacePlanes();
                }
            } else if (measureKind3D == 11) {
                // 垂直距离：纯坐标差，两点齐了立刻生成竖直尺寸线（无需后台拟合）
                computeVerticalSeg();
            } else if (measureKind3D == 12 && sz == 3) {
                computePointLineSeg();
            } else if (measureKind3D == 13 && sz == 4) {
                computePlanePointSeg();
            } else if (measureKind3D == 14 && sz == 1) {
                computeOutline(p, nrm);
            } else if (measureKind3D == 15 && sz >= 1) {
                computeMultiFace(p, nrm);
            } else if (measureKind3D == 16 && sz == 1) {
                computeCircumference(p);
            } else if (measureKind3D == 17 && sz == 1) {
                computeProfile(p);
            }
            notifyMeasure();
        }
        endPick();
    }

    /** 最近顶点法线（回退拾取点 / 无面法线时使用）。 */
    private float[] normalAt(float[] p) {
        float[] out = {0, 0, 1};
        if (centeredPos == null || currentMesh == null || currentMesh.normals == null) return out;
        float[] nor = currentMesh.normals;
        double best = Double.MAX_VALUE;
        for (int i = 0; i < centeredPos.length / 3 && 3 * i + 2 < nor.length; i++) {
            double dx = centeredPos[3 * i] - p[0], dy = centeredPos[3 * i + 1] - p[1],
                    dz = centeredPos[3 * i + 2] - p[2];
            double d = dx * dx + dy * dy + dz * dz;
            if (d < best) {
                best = d;
                out[0] = nor[3 * i]; out[1] = nor[3 * i + 1]; out[2] = nor[3 * i + 2];
            }
        }
        return out;
    }

    /** 孔径 / 壁厚计算代次：连续取点时丢弃过期结果。 */
    private volatile int solidGen = 0;

    /** 孔径：孔壁邻域拟合成圆柱，读 Ø / R / 轴向 / 深度。放到后台线程，避免大模型卡 UI。 */
    private void computeAperture(final float[] p) {
        final int gen = ++solidGen;
        aperture = null;
        solidHint = "";
        if (centeredPos == null || currentMesh == null || currentMesh.normals == null) {
            solidHint = "模型缺少法线，无法拟合孔径";
            return;
        }
        final float[] pos = centeredPos;
        final float[] nor = currentMesh.normals;
        final float r = Math.max(modelRadius * 0.18f, 1e-4f);
        new Thread(new Runnable() {
            @Override public void run() {
                SolidMeasure.Cylinder c = null;
                int src = 0;
                String hint = "";
                try {
                    // 命中三角形：几何法线不依赖「智能拾取吸附到顶点/边中点」的法线，
                    // 这是真机上旧拟合十组参数全失败的根因。
                    int tri = SolidMeasure.nearestTri(pos, p[0], p[1], p[2]);
                    c = SolidMeasure.fitCylinder(pos, nor, p[0], p[1], p[2], r);
                    // fitCylinderRobust 内部已含「局部弧段」宽松轮次（半圆孔 / 破碎网格 / 多段圆柱）
                    if (c == null) c = SolidMeasure.fitCylinderRobust(pos, tri, r);
                    if (c == null && tri >= 0 && SolidMeasure.planarAt(pos, tri, r)) {
                        // 点在端面也能反推同轴孔壁 / 外圆的直径
                        c = SolidMeasure.circleFromPlaneSeed(pos, tri, r);
                        // v1.6.5：端面环带被切碎时再放宽一次角度覆盖
                        if (c == null) c = SolidMeasure.circleFromPlaneSeed(pos, tri, r, true);
                        if (c != null) src = 1;
                    }
                    if (c == null) {
                        String why = SolidMeasure.lastRobustRejectReason();
                        hint = "此处未识别到圆柱面" + (why.isEmpty() ? "" : "（" + why + "）")
                                + " · 非圆孔 / 网格破碎时再取一点可直接读两点孔宽";
                    }
                } catch (Throwable t) {
                    hint = "孔径拟合失败：" + t.getClass().getSimpleName();
                }
                final SolidMeasure.Cylinder fc = c;
                final String fh = hint;
                final int fsrc = src;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        aperture = fc;
                        apertureSrc = fsrc;
                        solidHint = fh;
                        notifyMeasure();
                    }
                });
            }
        }, "aperture").start();
    }

    /** 壁厚：沿表面法线反向打射线，取最近的对侧交点（后台线程）。 */
    private void computeThickness(final float[] p, final float[] nrm) {
        final int gen = ++solidGen;
        wallThickness = Float.NaN;
        solidHint = "";
        if (centeredPos == null) { solidHint = "模型尚未就绪"; return; }
        final float[] pos = centeredPos;
        final float maxT = modelRadius * 2.5f;
        new Thread(new Runnable() {
            @Override public void run() {
                float t = Float.NaN;
                String hint = "";
                try {
                    t = SolidMeasure.thickness(pos, p[0], p[1], p[2],
                            nrm[0], nrm[1], nrm[2], maxT);
                    // 法线朝空腔（通孔内壁、开口壳）时正向打不到东西；
                    // 反过来沿壁体打一次，得到的就是「孔壁到外表面」的厚度，
                    // 这才是用户在孔壁上量壁厚时想要的那个数。
                    if (Float.isNaN(t)) {
                        t = SolidMeasure.thickness(pos, p[0], p[1], p[2],
                                -nrm[0], -nrm[1], -nrm[2], maxT);
                    }
                    if (Float.isNaN(t)) {
                        hint = "该方向没有对侧实体 · 请点外表面或端面（开放壳 / 单层曲面测不到）";
                    }
                } catch (Throwable ex) {
                    hint = "壁厚计算失败：" + ex.getClass().getSimpleName();
                }
                final float ft = t;
                final String fh = hint;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        wallThickness = ft;
                        solidHint = fh;
                        notifyMeasure();
                    }
                });
            }
        }, "thickness").start();
    }

    /** 孔距 / 轴面距：在圆柱面 / 孔壁拾取点处拟合轴线（后台线程，复用孔径的拟合算法）。 */
    private void computeAxisPick(final int idx, final float[] p) {
        final int gen = ++solidGen;
        axisPicks[idx] = null;
        solidHint = "";
        if (centeredPos == null || currentMesh == null || currentMesh.normals == null) {
            solidHint = "模型缺少法线，无法拟合轴线";
            return;
        }
        final float[] pos = centeredPos;
        final float[] nor = currentMesh.normals;
        final float r = Math.max(modelRadius * 0.18f, 1e-4f);
        new Thread(new Runnable() {
            @Override public void run() {
                SolidMeasure.Cylinder c = null;
                String hint = "";
                try {
                    int tri = SolidMeasure.nearestTri(pos, p[0], p[1], p[2]);
                    c = SolidMeasure.fitCylinder(pos, nor, p[0], p[1], p[2], r);
                    if (c == null) c = SolidMeasure.fitCylinderRobust(pos, tri, r);
                    if (c == null && tri >= 0 && SolidMeasure.planarAt(pos, tri, r)) {
                        c = SolidMeasure.circleFromPlaneSeed(pos, tri, r);
                        if (c == null) c = SolidMeasure.circleFromPlaneSeed(pos, tri, r, true);
                    }
                    if (c == null) {
                        String why = SolidMeasure.lastRobustRejectReason();
                        hint = "此处未识别到圆柱面" + (why.isEmpty() ? "" : "（" + why + "）")
                                + " · 请长按孔壁中段或端面，或再取一点直读两点距离";
                    }
                } catch (Throwable t) {
                    hint = "轴线拟合失败：" + t.getClass().getSimpleName();
                }
                final SolidMeasure.Cylinder fc = c;
                final String fh = hint;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        axisPicks[idx] = fc;
                        solidHint = fh;
                        computeAxisPerp();
                        notifyMeasure();
                    }
                });
            }
        }, "axis-pick").start();
    }

    /** 孔距 / 轴面距：把公垂线 / 垂足段写入 perpModel（轴线就绪后调用，O(1) 纯数学）。 */
    private void computeAxisPerp() {
        final int kind = measureKind3D;
        if (kind != 7 && kind != 9) return;
        float[] p2;
        synchronized (measurePts) {
            if (measurePts.size() < 2) return;
            p2 = measurePts.get(1);
        }
        if (kind == 9) {
            SolidMeasure.Cylinder c = axisPicks[0];
            if (c == null) { perpModel = new float[0]; return; }
            double t = (p2[0] - c.cx) * c.ax + (p2[1] - c.cy) * c.ay + (p2[2] - c.cz) * c.az;
            perpModel = new float[]{p2[0], p2[1], p2[2],
                    (float) (c.cx + t * c.ax), (float) (c.cy + t * c.ay), (float) (c.cz + t * c.az)};
            return;
        }
        SolidMeasure.Cylinder c1 = axisPicks[0], c2 = axisPicks[1];
        if (c1 == null || c2 == null) { perpModel = new float[0]; return; }
        double[] P1 = {c1.cx, c1.cy, c1.cz}, d1 = {c1.ax, c1.ay, c1.az};
        double[] P2 = {c2.cx, c2.cy, c2.cz}, d2 = {c2.ax, c2.ay, c2.az};
        double[] w0 = {P2[0] - P1[0], P2[1] - P1[1], P2[2] - P1[2]};
        double nx = d1[1] * d2[2] - d1[2] * d2[1];
        double ny = d1[2] * d2[0] - d1[0] * d2[2];
        double nz = d1[0] * d2[1] - d1[1] * d2[0];
        double nl = Math.sqrt(nx * nx + ny * ny + nz * nz);
        double[] q1, q2;
        if (nl > 1e-4) {                         // 异面：公垂线两端点（已验证的最近点对公式）
            double a11 = d1[0] * d1[0] + d1[1] * d1[1] + d1[2] * d1[2];
            double a22 = d2[0] * d2[0] + d2[1] * d2[1] + d2[2] * d2[2];
            double b12 = d1[0] * d2[0] + d1[1] * d2[1] + d1[2] * d2[2];
            double rw = d1[0] * w0[0] + d1[1] * w0[1] + d1[2] * w0[2];
            double fw = d2[0] * w0[0] + d2[1] * w0[1] + d2[2] * w0[2];
            double den = a11 * a22 - b12 * b12;
            if (Math.abs(den) < 1e-9) return;
            double s = (a22 * rw - b12 * fw) / den;
            double t = (b12 * rw - a11 * fw) / den;
            q1 = new double[]{P1[0] + s * d1[0], P1[1] + s * d1[1], P1[2] + s * d1[2]};
            q2 = new double[]{P2[0] + t * d2[0], P2[1] + t * d2[1], P2[2] + t * d2[2]};
        } else {                                 // 平行：从轴 2 垂直投向轴 1
            double t = w0[0] * d1[0] + w0[1] * d1[1] + w0[2] * d1[2];
            q1 = new double[]{P1[0] + t * d1[0], P1[1] + t * d1[1], P1[2] + t * d1[2]};
            q2 = new double[]{P2[0], P2[1], P2[2]};
        }
        perpModel = new float[]{(float) q2[0], (float) q2[1], (float) q2[2],
                (float) q1[0], (float) q1[1], (float) q1[2]};
    }

    /** v1.6.4：当前模型的竖直轴索引（STL/STEP 为 Z-up，glTF/OBJ 为 Y-up）。 */
    private int upAxis() {
        MeshParser.Mesh m = currentMesh;
        return SolidMeasure.upAxis(m == null || m.zUp);
    }

    /**
     * v1.6.4 垂直距离：取两点，沿竖直轴生成尺寸线端点。
     * 刻意不做任何法线 / 平面 / 圆柱拟合——真机上「拟合不出来 / 读数不对」的根因
     * 都在拟合环节，纯坐标差只要两点分别落在上下两面，就必定读出真实板厚。
     */
    private void computeVerticalSeg() {
        float[] a, b;
        synchronized (measurePts) {
            if (measurePts.size() < 2) { perpModel = new float[0]; return; }
            a = measurePts.get(0);
            b = measurePts.get(1);
        }
        float[] seg = SolidMeasure.verticalSeg(a, b, upAxis());
        perpModel = seg == null ? new float[0] : seg;
    }

    /**
     * v1.6.5 清单1 点线距：前两点定基准直线，第三点待测。
     * 尺寸线画「待测点 → 直线垂足」这一段，长度恰等于点到线距离。
     */
    private void computePointLineSeg() {
        float[] a, b, p;
        synchronized (measurePts) {
            if (measurePts.size() < 3) { perpModel = new float[0]; return; }
            a = measurePts.get(0);
            b = measurePts.get(1);
            p = measurePts.get(2);
        }
        SolidMeasure.PointLine r = SolidMeasure.pointLine(a, b, p);
        perpModel = r == null ? new float[0] : SolidMeasure.footSeg(p, r.foot);
    }

    /**
     * v1.6.5 清单2 任意垂距：前三点定参考平面，第四点待测。
     * 法线完全由三点叉积得到，方向任意（倾斜 / 横放板件同样成立）。
     */
    private void computePlanePointSeg() {
        float[] a, b, c, p;
        synchronized (measurePts) {
            if (measurePts.size() < 4) { perpModel = new float[0]; return; }
            a = measurePts.get(0);
            b = measurePts.get(1);
            c = measurePts.get(2);
            p = measurePts.get(3);
        }
        SolidMeasure.PlanePt r = SolidMeasure.planePoint(a, b, c, p, upAxis());
        perpModel = r == null ? new float[0] : SolidMeasure.footSeg(p, r.foot);
    }

    /**
     * v1.12.0 面周长：点一下平面，提取该面的完整轮廓（自由边串成的闭合环），
     * 给出周长、每条边长、边数与净面积；带孔的面会多出内环。
     *
     * <p>和「面距」的平面聚合不是一回事：面距只关心面积与法线，边界随便；
     * 周长必须靠「只出现一次的边」精确定位轮廓，否则面内部的对角线也会被算进去。
     */
    private void computeOutline(final float[] p, final float[] nrm) {
        computeOutlineImpl(p, nrm, false);
    }

    /** v1.14.0 多面面积：与面周长同一套提取，但每点一面、逐面累计。 */
    private void computeMultiFace(final float[] p, final float[] nrm) {
        computeOutlineImpl(p, nrm, true);
    }

    /**
     * v1.12.0 面周长：点一下平面，提取该面的完整轮廓（自由边串成的闭合环），
     * 给出周长、每条边长、边数与净面积；带孔的面会多出内环。
     * v1.14.0：accumulate=true 时逐面累加（多面面积），面积与轮廓折线同步累计。
     *
     * <p>和「面距」的平面聚合不是一回事：面距只关心面积与法线，边界随便；
     * 周长必须靠「只出现一次的边」精确定位轮廓，否则面内部的对角线也会被算进去。
     */
    private void computeOutlineImpl(final float[] p, final float[] nrm, final boolean acc) {
        final int gen = ++solidGen;
        final float[] pos = centeredPos;
        if (pos == null || currentMesh == null) return;
        if (acc) multiHint = "正在提取第 " + (multiAreas.size() + 1) + " 个面…";
        else outlineHint = "正在提取面轮廓…";
        notifyMeasure();
        new Thread(new Runnable() {
            @Override public void run() {
                float tol = SolidMeasure.planeTol(pos);
                int seed = SolidMeasure.nearestTri(pos, p[0], p[1], p[2]);
                final FaceOutline o;
                if (seed < 0) {
                    o = null;
                } else {
                    o = FaceOutline.build(pos, seed, tol, modelRadius);
                }
                final String why;
                if (o == null || !o.ok()) {
                    why = o == null ? "没有找到该点所在的面片"
                            : (o.reason.isEmpty() ? "该点不在可展开的平面上" : o.reason);
                } else {
                    why = "";
                }
                // 轮廓折线按闭合方向展开成线段对，叠加层直接画
                final float[] line;
                if (o != null && o.ok()) {
                    int n = o.mainLoop.length / 3;
                    line = new float[n * 6];
                    for (int i = 0; i < n; i++) {
                        int j = (i + 1) % n;
                        line[i * 6] = o.mainLoop[i * 3];
                        line[i * 6 + 1] = o.mainLoop[i * 3 + 1];
                        line[i * 6 + 2] = o.mainLoop[i * 3 + 2];
                        line[i * 6 + 3] = o.mainLoop[j * 3];
                        line[i * 6 + 4] = o.mainLoop[j * 3 + 1];
                        line[i * 6 + 5] = o.mainLoop[j * 3 + 2];
                    }
                } else {
                    line = new float[0];
                }
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        if (acc) {
                            if (o != null && o.ok()) {
                                multiAreas.add((float) o.area);
                                multiSegLen.add(line.length);
                                float[] old = outlineLine;
                                float[] all = new float[old.length + line.length];
                                System.arraycopy(old, 0, all, 0, old.length);
                                System.arraycopy(line, 0, all, old.length, line.length);
                                outlineLine = all;
                                double sum = 0;
                                for (float a : multiAreas) sum += a;
                                multiHint = String.format(java.util.Locale.US,
                                        "已累计 %d 面 · 合计面积 %.2f", multiAreas.size(), sum);
                                outline = o;          // 记录最后一个面，撤销时展示用不到但保留
                            } else {
                                multiHint = why.isEmpty()
                                        ? "该点不在平面上，换个平面点" : why;
                            }
                        } else {
                            outline = (o != null && o.ok()) ? o : null;
                            outlineLine = line;
                            outlineHint = why;
                        }
                        notifyMeasure();
                    }
                });
            }
        }, acc ? "multi-face-area" : "face-outline").start();
    }

    // ---------------- v1.14.0 一圈周长（圈长） ----------------
    /** 圆拟合成功时的圆柱结果（周长 = π × 直径）。 */
    private volatile SolidMeasure.Cylinder circCyl;
    /** 复杂轮廓命中时：离拾取点最近的闭合环（xyz 展开），周长见 circLen。 */
    private volatile float[] circLoop = new float[0];
    /** 命中环的周长；圆拟合时为 π×D。 */
    private volatile double circLen = 0;
    /** "circle" = 圆柱拟合 / "loop" = 复杂轮廓环 / "" = 未出结果。 */
    private volatile String circKind = "";
    private volatile String circHint = "";

    // ---------------- v1.14.3 粘圈胶条展开长度 ----------------
    /** 外圈 / 内圈环中较大的一条（xyz 展开，首尾不重复），叠加层直接描出。 */
    private volatile float[] profLoop = new float[0];
    /** 胶条展开长度 = (外圈周长 + 内圈周长) / 2。 */
    private volatile double profLen = 0;
    /** "slice" = 中面截交命中 / "" = 未出结果。 */
    private volatile String profKind = "";
    private volatile String profHint = "";

    /**
     * 一圈周长：点在回转面（圆柱外圆 / 孔壁 / 端面圆）走圆拟合，周长 = π×D；
     * 点在复杂轮廓（腰形孔、多边形孔、垫片外形）附近则提取所在平面的全部闭合环，
     * 取「离点最近的那个环」求周长——不要求形状规则，也不用描点。
     */
    private void computeCircumference(final float[] p) {
        final int gen = ++solidGen;
        final float[] pos = centeredPos;
        if (pos == null || currentMesh == null || currentMesh.normals == null) {
            circHint = "模型尚未就绪";
            circKind = "";
            notifyMeasure();
            return;
        }
        circCyl = null;
        circLoop = new float[0];
        circLen = 0;
        circKind = "";
        circHint = "正在识别一圈轮廓…";
        notifyMeasure();
        final float[] nor = currentMesh.normals;
        final float r = Math.max(modelRadius * 0.18f, 1e-4f);
        new Thread(new Runnable() {
            @Override public void run() {
                // 1) 圆柱 / 端面圆拟合（与孔径同一套三步兜底）
                SolidMeasure.Cylinder c = null;
                try {
                    int tri = SolidMeasure.nearestTri(pos, p[0], p[1], p[2]);
                    c = SolidMeasure.fitCylinder(pos, nor, p[0], p[1], p[2], r);
                    if (c == null) c = SolidMeasure.fitCylinderRobust(pos, tri, r);
                    if (c == null && tri >= 0 && SolidMeasure.planarAt(pos, tri, r)) {
                        c = SolidMeasure.circleFromPlaneSeed(pos, tri, r);
                        if (c == null) c = SolidMeasure.circleFromPlaneSeed(pos, tri, r, true);
                    }
                } catch (Throwable ignored) { }

                // 2) 圆拟合失败 → 复杂轮廓：提取该面全部环，取离点最近的
                float[] loop = new float[0];
                double loopLen = 0;
                String hint = "";
                if (c == null) {
                    float tol = SolidMeasure.planeTol(pos);
                    int seed = SolidMeasure.nearestTri(pos, p[0], p[1], p[2]);
                    FaceOutline o = seed >= 0 ? FaceOutline.build(pos, seed, tol, modelRadius) : null;
                    if (o != null && o.ok()) {
                        // 最近环：环上任一顶点到拾取点的最小距离
                        double bestD = Double.MAX_VALUE;
                        int bestLi = 0;
                        for (int li = 0; li < o.allLoops.length; li++) {
                            float[] L = o.allLoops[li];
                            for (int i = 0; i + 2 < L.length; i += 3) {
                                double dx = L[i] - p[0], dy = L[i + 1] - p[1],
                                        dz = L[i + 2] - p[2];
                                double d = dx * dx + dy * dy + dz * dz;
                                if (d < bestD) { bestD = d; bestLi = li; }
                            }
                        }
                        loop = o.allLoops[bestLi];
                        loopLen = o.loopPerims[bestLi];
                        if (o.loopCount > 1) {
                            hint = String.format(java.util.Locale.US,
                                    "该面共 %d 个环，已取离点最近的（第 %d 个）",
                                    o.loopCount, bestLi + 1);
                        }
                    } else {
                        hint = o == null ? "没有找到该点所在的面片"
                                : (o.reason.isEmpty() ? "该点附近没有可展开的轮廓" : o.reason);
                    }
                }
                final SolidMeasure.Cylinder fc = c;
                final float[] fl = loop;
                final double flen = loopLen;
                final String fh = hint;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        if (fc != null) {
                            circCyl = fc;
                            circKind = "circle";
                            circLen = Math.PI * fc.diameter();
                            // 拟合圆也描到模型上：64 段圆周，直观确认量的是哪一圈
                            circLoop = circleLine(fc);
                            outlineLine = circLoop;
                        } else if (fl.length >= 9) {
                            circKind = "loop";
                            circLoop = fl;
                            circLen = flen;
                            outlineLine = loopToSegments(fl);
                        } else {
                            circKind = "";
                            outlineLine = new float[0];
                        }
                        circHint = fh;
                        notifyMeasure();
                    }
                });
            }
        }, "circumference").start();
    }

    /** 拟合圆 → 64 段闭合折线（模型坐标），叠加层直接描出这一圈。 */
    private static float[] circleLine(SolidMeasure.Cylinder c) {
        // 以轴向为 Z 建局部坐标系
        float ax = c.ax, ay = c.ay, az = c.az;
        float ux = Math.abs(ax) < 0.9f ? 1f : 0f;   // 与轴不平行的一个参考向量
        float uy = 0f, uz = 0f;
        float[] e1 = cross(ux, uy, uz, ax, ay, az);
        float[] e2 = cross(ax, ay, az, e1[0], e1[1], e1[2]);
        float l1 = (float) Math.sqrt(e1[0] * e1[0] + e1[1] * e1[1] + e1[2] * e1[2]);
        float l2 = (float) Math.sqrt(e2[0] * e2[0] + e2[1] * e2[1] + e2[2] * e2[2]);
        if (l1 < 1e-9f || l2 < 1e-9f) return new float[0];
        e1[0] /= l1; e1[1] /= l1; e1[2] /= l1;
        e2[0] /= l2; e2[1] /= l2; e2[2] /= l2;
        int seg = 64;
        float[] line = new float[seg * 6];
        for (int i = 0; i < seg; i++) {
            int j = (i + 1) % seg;
            float[] pi = ringPt(c, e1, e2, (float) (Math.PI * 2 * i / seg));
            float[] pj = ringPt(c, e1, e2, (float) (Math.PI * 2 * j / seg));
            line[i * 6] = pi[0]; line[i * 6 + 1] = pi[1]; line[i * 6 + 2] = pi[2];
            line[i * 6 + 3] = pj[0]; line[i * 6 + 4] = pj[1]; line[i * 6 + 5] = pj[2];
        }
        return line;
    }

    private static float[] ringPt(SolidMeasure.Cylinder c, float[] e1, float[] e2, float t) {
        float ct = (float) Math.cos(t) * c.radius, st = (float) Math.sin(t) * c.radius;
        return new float[]{
                c.cx + e1[0] * ct + e2[0] * st,
                c.cy + e1[1] * ct + e2[1] * st,
                c.cz + e1[2] * ct + e2[2] * st};
    }

    private static float[] cross(float ax, float ay, float az,
                                 float bx, float by, float bz) {
        return new float[]{ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx};
    }

    /**
     * 粘圈胶条的展开长度（v1.14.3）：胶条粘成圈后，「周长」指沿圈中心线一周的
     * 下料长度，不是截面周长。{@link ProfileSlice#ring} 取拾取点所在连通分量，
     * PCA 最小方差轴作圈轴，过质心切圈的中面，交线得外圈 / 内圈两条环，
     * 展开长度 = (外圈周长 + 内圈周长) / 2——任意异型截面、任意圈形都成立，
     * 与网格剖分无关。
     */
    private void computeProfile(final float[] p) {
        final int gen = ++solidGen;
        final float[] pos = centeredPos;
        if (pos == null || currentMesh == null) {
            profKind = "";
            profLoop = new float[0];
            profLen = 0;
            profHint = "模型尚未就绪";
            notifyMeasure();
            return;
        }
        profKind = "";
        profLoop = new float[0];
        profLen = 0;
        profHint = "正在量胶条圈…";
        notifyMeasure();
        new Thread(new Runnable() {
            @Override public void run() {
                ProfileSlice.Result r = ProfileSlice.ring(pos, p[0], p[1], p[2], modelRadius);
                final ProfileSlice.Result fr = r;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        if (fr != null && fr.ok()) {
                            profKind = "slice";
                            profLoop = fr.loop;
                            profLen = fr.perimeter;
                            profHint = fr.reason;
                            outlineLine = loopsToSegments(fr.loops);
                        } else {
                            profKind = "";
                            profLoop = new float[0];
                            profLen = 0;
                            profHint = fr == null ? "没有找到该点所在的面片" : fr.reason;
                            outlineLine = new float[0];
                        }
                        notifyMeasure();
                    }
                });
            }
        }, "profile-ring").start();
    }

    /** 闭合环顶点（xyz 展开）→ 闭合线段对（每段 6 个 float），给叠加层描线。 */
    private static float[] loopToSegments(float[] loop) {
        int n = loop.length / 3;
        if (n < 3) return new float[0];
        float[] line = new float[n * 6];
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            line[i * 6] = loop[i * 3];
            line[i * 6 + 1] = loop[i * 3 + 1];
            line[i * 6 + 2] = loop[i * 3 + 2];
            line[i * 6 + 3] = loop[j * 3];
            line[i * 6 + 4] = loop[j * 3 + 1];
            line[i * 6 + 5] = loop[j * 3 + 2];
        }
        return line;
    }

    /** 多条闭合环 → 叠加线段（各环独立闭合描边，外圈 / 内圈一起画出来）。 */
    private static float[] loopsToSegments(float[][] loops) {
        if (loops == null) return new float[0];
        int total = 0;
        for (float[] L : loops) if (L != null && L.length >= 9) total += (L.length / 3) * 6;
        float[] out = new float[total];
        int o = 0;
        for (float[] L : loops) {
            if (L == null || L.length < 9) continue;
            float[] s = loopToSegments(L);
            System.arraycopy(s, 0, out, o, s.length);
            o += s.length;
        }
        return out;
    }

    /**
     * 面距 / 点面距：以命中三角形的几何法线聚合平面，并自动找对侧平行面量板厚（后台线程）。
     *
     * <p>v1.6.3 两处关键修正：容差改成按网格边长自适应（老代码用 modelRadius*1%，
     * 大直径薄板上比板厚还大，把上下表面合并成一张平面）；取一个点就出尺寸，
     * 不必去点被挡住的下表面——真机上用户点不到下表面，只能在上表面点两次，
     * 于是 3mm 读成 0.21。
     */
    private void computeFacePlanes() {
        final int gen = ++solidGen;
        final float[] pos = centeredPos;
        if (pos == null || currentMesh == null) return;
        final float[] p1, p2;
        final int kind = measureKind3D;
        synchronized (measurePts) {
            if (measurePts.isEmpty()) return;
            p1 = measurePts.get(0);
            p2 = measurePts.size() >= 2 ? measurePts.get(1) : null;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                float tol = SolidMeasure.planeTol(pos);
                float near = Math.max(tol * 8f, modelRadius * 0.06f);
                // 一小段圆柱面（2~4 个三角形）也会「法线一致」，但面积远小于一张真平面；
                // 用模型尺度定个面积门槛，避免把孔壁当成平面算出「径向厚度」这种假尺寸。
                double minPlaneArea = (double) modelRadius * modelRadius * 0.02;
                int t1 = SolidMeasure.nearestTri(pos, p1[0], p1[1], p1[2]);
                SolidMeasure.Plane cand1 = SolidMeasure.planeFromTri(pos, t1, tol);
                boolean planar = SolidMeasure.planarAt(pos, t1, near)
                        && cand1 != null && cand1.area >= minPlaneArea;
                String hint = planar ? ""
                        : "拾取点在曲面（孔壁 / 圆角）上 · 面距请点平面；量孔径请用「孔径」模式";
                SolidMeasure.Plane f1 = planar ? cand1 : null;
                SolidMeasure.Plane f2 = null;
                if (p2 != null && kind == 5) {
                    int t2 = SolidMeasure.nearestTri(pos, p2[0], p2[1], p2[2]);
                    if (SolidMeasure.planarAt(pos, t2, near)) {
                        SolidMeasure.Plane cand2 = SolidMeasure.planeFromTri(pos, t2, tol);
                        if (cand2 != null && cand2.area >= minPlaneArea) f2 = cand2;
                    }
                }
                // 自动板厚：沿第一个面的法线找最近的一张显著平行平面
                float auto = Float.NaN;
                float[] autoSeg = new float[0];
                String autoSrc = "";
                if (f1 != null) {
                    SolidMeasure.Plane opp = SolidMeasure.oppositePlane(
                            pos, f1, tol, modelRadius * 2f);
                    if (opp != null) {
                        double signed = (opp.cx - f1.cx) * f1.nx
                                + (opp.cy - f1.cy) * f1.ny + (opp.cz - f1.cz) * f1.nz;
                        auto = (float) Math.abs(signed);
                        double s = signed >= 0 ? 1 : -1;
                        autoSeg = new float[]{p1[0], p1[1], p1[2],
                                (float) (p1[0] + s * auto * f1.nx),
                                (float) (p1[1] + s * auto * f1.ny),
                                (float) (p1[2] + s * auto * f1.nz)};
                    } else if (hint.isEmpty()) {
                        hint = "该面没有找到对侧平行面 · 可再取一点指定另一面";
                    }
                }
                // 点在孔壁 / 外圆上时，沿拟合出的圆柱轴找两端面，同样能读出板厚。
                // 真机上用户习惯往内孔壁上点（背面被挡住点不到），这条兜底让「点哪都出 3mm」。
                if (!planar && Float.isNaN(auto)) {
                    float sr = Math.max(modelRadius * 0.18f, 1e-4f);
                    SolidMeasure.Cylinder cyl = SolidMeasure.fitCylinderRobust(pos, t1, sr);
                    if (cyl != null) {
                        int seed = -1;
                        for (int t = 0; t < pos.length / 9; t++) {
                            float[] n = SolidMeasure.triNormal(pos, t);
                            if (Math.abs(n[0] * cyl.ax + n[1] * cyl.ay + n[2] * cyl.az) > 0.98) {
                                seed = t;
                                break;
                            }
                        }
                        if (seed >= 0) {
                            SolidMeasure.Plane ap = SolidMeasure.planeFromTri(pos, seed, tol);
                            if (ap != null) {
                                SolidMeasure.Plane ao = SolidMeasure.oppositePlane(
                                        pos, ap, tol, modelRadius * 2f);
                                if (ao != null) {
                                    double signed = (ao.cx - ap.cx) * ap.nx
                                            + (ao.cy - ap.cy) * ap.ny + (ao.cz - ap.cz) * ap.nz;
                                    auto = (float) Math.abs(signed);
                                    double s = signed >= 0 ? 1 : -1;
                                    autoSeg = new float[]{p1[0], p1[1], p1[2],
                                            (float) (p1[0] + s * auto * ap.nx),
                                            (float) (p1[1] + s * auto * ap.ny),
                                            (float) (p1[2] + s * auto * ap.nz)};
                                    autoSrc = "孔轴两端面";
                                    hint = "";      // 已有结果，不再显示「请点平面」
                                }
                            }
                        }
                    }
                }
                // 两点垂足段：第二点投到第一面，再截断到实体的实际面片范围内
                double[] foot = null;
                if (p2 != null && f1 != null) {
                    double d = (p2[0] - f1.cx) * f1.nx + (p2[1] - f1.cy) * f1.ny
                            + (p2[2] - f1.cz) * f1.nz;
                    double fx = p2[0] - d * f1.nx, fy = p2[1] - d * f1.ny, fz = p2[2] - d * f1.nz;
                    float[] cl = SolidMeasure.clampToPlane(pos, f1,
                            (float) fx, (float) fy, (float) fz, tol);
                    foot = cl != null ? new double[]{cl[0], cl[1], cl[2]} : new double[]{fx, fy, fz};
                }
                final SolidMeasure.Plane pf1 = f1, pf2 = f2;
                final float fTol = tol, fAuto = auto;
                final float[] fAutoSeg = autoSeg;
                final double[] fFoot = foot;
                final String fHint = hint;
                final String fAutoSrc = autoSrc;
                post(new Runnable() {
                    @Override public void run() {
                        if (gen != solidGen) return;
                        facePlane1 = pf1;
                        facePlane2 = pf2;
                        faceHint = fHint;
                        faceTol = fTol;
                        autoThickSrc = fAutoSrc;
                        autoThickness = fAuto;
                        autoThickSeg = fAutoSeg;
                        // 两点确实落在不同平行面时画「第二点 → 第一面垂足」；
                        // 其余情况（含只取一点）画贯穿板厚的尺寸线
                        double gap = 0;
                        if (pf1 != null && pf2 != null)
                            gap = Math.abs((pf2.cx - pf1.cx) * pf1.nx
                                    + (pf2.cy - pf1.cy) * pf1.ny + (pf2.cz - pf1.cz) * pf1.nz);
                        if (pf1 != null && pf2 != null && gap > fTol * 2
                                && fFoot != null && p2 != null) {
                            perpModel = new float[]{p2[0], p2[1], p2[2],
                                    (float) fFoot[0], (float) fFoot[1], (float) fFoot[2]};
                        } else {
                            perpModel = fAutoSeg;
                        }
                        notifyMeasure();
                    }
                });
            }
        }, "face-plane").start();
    }

    /** 体积 / 表面积：闭合网格按散度定理累加四面体有向体积（后台线程，每网格一次）。 */
    private void ensureVolume() {
        if (volumeState != 0 || centeredPos == null) return;
        volumeState = 1;
        final float[] pos = centeredPos;
        new Thread(new Runnable() {
            @Override public void run() {
                final double[] va = SolidMeasure.volumeArea(pos);
                meshVolume = va[0];
                meshArea = va[1];
                volumeState = 2;
                post(new Runnable() {
                    @Override public void run() { notifyMeasure(); }
                });
            }
        }, "volume").start();
    }

    private void endPick() {
        picking = false;
        pickDirty = false;
        lastResult = null;
        if (magnifier != null) magnifier.hide();
    }

    /** v1.6.5：圆柱拟合是否已经明确失败（区别于「还在后台计算」）。 */
    private boolean fitFailed() {
        return solidHint.contains("未识别") || solidHint.contains("失败")
                || solidHint.contains("无法") || solidHint.contains("请长按");
    }

    private void notifyMeasure() {
        String text;
        String label = "";
        int kind = measureKind3D;
        String modeName = kind == 1 ? "坐标" : kind == 2 ? "三点夹角"
                : kind == 3 ? "累计长度" : kind == 4 ? "孔径"
                : kind == 5 ? "面距" : kind == 6 ? "壁厚"
                : kind == 7 ? "孔距" : kind == 8 ? "点面距"
                : kind == 9 ? "轴面距" : kind == 10 ? "体积"
                : kind == 11 ? "垂直距离" : kind == 12 ? "点到线距离"
                : kind == 13 ? "任意方向垂直距离"
                : kind == 14 ? "面周长" : kind == 15 ? "多面面积"
                : kind == 16 ? "一圈周长" : kind == 17 ? "胶条圈长" : "两点距离";
        int nOut = 0;
        boolean complete = false;
        synchronized (measurePts) {
            int n = measurePts.size();
            nOut = n;
            if (n == 0) {
                text = "测量：长按 300ms 放大镜取点，松手锁定特征";
            } else if (kind == 1) {                     // 坐标
                complete = true;
                float[] p = measurePts.get(0);
                text = String.format(Locale.US,
                        "坐标 X %.2f · Y %.2f · Z %.2f\n（相对模型包围盒中心，模型原始单位）",
                        p[0], p[1], p[2]);
                label = String.format(Locale.US, "X %.1f Y %.1f Z %.1f", p[0], p[1], p[2]);
            } else if (kind == 2) {                     // 三点夹角
                if (n < 3) {
                    text = "角度：已取 " + n + "/3 点（起点 → 顶点 → 终点）";
                } else {
                    complete = true;
                    float[] a = measurePts.get(0), v = measurePts.get(1), b = measurePts.get(2);
                    double ux = a[0] - v[0], uy = a[1] - v[1], uz = a[2] - v[2];
                    double wx = b[0] - v[0], wy = b[1] - v[1], wz = b[2] - v[2];
                    double lu = Math.sqrt(ux * ux + uy * uy + uz * uz);
                    double lw = Math.sqrt(wx * wx + wy * wy + wz * wz);
                    double ang = (lu < 1e-9 || lw < 1e-9) ? Double.NaN
                            : Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0,
                            (ux * wx + uy * wy + uz * wz) / (lu * lw)))));
                    text = Double.isNaN(ang) ? "角度：顶点与端点重合，无法计算"
                            : String.format(Locale.US,
                            "夹角 %.2f° · 边1 %.2f · 边2 %.2f", ang, lu, lw);
                    label = Double.isNaN(ang) ? "无效" : String.format(Locale.US, "%.2f°", ang);
                }
            } else if (kind == 3) {                     // 累计折线
                if (n == 1) {
                    text = "累计长度：已取 1 点，继续长按取点";
                } else {
                    complete = true;
                    double total = 0.0, last = 0.0;
                    for (int i = 1; i < n; i++) {
                        float[] a = measurePts.get(i - 1), b = measurePts.get(i);
                        double d = Math.sqrt(Math.pow(b[0] - a[0], 2)
                                + Math.pow(b[1] - a[1], 2) + Math.pow(b[2] - a[2], 2));
                        total += d;
                        last = d;
                    }
                    text = String.format(Locale.US,
                            "累计 %.2f · 末段 %.2f · %d 点（满 12 点自动重来）",
                            total, last, n);
                    label = String.format(Locale.US, "%.2f", total);
                }
            } else if (kind == 4) {                     // 孔径
                if (aperture != null) {
                    complete = true;
                    SolidMeasure.Cylinder c = aperture;
                    String src = apertureSrc == 1 ? "端面识别" : "孔壁拟合";
                    String arc = c.arcDeg < 300f
                            ? String.format(Locale.US, " · 局部弧段 %.0f°", c.arcDeg) : "";
                    text = String.format(Locale.US,
                            "Ø %.2f · R %.2f · 深 %.2f · 轴 %s · %s%s",
                            c.diameter(), c.radius, c.length, c.axisName(), src, arc);
                    if (c.length <= 0) text = String.format(Locale.US,
                            "Ø %.2f · R %.2f · 轴 %s · %s%s（网格过粗，未取到深度）",
                            c.diameter(), c.radius, c.axisName(), src, arc);
                    label = String.format(Locale.US, "Ø %.2f", c.diameter());
                } else if (n >= 2) {
                    // 清单3 兜底：非圆孔（腰形孔 / 方孔）、极破碎网格拟合不出来时，
                    // 直接读两拾取点的真实距离 —— 不产出拟合出来的假直径。
                    complete = true;
                    float[] a = measurePts.get(0), b = measurePts.get(1);
                    double d = SolidMeasure.directDistance(a, b);
                    text = String.format(Locale.US,
                            "孔宽 %.2f · 两点直读（非圆孔 / 网格破碎，未做圆拟合）· ΔX %.2f ΔY %.2f ΔZ %.2f",
                            d, b[0] - a[0], b[1] - a[1], b[2] - a[2]);
                    label = String.format(Locale.US, "宽 %.2f", d);
                } else {
                    text = solidHint.isEmpty()
                            ? "孔径：对准孔壁中段或端面长按，自动读直径 · 非圆孔再取一点可读两点孔宽"
                            : solidHint;
                }
            } else if (kind == 5) {                     // 面距 / 自动板厚
                float auto = autoThickness;
                String how = autoThickSrc.isEmpty() ? "对侧平行面" : autoThickSrc;
                if (n >= 2 && facePlane1 != null && facePlane2 != null) {
                    SolidMeasure.Plane p1 = facePlane1, p2 = facePlane2;
                    double dot = p1.nx * p2.nx + p1.ny * p2.ny + p1.nz * p2.nz;
                    double ang = Math.toDegrees(Math.acos(
                            Math.max(-1.0, Math.min(1.0, Math.abs(dot)))));
                    double d = Math.abs((p2.cx - p1.cx) * p1.nx
                            + (p2.cy - p1.cy) * p1.ny + (p2.cz - p1.cz) * p1.nz);
                    if (d > faceTol * 2) {
                        complete = true;
                        text = String.format(Locale.US,
                                "面距 %.2f · 夹角 %.1f°%s", d, ang,
                                ang <= 8.0 ? " · 两面平行" : " · 不平行，按第一面法线投影");
                        label = String.format(Locale.US, "%.2f", d);
                    } else if (!Float.isNaN(auto) && auto > 0) {
                        complete = true;
                        text = String.format(Locale.US,
                                "板厚 %.2f · 两点在同一面，已按%s自动量取", auto, how);
                        label = String.format(Locale.US, "板厚 %.2f", auto);
                    } else {
                        text = "面距：两点在同一面且未找到对侧平行面 · 请点另一个面";
                    }
                } else if (!Float.isNaN(auto) && auto > 0) {
                    // 只取一个面就出尺寸：真机上背面被挡住，根本点不到
                    complete = true;
                    text = String.format(Locale.US,
                            "板厚 %.2f · 已按%s自动量取（再取一点可指定另一面）", auto, how);
                    label = String.format(Locale.US, "板厚 %.2f", auto);
                } else if (n >= 2 && !faceHint.isEmpty()) {
                    text = faceHint;
                } else if (n >= 2) {
                    float[] a = measurePts.get(0), b = measurePts.get(1);
                    SolidMeasure.Gap g = SolidMeasure.faceGap(a, gapNormal1, b, gapNormal2);
                    if (g == null) {
                        text = "面距：法线无效，请重新取点";
                    } else {
                        complete = true;
                        text = String.format(Locale.US,
                                "距离 %.2f · 两面夹角 %.1f°（曲面拾取兜底）", g.dist, g.angleDeg);
                        label = String.format(Locale.US, "%.2f", g.dist);
                    }
                } else if (n == 0) {
                    text = "面距：在一个平面上长按，自动读板厚；也可取两个面读间距";
                } else {
                    text = !faceHint.isEmpty() ? faceHint
                            : "面距：已取 1 个面 · 正在分析对侧平行面…（也可再取一点）";
                }
            } else if (kind == 6) {                     // 壁厚
                if (Float.isNaN(wallThickness)) {
                    text = solidHint.isEmpty()
                            ? "壁厚：点外表面或端面（通孔内壁会自动反向量到壁体）" : solidHint;
                } else {
                    complete = true;
                    text = String.format(Locale.US, "壁厚 %.2f（沿表面法线向内的最近对侧距离）",
                            wallThickness);
                    label = String.format(Locale.US, "t %.2f", wallThickness);
                }
            } else if (kind == 7) {                     // 孔距：两轴线公垂线
                if (n < 2) {
                    text = solidHint.isEmpty()
                            ? "孔距：第 " + (n + 1) + " 个孔 · 点在孔壁 / 圆柱面中段（自动拟合轴线）"
                            : solidHint;
                } else if (axisPicks[0] == null || axisPicks[1] == null) {
                    if (fitFailed()) {
                        complete = true;
                        float[] a = measurePts.get(0), b = measurePts.get(1);
                        double d = SolidMeasure.directDistance(a, b);
                        text = String.format(Locale.US,
                                "孔距 %.2f · 两点直读（轴线拟合失败，读两拾取点距离）· %s",
                                d, solidHint);
                        label = String.format(Locale.US, "距 %.2f", d);
                    } else {
                        text = solidHint.isEmpty() ? "正在拟合两条轴线…" : solidHint;
                    }
                } else {
                    complete = true;
                    SolidMeasure.AxesGap g = SolidMeasure.axesGap(axisPicks[0], axisPicks[1]);
                    if (g == null) {
                        text = "孔距：轴线无效，请重新取点";
                    } else {
                        if (g.parallel) {
                            text = String.format(Locale.US,
                                    "孔距 %.2f · Ø %.2f / Ø %.2f · 轴线平行",
                                    g.dist, axisPicks[0].diameter(), axisPicks[1].diameter());
                        } else {
                            text = String.format(Locale.US,
                                    "孔距 %.2f · Ø %.2f / Ø %.2f · 轴线夹角 %.2f°（公垂线）",
                                    g.dist, axisPicks[0].diameter(), axisPicks[1].diameter(),
                                    g.angleDeg);
                        }
                        label = String.format(Locale.US, "孔距 %.2f", g.dist);
                    }
                }
            } else if (kind == 8) {                     // 点面距：第一点选面，第二点选点
                if (n < 2) {
                    text = "点面距：第 " + (n + 1) + " 步 · " + (n == 0
                            ? "先在参考面上取一点" : "再长按要量的点");
                } else {
                    complete = true;
                    float[] a = measurePts.get(0), b = measurePts.get(1);
                    // 聚合平面就绪时用平面中心与加权法线（比单面片法线稳）
                    SolidMeasure.Plane p1 = facePlane1;
                    double d = p1 != null
                            ? Math.abs((b[0] - p1.cx) * p1.nx + (b[1] - p1.cy) * p1.ny
                                    + (b[2] - p1.cz) * p1.nz)
                            : Math.abs((b[0] - a[0]) * gapNormal1[0]
                                    + (b[1] - a[1]) * gapNormal1[1] + (b[2] - a[2]) * gapNormal1[2]);
                    double straight = Math.sqrt(Math.pow(b[0] - a[0], 2)
                            + Math.pow(b[1] - a[1], 2) + Math.pow(b[2] - a[2], 2));
                    text = String.format(Locale.US,
                            "垂直距离 %.2f（沿第一面法线） · 两点直线 %.2f", d, straight);
                    label = String.format(Locale.US, "%.2f", d);
                }
            } else if (kind == 9) {                     // 轴面距：第一点定轴线，第二点任意
                if (n < 2) {
                    text = solidHint.isEmpty()
                            ? "轴面距：第 " + (n + 1) + " 步 · " + (n == 0
                            ? "先点孔壁 / 圆柱面拟合轴线" : "再点目标面 / 点") : solidHint;
                } else if (axisPicks[0] == null) {
                    if (fitFailed()) {
                        complete = true;
                        float[] a = measurePts.get(0), b = measurePts.get(1);
                        double d = SolidMeasure.directDistance(a, b);
                        text = String.format(Locale.US,
                                "轴点距 %.2f · 两点直读（轴线拟合失败）· %s", d, solidHint);
                        label = String.format(Locale.US, "距 %.2f", d);
                    } else {
                        text = solidHint.isEmpty() ? "正在拟合轴线…" : solidHint;
                    }
                } else {
                    complete = true;
                    SolidMeasure.Cylinder c = axisPicks[0];
                    double[] ap = SolidMeasure.axisPoint(c, measurePts.get(1));
                    text = String.format(Locale.US,
                            "垂距 %.2f · 轴向 %.2f · Ø %.2f 轴 %s",
                            ap[0], ap[1], c.diameter(), c.axisName());
                    label = String.format(Locale.US, "垂距 %.2f", ap[0]);
                }
            } else if (kind == 10) {                    // 体积 / 表面积
                if (volumeState == 2) {
                    complete = true;
                    text = String.format(Locale.US,
                            "体积 %.1f · 表面积 %.1f（闭合网格估算 · 模型单位）",
                            meshVolume, meshArea);
                    label = String.format(Locale.US, "V %.0f", meshVolume);
                } else {
                    text = "体积：正在后台累加网格…";
                }
            } else if (kind == 11) {                    // 垂直距离（v1.6.4）
                if (n < 2) {
                    text = "垂直距离：已取 1 点 · 请在另一高度（另一面）再取一点，自动读垂直高度差";
                } else {
                    complete = true;
                    float[] a = measurePts.get(0), b = measurePts.get(1);
                    int u = upAxis();
                    SolidMeasure.Vertical v = SolidMeasure.verticalDistance(a, b, u);
                    if (v == null) {
                        text = "垂直距离：取点无效，请重新长按";
                    } else if (v.vertical < 1e-4) {
                        text = String.format(Locale.US,
                                "垂直距离 0.00 · 两点在同一高度 · 水平偏移 %.2f"
                                        + "（ΔX %.2f ΔY %.2f ΔZ %.2f）· 量板厚请在上下两面各取一点",
                                v.horizontal, v.dx, v.dy, v.dz);
                        label = "0.00";
                    } else {
                        String axis = u == 2 ? "Z（厚度方向）" : "Y（高度方向）";
                        // v1.6.5：三轴绝对值列全，横放/倾斜板件可直接读对应轴分量；
                        // 需要「沿任意方向」的板厚请用「任意垂距」模式（三点定面）。
                        text = String.format(Locale.US,
                                "垂直距离 %.2f · 水平 %.2f · 空间 %.2f · 沿%s · "
                                        + "|ΔX| %.2f |ΔY| %.2f |ΔZ| %.2f · "
                                        + "沿两点连线投影 %.2f · 倾斜板件请用「任意垂距」",
                                v.vertical, v.horizontal, v.straight, axis,
                                Math.abs(v.dx), Math.abs(v.dy), Math.abs(v.dz), v.straight);
                        label = String.format(Locale.US, "垂距 %.2f", v.vertical);
                    }
                }
            } else if (kind == 12) {                    // 点到线距离（v1.6.5 清单1）
                if (n < 3) {
                    text = "点到线距离：已取 " + n + "/3 点 · 前两点定基准直线，第三点为待测点";
                } else {
                    float[] a = measurePts.get(0), b = measurePts.get(1), p = measurePts.get(2);
                    SolidMeasure.PointLine r = SolidMeasure.pointLine(a, b, p);
                    if (r == null) {
                        text = "点到线距离：前两点重合，请重新取基准线两端点";
                    } else {
                        complete = true;
                        String where = r.inside ? "垂足在线段内"
                                : "垂足在线段延长线上（线段最近距离 " + String.format(Locale.US, "%.2f", r.segDist) + "）";
                        text = String.format(Locale.US,
                                "点到线 %.2f · 线段距 %.2f · %s · 基准线长 %.2f · "
                                        + "到两端 %.2f / %.2f（纯坐标计算，无需拟合）",
                                r.lineDist, r.segDist, where, r.abLen, r.pa, r.pb);
                        label = String.format(Locale.US, "⊥ %.2f", r.lineDist);
                    }
                }
            } else if (kind == 13) {                    // 任意方向垂直距离（v1.6.5 清单2）
                if (n < 4) {
                    text = "任意垂距：已取 " + n + "/4 点 · 前三点定参考面，第四点为待测点"
                            + "（倾斜 / 横放板件也能读真实厚度）";
                } else {
                    float[] a = measurePts.get(0), b = measurePts.get(1);
                    float[] c = measurePts.get(2), p = measurePts.get(3);
                    SolidMeasure.PlanePt r = SolidMeasure.planePoint(a, b, c, p, upAxis());
                    if (r == null) {
                        text = "任意垂距：前三点共线，无法确定参考面 · 请取面上不共线的三点";
                    } else {
                        complete = true;
                        String cmp = r.tiltDeg > 8.0
                                ? String.format(Locale.US, "（与竖直轴夹角 %.1f°；沿竖直轴仅 %.2f，"
                                                + "旧「垂距」会读小）", r.tiltDeg, r.upProj)
                                : "（参考面与竖直轴垂直）";
                        text = String.format(Locale.US,
                                "垂直距离 %.2f · 法线 (%.2f, %.2f, %.2f) %s · "
                                        + "空间 %.2f · ΔX %.2f ΔY %.2f ΔZ %.2f · 三点定面，方向任意",
                                r.dist, r.normal[0], r.normal[1], r.normal[2], cmp,
                                r.straight, r.dx, r.dy, r.dz);
                        label = String.format(Locale.US, "⊥ %.2f", r.dist);
                    }
                }
            } else if (kind == 14) {                    // 面周长（v1.12.0）
                FaceOutline o = outline;
                if (o != null && o.ok()) {
                    complete = true;
                    String sz = o.sizeText();
                    int loops = o.loopCount;
                    StringBuilder b = new StringBuilder();
                    b.append(String.format(Locale.US, "周长 %.2f", o.perimeter));
                    if (o.corners >= 3) b.append(" · ").append(o.corners).append(" 边");
                    if (!sz.isEmpty()) {
                        b.append(" · ").append(sz);
                    } else if (o.sides.length > 0) {
                        b.append(" · 边长");
                        int show = Math.min(4, o.sides.length);
                        for (int i = 0; i < show; i++)
                            b.append(String.format(Locale.US, " %s%.2f", i == 0 ? "" : "/", o.sides[i]));
                        if (o.sides.length > show) b.append("…");
                    }
                    if (o.area > 0) b.append(String.format(Locale.US, " · 面积 %.2f", o.area));
                    if (loops > 1) {
                        b.append(String.format(Locale.US, " · 含 %d 个内环（合计 %.2f）",
                                loops - 1, o.totalPerimeter));
                    }
                    String rect = o.rectangular() ? " · 矩形面" : "";
                    text = b.append(rect)
                            .append(" · 轮廓已描在模型上（模型单位）").toString();
                    label = String.format(Locale.US, "周长 %.2f", o.perimeter);
                } else {
                    text = outlineHint.isEmpty()
                            ? "面周长：长按一个平面（板面 / 端面 / 图框内平面），自动提取轮廓求周长"
                            : "面周长：" + outlineHint + " · 曲面 / 球面没有可展开的轮廓";
                }
            } else if (kind == 15) {                    // 多面面积（v1.14.0）
                if (multiAreas.isEmpty()) {
                    text = multiHint.isEmpty()
                            ? "多面面积：长按第一个平面开始，连续点多个面逐面累计（算料 / 喷涂面积）"
                            : "多面面积：" + multiHint;
                } else {
                    complete = true;
                    double sum = 0;
                    StringBuilder b = new StringBuilder("逐面 ");
                    int show = Math.min(6, multiAreas.size());
                    for (int i = 0; i < multiAreas.size(); i++) {
                        float a = multiAreas.get(i);
                        sum += a;
                        if (i < show)
                            b.append(String.format(Locale.US, "%s%.1f", i == 0 ? "" : "/", a));
                    }
                    if (multiAreas.size() > show) b.append("…");
                    b.append(String.format(Locale.US,
                            "\n合计 %.2f · %d 个面（模型单位²，逐面轮廓已描在模型上）",
                            sum, multiAreas.size()));
                    if (!multiHint.isEmpty()
                            && (multiHint.startsWith("该点") || multiHint.startsWith("没有")))
                        b.append('\n').append(multiHint);
                    text = b.toString();
                    label = String.format(Locale.US, "Σ %.2f", sum);
                }
            } else if (kind == 16) {                    // 一圈周长（v1.14.0）
                if ("circle".equals(circKind)) {
                    complete = true;
                    SolidMeasure.Cylinder c = circCyl;
                    String arc = c.arcDeg < 300f
                            ? String.format(Locale.US, " · 局部弧段 %.0f°（按拟合圆推整圈）", c.arcDeg)
                            : "";
                    text = String.format(Locale.US,
                            "一圈周长 %.2f · Ø %.2f · R %.2f · 轴 %s%s\n"
                                    + "周长 = π × 直径（模型单位；锥面取拟合均值）",
                            circLen, c.diameter(), c.radius, c.axisName(), arc);
                    label = String.format(Locale.US, "周长 %.2f", circLen);
                } else if ("loop".equals(circKind)) {
                    complete = true;
                    int nv = circLoop.length / 3;
                    text = String.format(Locale.US,
                            "一圈周长 %.2f · %d 顶点 · 复杂轮廓（离点最近的环已描在模型上）%s\n"
                                    + "（模型单位；不规则孔 / 垫片外形按实际边界累加）",
                            circLen, nv, circHint.isEmpty() ? "" : " · " + circHint);
                    label = String.format(Locale.US, "周长 %.2f", circLen);
                } else {
                    text = circHint.isEmpty()
                            ? "一圈周长：点圆柱 / 孔壁读 π×Ø；点复杂轮廓（腰形孔、多边形孔、垫片）边附近，自动取最近的闭合环求周长"
                            : "一圈周长：" + circHint;
                }
            } else if (kind == 17) {                    // 胶条圈长（v1.14.3）
                if ("slice".equals(profKind)) {
                    complete = true;
                    text = String.format(Locale.US,
                            "胶条圈长 %.2f · %s\n"
                                    + "（粘圈胶条沿圈中心线一周的展开长度 = (外圈周长+内圈周长)/2，"
                                    + "外圈 / 内圈已描在模型上）",
                            profLen, profHint.isEmpty() ? "环已描出" : profHint);
                    label = String.format(Locale.US, "圈长 %.2f", profLen);
                } else {
                    text = profHint.isEmpty()
                            ? "胶条圈长：点在粘好的胶条圈（O 形圈、方条圈、椭圆圈、D 形圈）上，"
                              + "自动量胶条展开长度；未粘圈的直条用「两点距离」量"
                            : "胶条圈长：" + profHint;
                }
            } else {                                    // 两点距离（原有）
                if (n == 1) {
                    text = "已取 1 点 · 请长按取第二点";
                } else {
                    complete = true;
                    float[] a = measurePts.get(0), b = measurePts.get(1);
                    float dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
                    double d = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    text = String.format(Locale.US,
                            "距离 %.2f · ΔX %.2f · ΔY %.2f · ΔZ %.2f", d, dx, dy, dz);
                    label = String.format(Locale.US, "%.2f", d);
                }
            }
        }
        if (measureListener != null) {
            // 主数值放顶栏右侧（第一个 " · " 之前），其余明细放左侧，形成二级信息左右分栏
            String first = text, rest = "";
            int nl = text.indexOf('\n');
            if (nl >= 0) { first = text.substring(0, nl); rest = text.substring(nl + 1); }
            int sep = first.indexOf(" · ");
            String main = sep < 0 ? first : first.substring(0, sep);
            StringBuilder detail = new StringBuilder();
            if (sep >= 0) detail.append(first.substring(sep + 3));
            if (!rest.isEmpty()) {
                if (detail.length() > 0) detail.append(" · ");
                detail.append(rest);
            }
            // 缓存完整结果供测量记录使用
            if (complete) {
                lastMode = modeName;
                lastMain = main;
                lastDetail = detail.toString();
            } else {
                lastMain = "";
            }
            measureListener.onMeasureChanged(main, detail.toString());
        }
        if (overlay != null) overlay.setLabel(label);
    }

    // ---------- 测量记录支撑 ----------
    private String lastMode = "", lastMain = "", lastDetail = "";

    public static final class CompleteResult {
        public String mode, main, detail;
    }

    /** 最近一次完整测量结果（无则返回 null）。 */
    public CompleteResult lastCompleteResult() {
        if (lastMain == null || lastMain.isEmpty()) return null;
        CompleteResult r = new CompleteResult();
        r.mode = lastMode; r.main = lastMain; r.detail = lastDetail;
        return r;
    }

    // ---------- GL 快照导出 ----------
    /** 快照回调（UI 线程）。 */
    public interface SnapshotCallback { void onReady(android.graphics.Bitmap bmp); }

    /**
     * 请求当前帧快照：在 GL 线程渲染完成后 glReadPixels 读回，
     * 回调发生在 UI 线程；同一时间只保留最后一次请求。
     */
    public void requestSnapshot(final SnapshotCallback cb) {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.requestSnapshot(cb); }
        });
    }

    private float spacing(MotionEvent e) {
        float dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
        return (float) Math.hypot(dx, dy);
    }

    private float clampZoom(float z) { return Math.max(0.05f, Math.min(z, 50f)); }

    /**
     * v1.10.0：把差异着色应用到当前模型——只换顶点色，几何 / 视角 / 测量状态全部保留，
     * 用户对比时可以继续旋转、剖面、量尺寸。
     */
    public void applyDiffColors(float[] colors) {
        if (colors == null || currentMesh == null
                || colors.length != currentMesh.positions.length) return;
        if (!diffActive) {
            diffBackupColors = currentMesh.colors == null ? null : currentMesh.colors.clone();
            diffActive = true;
        }
        currentMesh.colors = colors;
        final float[] c = colors;
        queueEvent(new Runnable() {
            @Override public void run() { renderer.updateVertexColors(c); }
        });
        requestRender();
    }

    /** 退出对比：恢复模型原色（原本没有颜色就回到统一灰白）。 */
    public void exitDiffColors() {
        if (!diffActive) return;
        diffActive = false;
        final float[] back = diffBackupColors;
        diffBackupColors = null;
        if (currentMesh != null) currentMesh.colors = back;
        queueEvent(new Runnable() {
            @Override public void run() { renderer.updateVertexColors(back); }
        });
        requestRender();
    }

    public boolean isDiffActive() { return diffActive; }

    /** 当前网格（3D 对比里作为基准 A）。 */
    public MeshParser.Mesh getCurrentMesh() { return currentMesh; }

    /** v1.11.0：当前性能档位（供 Activity 提示用户）。 */
    public int qualityLevel() { return lastLevel; }

    public void setMesh(MeshParser.Mesh m) {
        if (m == null || m.positions == null || m.positions.length == 0) return;
        currentMesh = m;
        diffActive = false;
        diffBackupColors = null;
        explodeT = 0f;      // 新模型的零件下标全部变了，爆炸状态作废
        explodeTree = null;
        partTrans.clear();  // 透明集合同样作废
        for (int i = 0; i < bookmarks.length; i++) bookmarks[i] = null;  // 书签也跟着换模型
        // v1.11.0：按「网格估算常驻内存 vs 可用堆」自动定性能档位
        lastLevel = DeviceMemory.levelForMesh(m.positions.length);
        centeredPos = new float[m.positions.length];
        // 特征索引必须与 renderer 的顶点数组使用同一套「居中后的局部坐标」
        final float[] centered = new float[m.positions.length];
        float cx = m.centerX(), cy = m.centerY(), cz = m.centerZ();
        for (int i = 0; i < m.positions.length; i += 3) {
            centered[i] = m.positions[i] - cx;
            centered[i + 1] = m.positions[i + 1] - cy;
            centered[i + 2] = m.positions[i + 2] - cz;
        }
        modelRadius = Math.max(m.radius(), 1e-6f);
        renderer.setMesh(m, centered);
        volumeState = 0;          // 新网格：体积 / 表面积需要重算
        meshVolume = 0;
        meshArea = 0;
        clearMeasure();
        endPick();
        // 平滑法线 / 特征边：STL 是逐面法线，圆柱面会变成一格一格的色带；
        // 平滑后曲面连续，硬边靠特征边勾出来。计算量在后台线程，不挡首帧。
        // v1.11.0：内存水位不足时按档位裁剪这两步，避免大装配体把堆撑爆。
        final int gen = ++meshGen;
        final float[] enhancePos = centered;
        final float[] rawNormals = m.normals;
        final int level = lastLevel;
        if (Perf.smoothNormals(level) || Perf.featureEdges(level)) {
            new Thread(new Runnable() {
                @Override public void run() {
                    float[] sm = null, ed = null;
                    try {
                        if (Perf.smoothNormals(level))
                            sm = MeshEnhance.smoothNormals(enhancePos, rawNormals, 35f);
                        if (Perf.featureEdges(level))
                            ed = MeshEnhance.featureEdges(enhancePos, rawNormals, 25f);
                    } catch (Throwable ignore) {
                        // 增强是锦上添花，失败就保持原始法线/不描边
                    }
                    final float[] fsm = sm, fed = ed;
                    queueEvent(new Runnable() {
                        @Override public void run() {
                            if (gen != meshGen) return;   // 已经换成别的模型，丢弃这次结果
                            renderer.applyEnhance(fsm, fed);
                        }
                    });
                }
            }, "mesh-enhance").start();
        } else {
            // 省内存档：不启用增强，GL 线程上把边缓冲清空（与 setMesh 的线程模型一致）
            queueEvent(new Runnable() {
                @Override public void run() { renderer.applyEnhance(null, null); }
            });
        }
        if (Perf.pickIndex(level)) {
            new Thread(new Runnable() {
                @Override public void run() {
                    final PickIndex idx = PickIndex.build3D(centered, Perf.pickCellLimit(level));
                    post(new Runnable() {
                        @Override public void run() { pickIndex = idx; }
                    });
                }
            }, "mesh-pick-index").start();
        } else {
            // 省内存档：只建 BVH，长按照样能取到表面点（不吸附圆心/交点）
            new Thread(new Runnable() {
                @Override public void run() {
                    final PickIndex idx = PickIndex.bvhOnly(centered);
                    post(new Runnable() {
                        @Override public void run() { pickIndex = idx; }
                    });
                }
            }, "mesh-bvh-only").start();
        }
    }

    public void resetView() {
        queueEvent(new Runnable() {
            @Override public void run() { renderer.resetRotation(); }
        });
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        pickCtl.onDetach();
    }

    // ================================================================
    // 测量标注层：普通 View 覆盖在 GLSurfaceView 上，随旋转实时更新
    // ================================================================
    public static class MeasureOverlay extends View {
        private float[] pts = new float[0];
        /** 垂直距离段（屏幕坐标 x1,y1,x2,y2）：面距 / 点面距 / 轴面距的主线。 */
        private float[] perp = new float[0];
        /** v1.12.0 面周长：面轮廓折线（屏幕坐标，按线段对存放）。 */
        private float[] outlinePts = new float[0];
        private String label = "";
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint footPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint txtPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        /** 尺寸线两端的界线（工程图尺寸标注的样子）。 */
        private final Paint capPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public MeasureOverlay(Context c) {
            super(c);
            capPaint.setStyle(Paint.Style.STROKE);
            capPaint.setColor(0xFFFFE082);
            capPaint.setStrokeWidth(3.5f);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setColor(0xFFFFB300);
            linePaint.setStrokeWidth(3f);
            // 两拾取点之间的连线：细虚线，只作参考；主数值线是垂直段
            dashPaint.setStyle(Paint.Style.STROKE);
            dashPaint.setColor(0x99FFB300);
            dashPaint.setStrokeWidth(2f);
            dashPaint.setPathEffect(new DashPathEffect(new float[]{10f, 8f}, 0f));
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(0xFFFFB300);
            footPaint.setStyle(Paint.Style.STROKE);
            footPaint.setColor(0xFFFFB300);
            footPaint.setStrokeWidth(3f);
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(0xDD212121);
            txtPaint.setStyle(Paint.Style.FILL);
            txtPaint.setColor(0xFFFFE082);
            txtPaint.setTextSize(34f);
            txtPaint.setTypeface(Typeface.DEFAULT_BOLD);
        }

        /** lbl / perpSeg 传 null 表示只更新对应部分、保留已有值。 */
        void setData(float[] p, float[] perpSeg, String lbl) {
            String next = lbl == null ? label : lbl;
            float[] np = perpSeg == null ? perp : perpSeg;
            if (Arrays.equals(pts, p) && Arrays.equals(perp, np) && label.equals(next)) return;
            pts = p;
            perp = np;
            label = next;
            invalidate();
        }

        void setData(float[] p, String lbl) { setData(p, null, lbl); }

        /** 面轮廓折线：x0,y0,x1,y1,x1,y1,x2,y2…（逐段展开，画起来不用再判断闭合）。 */
        void setOutline(float[] poly) {
            float[] np = poly == null ? new float[0] : poly;
            if (Arrays.equals(outlinePts, np)) return;
            outlinePts = np;
            invalidate();
        }

        void setLabel(String lbl) { setData(pts, null, lbl); }

        @Override public boolean onTouchEvent(MotionEvent e) { return false; }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int n = pts.length / 2;
            if (n == 0) return;
            for (int i = 0; i < n; i++) canvas.drawCircle(pts[i * 2], pts[i * 2 + 1], 8f, dotPaint);
            if (outlinePts.length >= 6) {
                // 面轮廓：逐段画闭合折线，数值标签放在轮廓形心上方
                float sxs = 0f, sys = 0f;
                int cnt = 0;
                for (int i = 0; i + 3 < outlinePts.length; i += 4) {
                    canvas.drawLine(outlinePts[i], outlinePts[i + 1],
                            outlinePts[i + 2], outlinePts[i + 3], capPaint);
                    sxs += outlinePts[i];
                    sys += outlinePts[i + 1];
                    cnt++;
                }
                if (!label.isEmpty() && cnt > 0) {
                    float mx = sxs / cnt, my = sys / cnt;
                    float w = txtPaint.measureText(label);
                    float bw = w + 22f, bh = 44f;
                    float lbx = mx - bw / 2f, by = my - bh - 14f;
                    if (by < 4f) by = my + 14f;
                    canvas.drawRoundRect(lbx, by, lbx + bw, by + bh, 8f, 8f, bgPaint);
                    canvas.drawText(label, mx - w / 2f, by + bh - 12f, txtPaint);
                }
                return;
            }
            boolean hasPerp = perp.length == 4;
            // 尺寸线端点：从实际测量段向外偏移，做成工程图式的「引出线 + 尺寸线」，
            // 顶视时测量段投影几乎缩成一个点，偏移后数值与界线仍然看得见。
            float dimX1 = 0, dimY1 = 0, dimX2 = 0, dimY2 = 0;
            if (hasPerp) {
                // 参考：两拾取点连线（细虚线）
                if (n >= 2) canvas.drawLine(pts[0], pts[1], pts[2], pts[3], dashPaint);
                float dx = perp[2] - perp[0], dy = perp[3] - perp[1];
                float len = (float) Math.sqrt(dx * dx + dy * dy);
                float ux, uy;
                if (len > 1f) { ux = -dy / len; uy = dx / len; }
                else { ux = 0f; uy = 1f; }
                float off = 40f;
                dimX1 = perp[0] + ux * off; dimY1 = perp[1] + uy * off;
                dimX2 = perp[2] + ux * off; dimY2 = perp[3] + uy * off;
                // 两条引出线
                canvas.drawLine(perp[0], perp[1], dimX1, dimY1, dashPaint);
                canvas.drawLine(perp[2], perp[3], dimX2, dimY2, dashPaint);
                // 主尺寸线 + 两端短界线
                canvas.drawLine(dimX1, dimY1, dimX2, dimY2, linePaint);
                if (len > 1f) {
                    float h = 9f;
                    canvas.drawLine(dimX1 - ux * h, dimY1 - uy * h,
                            dimX1 + ux * h, dimY1 + uy * h, capPaint);
                    canvas.drawLine(dimX2 - ux * h, dimY2 - uy * h,
                            dimX2 + ux * h, dimY2 + uy * h, capPaint);
                }
                // 足点（实际测量段上不属于任何拾取点的那一端）画空心圆
                float m1 = minDistTo(perp[0], perp[1]);
                float m2 = minDistTo(perp[2], perp[3]);
                float fx, fy;
                if (m1 >= m2) { fx = perp[0]; fy = perp[1]; } else { fx = perp[2]; fy = perp[3]; }
                canvas.drawCircle(fx, fy, 8f, footPaint);
            } else {
                for (int i = 1; i < n; i++) {
                    canvas.drawLine(pts[(i - 1) * 2], pts[(i - 1) * 2 + 1],
                            pts[i * 2], pts[i * 2 + 1], linePaint);
                }
            }
            if (!label.isEmpty()) {
                float mx, my;
                if (hasPerp) {
                    mx = (dimX1 + dimX2) / 2f;
                    my = (dimY1 + dimY2) / 2f;
                } else if (n >= 2) {
                    mx = (pts[0] + pts[2]) / 2f;
                    my = (pts[1] + pts[3]) / 2f;
                    if (n > 2) { mx = pts[(n - 1) * 2]; my = pts[(n - 1) * 2 + 1]; }
                } else {
                    mx = pts[0];
                    my = pts[1];
                }
                float w = txtPaint.measureText(label);
                float bw = w + 22f, bh = 44f;
                float lbx = mx - bw / 2f, by = my - bh - 14f;
                if (by < 4f) by = my + 14f;      // 贴到屏幕顶端时把标签放到线下方
                canvas.drawRoundRect(lbx, by, lbx + bw, by + bh, 8f, 8f, bgPaint);
                canvas.drawText(label, mx - w / 2f, by + bh - 12f, txtPaint);
            }
        }

        private static float sq(float v) { return v * v; }

        /** 点到所有已拾取点的最小屏幕距离（判断垂直段端点是不是垂足）。 */
        private float minDistTo(float x, float y) {
            float best = Float.MAX_VALUE;
            for (int i = 0; i * 2 + 1 < pts.length; i++) {
                float d = sq(pts[i * 2] - x) + sq(pts[i * 2 + 1] - y);
                if (d < best) best = d;
            }
            return best;
        }
    }

    // ================================================================
    // GL 渲染器
    // ================================================================
    class Renderer implements GLSurfaceView.Renderer {

        private volatile SnapshotCallback snapCb;

        /** 请求下一帧渲染完成后读回像素（GL 线程内生效）。 */
        void requestSnapshot(SnapshotCallback cb) { snapCb = cb; }

        private final float[] proj = new float[16];
        private final float[] view = new float[16];
        private final float[] model = new float[16];
        private final float[] mvp = new float[16];
        private final float[] rotX = new float[16];
        private final float[] rotY = new float[16];

        // 拾取所需快照（每帧末更新，供 GL 线程查询使用）
        private final float[] curMvp = new float[16];
        private final float[] curModel = new float[16];
        private float[] localPos;
        private float curCamZ = 3f;
        private int vw = 1, vh = 1;

        // 放大镜局部帧（仅 192×192，避免全屏 glReadPixels）
        private static final int PATCH = 192;
        private Bitmap patchBmp;
        private ByteBuffer patchBuf;
        private int[] patchPixels;

        private FloatBuffer posBuf, norBuf, colBuf;
        private int triangleCount = 0;
        private FloatBuffer wireBuf;
        private int wireCount = 0;
        /** 特征边（台阶、端面、轮廓）：MeshEnhance 提取，用来给手机上「描边」。 */
        private FloatBuffer edgeBuf;
        private int edgeCount = 0;
        private int program;
        private int uMvp, uModel, uLightDir, uColor, uClipOn, uClipN, uClipD, uUnlit, uAlpha,
                aPos, aNormal, aColor;

        // 剖面填充盖四边形（局部坐标，轴/位置变化时重建）
        private FloatBuffer capPosBuf, capNorBuf;
        private int capAxis = -1;
        private float capOffset = Float.NaN;
        private float[] capNormalArr;

        private float camDist = 3f;
        private float meshRadius = 1f;
        private boolean meshZUp = true;
        private float aspect = 1f;

        void setMesh(MeshParser.Mesh m, float[] centered) {
            triangleCount = m.triangleCount();
            meshRadius = Math.max(m.radius(), 1e-6f);
            meshZUp = m.zUp;
            localPos = centered;
            posBuf = floatBuffer(centered);
            norBuf = floatBuffer(m.normals);
            baseNormals = m.normals;
            activeNormals = m.normals;
            baseColors = m.hasColors() ? m.colors : null;
            // v1.7.0：解析器读出的每顶点 RGB；无颜色数据时 colBuf=null，回退原灰白
            colBuf = m.hasColors() ? floatBuffer(m.colors) : null;
            edgeBuf = null;
            edgeCount = 0;
            buildWire(centered);
            // 换模型后旧的逐件缓冲（按三角形下标重排）全部失效
            explodeReady = false;
            exPosBuf = exNorBuf = exColBuf = null;
            exStart = new int[0];
            exCount = new int[0];
            exDir = new float[0];
            explodeT = 0f;
            camDist = meshRadius * 2.8f;
            Matrix.setIdentityM(rotAccum, 0);
            zoom = 1f;
            requestRender();
        }

        /**
         * v1.10.0：只换顶点色，不动几何 / 视角 / 测量——用于 3D 差异对比着色与退出还原。
         * colors 为 null 或长度不符时回退到原灰白。
         */
        void updateVertexColors(float[] colors) {
            if (localPos == null || colors == null || colors.length != localPos.length) {
                colBuf = null;
            } else {
                colBuf = floatBuffer(colors);
            }
            requestRender();
        }

        /**
         * 平滑法线 + 特征边（在后台线程算好，GL 线程只换 buffer）。
         * 首帧仍用原始法线，算完自动变平滑，不会卡住打开速度。
         */
        void applyEnhance(float[] smoothedNormals, float[] edges) {
            if (smoothedNormals != null && smoothedNormals.length == norBuf.capacity()) {
                norBuf = floatBuffer(smoothedNormals);
                activeNormals = smoothedNormals;
            }
            if (edges != null && edges.length >= 6) {
                edgeBuf = floatBuffer(edges);
                edgeCount = edges.length / 3;
            } else {
                edgeBuf = null;
                edgeCount = 0;
            }
            requestRender();
        }

        /** 线框索引：每个三角形 3 条边展开为 6 个顶点；超大网格跳过以免占用过多内存。 */
        private void buildWire(float[] p) {
            int tri = p.length / 9;
            if (tri > 60000) { wireBuf = null; wireCount = 0; return; }
            float[] w = new float[tri * 18];
            int k = 0;
            for (int i = 0; i + 8 < p.length; i += 9) {
                int a = i, b = i + 3, c = i + 6;
                for (int q = 0; q < 3; q++) w[k++] = p[a + q];
                for (int q = 0; q < 3; q++) w[k++] = p[b + q];
                for (int q = 0; q < 3; q++) w[k++] = p[b + q];
                for (int q = 0; q < 3; q++) w[k++] = p[c + q];
                for (int q = 0; q < 3; q++) w[k++] = p[c + q];
                for (int q = 0; q < 3; q++) w[k++] = p[a + q];
            }
            wireBuf = floatBuffer(w);
            wireCount = tri * 6;
        }

        /** 正交视图预设：直接重建旋转累积矩阵，与手动旋转共用同一套坐标。 */
        void applyPendingPreset() {
            int p = pendingPreset;
            if (p < 0) return;
            pendingPreset = -1;
            float rx = 0f, ry = 0f;
            switch (p) {
                case 1: ry = 180f; break;       // 后
                case 2: rx = -90f; break;      // 上
                case 3: rx = 90f; break;       // 下
                case 4: ry = 90f; break;       // 右
                case 5: ry = -90f; break;      // 左
                case 6: ry = 45f; rx = -35f; break; // 等轴测
                default: break;                // 前
            }
            Matrix.setIdentityM(rotAccum, 0);
            if (ry != 0f) Matrix.rotateM(rotAccum, 0, ry, 0, 1, 0);
            if (rx != 0f) Matrix.rotateM(rotAccum, 0, rx, 1, 0, 0);
        }

        void resetRotation() {
            Matrix.setIdentityM(rotAccum, 0);
            zoom = 1f;
        }

        void rotateBy(float dx, float dy) {
            autoRotatePauseUntil = System.currentTimeMillis() + 1500L;
            float angle = meshRadius > 0 ? 180f / Math.max(getWidth(), getHeight()) : 0.4f;
            Matrix.setIdentityM(rotY, 0);
            Matrix.rotateM(rotY, 0, dx * angle, 0, 1, 0);
            Matrix.setIdentityM(rotX, 0);
            Matrix.rotateM(rotX, 0, dy * angle, 1, 0, 0);
            Matrix.multiplyMM(rotAccum, 0, rotX, 0, rotAccum, 0);
            Matrix.multiplyMM(rotAccum, 0, rotY, 0, rotAccum, 0);
        }

        // ---------------- v1.12.0 分屏多视图 ----------------
        private final float[][] splitMats = new float[4][16];
        /** 四格矩阵已初始化；未初始化前不进分屏分支，避免全零矩阵画出一帧空白。 */
        private boolean splitReady = false;
        private final float[] splitZooms = new float[4];
        private final float[] splitZoomBase = new float[4];

        void setSplitView(boolean on) {
            if (on && !splitMode) {
                // 进入分屏：左上沿用当前视角，其余给标准三视图
                System.arraycopy(rotAccum, 0, splitMats[0], 0, 16);
                Matrix.setIdentityM(splitMats[1], 0);                       // 前视
                Matrix.setIdentityM(splitMats[2], 0);
                Matrix.rotateM(splitMats[2], 0, -90f, 1, 0, 0);             // 顶视
                Matrix.setIdentityM(splitMats[3], 0);
                Matrix.rotateM(splitMats[3], 0, 90f, 0, 1, 0);              // 右视
                for (int q = 0; q < 4; q++) { splitZooms[q] = 1f; splitZoomBase[q] = 1f; }
                splitReady = true;
            }
            splitMode = on;
            requestRender();
        }

        void rotateQuadrant(int q, float dx, float dy) {
            if (q < 0 || q > 3) return;
            autoRotatePauseUntil = System.currentTimeMillis() + 1500L;
            float angle = 180f / Math.max(getWidth(), getHeight());
            Matrix.setIdentityM(rotY, 0);
            Matrix.rotateM(rotY, 0, dx * angle, 0, 1, 0);
            Matrix.setIdentityM(rotX, 0);
            Matrix.rotateM(rotX, 0, dy * angle, 1, 0, 0);
            Matrix.multiplyMM(splitMats[q], 0, rotX, 0, splitMats[q], 0);
            Matrix.multiplyMM(splitMats[q], 0, rotY, 0, splitMats[q], 0);
            requestRender();
        }

        void zoomQuadrantStart(int q) {
            if (q < 0 || q > 3) return;
            splitZoomBase[q] = splitZooms[q];
        }

        void zoomQuadrant(int q, float ratio) {
            if (q < 0 || q > 3 || ratio <= 0f) return;
            splitZooms[q] = clampZoom(splitZoomBase[q] * ratio);
            requestRender();
        }

        /** 把某一格恢复成标准三视图 / 当前主视角。 */
        void resetQuadrant(int q) {
            if (q < 0 || q > 3) return;
            if (q == 0) {
                System.arraycopy(rotAccum, 0, splitMats[q], 0, 16);
            } else {
                Matrix.setIdentityM(splitMats[q], 0);
                if (q == 2) Matrix.rotateM(splitMats[q], 0, -90f, 1, 0, 0);
                if (q == 3) Matrix.rotateM(splitMats[q], 0, 90f, 0, 1, 0);
            }
            splitZooms[q] = 1f;
            splitZoomBase[q] = 1f;
            requestRender();
        }

        // ---------------- v1.12.0 装配树：按零件过滤渲染 ----------------
        private float[] baseNormals, baseColors;
        /** 当前生效的法线（平滑后指向平滑结果）：隔离显示重建缓冲时沿用，避免曲面变回硬棱。 */
        private float[] activeNormals;

        /** keep 为 null 表示显示全部；否则只画 keep[i]==true 的三角形。 */
        void applyMask(boolean[] keep) {
            if (localPos == null || baseNormals == null) return;
            final float[] useNor = activeNormals != null && activeNormals.length == baseNormals.length
                    ? activeNormals : baseNormals;
            int n = localPos.length / 9;
            if (keep == null) {
                posBuf = floatBuffer(localPos);
                norBuf = floatBuffer(useNor);
                colBuf = baseColors != null ? floatBuffer(baseColors) : null;
                triangleCount = n;
                buildWire(localPos);
                requestRender();
                return;
            }
            int kept = 0;
            for (int i = 0; i < n; i++) if (i < keep.length && keep[i]) kept++;
            if (kept == 0 || kept == n) { applyMask(null); return; }
            float[] p = new float[kept * 9];
            float[] nr = new float[kept * 9];
            float[] cl = baseColors != null ? new float[kept * 9] : null;
            int k = 0;
            for (int i = 0; i < n; i++) {
                if (i >= keep.length || !keep[i]) continue;
                System.arraycopy(localPos, i * 9, p, k, 9);
                System.arraycopy(useNor, i * 9, nr, k, 9);
                if (cl != null) System.arraycopy(baseColors, i * 9, cl, k, 9);
                k += 9;
            }
            posBuf = floatBuffer(p);
            norBuf = floatBuffer(nr);
            colBuf = cl != null ? floatBuffer(cl) : null;
            triangleCount = kept;
            // 特征边 / 线框是按整体网格算的，过滤后下标对不上，先关掉（点「显示全部」会重建）
            edgeBuf = null;
            edgeCount = 0;
            wireBuf = null;
            wireCount = 0;
            requestRender();
        }

        // ---------------- v1.13.0 爆炸图 ----------------
        /** 爆炸程度 0..1；0 = 收拢（按原样整块绘制）。 */
        private volatile float explodeT = 0f;
        /** 爆炸缓冲已就绪（顶点按零件重排，逐件一段连续区间）。 */
        private boolean explodeReady = false;
        private FloatBuffer exPosBuf, exNorBuf, exColBuf;
        private int[] exStart = new int[0], exCount = new int[0];
        /** 每件的分离方向（单位向量，模型局部坐标）。 */
        private float[] exDir = new float[0];
        /** 100% 爆炸时每件的位移量（模型单位）。 */
        private float exShift = 1f;
        private final float[] offM = new float[16];
        private final float[] partModel = new float[16];
        private final float[] partMvp = new float[16];

        void setExplodeT(float t) {
            explodeT = Math.max(0f, Math.min(1f, t));
            requestRender();
        }

        boolean isExplodeReady() { return explodeReady; }

        // ---------------- v1.14.0 零件透明 ----------------
        /** 每件透明标记（与爆炸共用逐件重排缓冲与区间）。 */
        private boolean[] exTrans = new boolean[0];
        /** 透明件的不透明度：太低看不见，太高看不出内部结构。 */
        private static final float TRANSPARENT_ALPHA = 0.30f;

        void applyTransparency(java.util.Set<Integer> ids) {
            boolean[] t = new boolean[exStart.length];
            for (int i = 0; i < t.length; i++) t[i] = ids.contains(i);
            exTrans = t;
            requestRender();
        }

        void clearTransparency() {
            exTrans = new boolean[0];
            requestRender();
        }

        boolean hasTransparency() {
            for (boolean b : exTrans) if (b) return true;
            return false;
        }

        // ---------------- v1.14.0 视点书签 ----------------
        /** 主视图当前旋转矩阵快照（drawScene 主视图分支每帧同步，UI 线程安全读取）。 */
        private final float[] bookmarkSnap = new float[16];

        void clearExplode() {
            explodeReady = false;
            exPosBuf = exNorBuf = exColBuf = null;
            exStart = new int[0];
            exCount = new int[0];
            exDir = new float[0];
            exTrans = new boolean[0];
            explodeT = 0f;
            requestRender();
        }

        /**
         * 按零件重排顶点并计算分离方向。仅在开启爆炸时调用一次；
         * 面数超过 {@link #EXPLODE_MAX_TRIS} 时放弃（重排要额外拷两份顶点，内存不划算）。
         */
        void buildExplode(AssemblyTree.Result tree, float radius) {
            if (localPos == null || tree == null || tree.parts.size() < 2) {
                clearExplode();
                return;
            }
            int tri = localPos.length / 9;
            if (tri > EXPLODE_MAX_TRIS) {
                clearExplode();
                return;
            }
            final float[] useNor = activeNormals != null && activeNormals.length == localPos.length
                    ? activeNormals : baseNormals;
            if (useNor == null || useNor.length != localPos.length) { clearExplode(); return; }

            ArrayList<AssemblyTree.Part> ps = tree.parts;
            int n = ps.size();
            float[] pos = new float[tri * 9];
            float[] nor = new float[tri * 9];
            float[] col = baseColors != null && baseColors.length == localPos.length
                    ? new float[tri * 9] : null;
            int[] st = new int[n];
            int[] ct = new int[n];
            float[] dir = new float[n * 3];
            boolean[] tr = new boolean[n];
            int v = 0;   // 已写入的顶点数

            // 整体包围盒中心（爆炸以它为原点向外散开）
            float mnx = Float.MAX_VALUE, mny = Float.MAX_VALUE, mnz = Float.MAX_VALUE;
            float mxx = -Float.MAX_VALUE, mxy = -Float.MAX_VALUE, mxz = -Float.MAX_VALUE;
            for (AssemblyTree.Part p : ps) {
                if (p.triCount <= 0) continue;
                mnx = Math.min(mnx, p.minX); mxx = Math.max(mxx, p.maxX);
                mny = Math.min(mny, p.minY); mxy = Math.max(mxy, p.maxY);
                mnz = Math.min(mnz, p.minZ); mxz = Math.max(mxz, p.maxZ);
            }
            if (mnx > mxx) { mnx = mny = mnz = -radius; mxx = mxy = mxz = radius; }
            float cx = (mnx + mxx) / 2f, cy = (mny + mxy) / 2f, cz = (mnz + mxz) / 2f;

            // 同心件的兜底方向：沿整体最长轴，按序号左右交替
            float dxs = mxx - mnx, dys = mxy - mny, dzs = mxz - mnz;
            int longAxis = (dxs >= dys && dxs >= dzs) ? 0 : (dys >= dzs ? 1 : 2);
            float small = Math.max(radius * 0.02f, 1e-6f);
            boolean ok = true;

            for (int i = 0; i < n; i++) {
                AssemblyTree.Part p = ps.get(i);
                st[i] = v;
                if (p.tris == null || p.tris.length == 0) {     // 整体件：不拆
                    ok = false;
                    break;
                }
                for (int k = 0; k < p.tris.length; k++) {
                    int o = p.tris[k] * 9;
                    if (o < 0 || o + 9 > localPos.length) continue;
                    System.arraycopy(localPos, o, pos, v * 3, 9);
                    System.arraycopy(useNor, o, nor, v * 3, 9);
                    if (col != null) System.arraycopy(baseColors, o, col, v * 3, 9);
                    v++;
                }
                ct[i] = v - st[i];
                if (ct[i] == 0) { ok = false; break; }

                float px = (p.minX + p.maxX) / 2f - cx;
                float py = (p.minY + p.maxY) / 2f - cy;
                float pz = (p.minZ + p.maxZ) / 2f - cz;
                float len = (float) Math.sqrt(px * px + py * py + pz * pz);
                if (len < small) {
                    // 与整体中心重合：沿最长轴，按序号交替正负，避免多件叠在原点
                    px = longAxis == 0 ? 1f : 0f;
                    py = longAxis == 1 ? 1f : 0f;
                    pz = longAxis == 2 ? 1f : 0f;
                    float sign = (i % 2 == 0) ? 1f : -1f;
                    px *= sign; py *= sign; pz *= sign;
                    len = 1f;
                }
                dir[i * 3] = px / len;
                dir[i * 3 + 1] = py / len;
                dir[i * 3 + 2] = pz / len;
            }
            if (!ok || v == 0) { clearExplode(); return; }

            if (v * 9 != pos.length) {
                pos = Arrays.copyOf(pos, v * 9);
                nor = Arrays.copyOf(nor, v * 9);
                if (col != null) col = Arrays.copyOf(col, v * 9);
            }
            exPosBuf = floatBuffer(pos);
            exNorBuf = floatBuffer(nor);
            exColBuf = col != null ? floatBuffer(col) : null;
            exStart = st;
            exCount = ct;
            exDir = dir;
            exTrans = tr;
            exShift = Math.max(radius * 0.85f, 1e-6f);
            explodeReady = true;
            requestRender();
        }

        private FloatBuffer floatBuffer(float[] arr) {
            ByteBuffer bb = ByteBuffer.allocateDirect(arr.length * 4);
            bb.order(ByteOrder.nativeOrder());
            FloatBuffer fb = bb.asFloatBuffer();
            fb.put(arr);
            fb.position(0);
            return fb;
        }

        private int loadShader(int type, String src) {
            int s = GLES20.glCreateShader(type);
            GLES20.glShaderSource(s, src);
            GLES20.glCompileShader(s);
            return s;
        }

        @Override
        public void onSurfaceCreated(GL10 gl, EGLConfig configGL) {
            GLES20.glClearColor(0.07f, 0.07f, 0.07f, 1f);
            GLES20.glClearDepthf(1.0f);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glDepthFunc(GLES20.GL_LEQUAL);
            GLES20.glDepthMask(true);
            // CAD 网格中 REVERSED 面的绕序与外法线相反，背面剔除会挖掉大量面，故不剔除
            GLES20.glDisable(GLES20.GL_CULL_FACE);

            String vs =
                "uniform mat4 uMvp;\n" +
                "uniform mat4 uModel;\n" +
                "attribute vec3 aPos;\n" +
                "attribute vec3 aNormal;\n" +
                "attribute vec3 aColor;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec3 vLocal;\n" +
                "varying vec3 vColor;\n" +
                "void main() {\n" +
                "  gl_Position = uMvp * vec4(aPos, 1.0);\n" +
                "  vNormal = mat3(uModel) * aNormal;\n" +
                "  vLocal = aPos;\n" +
                "  vColor = aColor;\n" +
                "}\n";
            String fs =
                "precision mediump float;\n" +
                "uniform vec3 uLightDir;\n" +
                "uniform vec3 uColor;\n" +
                "uniform float uClipOn;\n" +
                "uniform vec3 uClipN;\n" +
                "uniform float uClipD;\n" +
                "uniform float uUnlit;\n" +
                "uniform float uAlpha;\n" +
                "varying vec3 vNormal;\n" +
                "varying vec3 vLocal;\n" +
                "varying vec3 vColor;\n" +
                "void main() {\n" +
                // 剖面：模型局部坐标下的轴对齐平面，保留 dot(n,p)-d >= 0 一侧
                "  if (uClipOn > 0.5 && dot(uClipN, vLocal) - uClipD < 0.0) discard;\n" +
                // 边线 / 线框：直接输出设定颜色，不参与光照，也不受模型原色影响
                "  if (uUnlit > 0.5) { gl_FragColor = vec4(uColor, 1.0); return; }\n" +
                "  vec3 n = normalize(vNormal);\n" +
                "  if (!gl_FrontFacing) n = -n;\n" +
                "  float diff = max(dot(n, normalize(uLightDir)), 0.0);\n" +
                "  float amb = 0.30;\n" +
                // 边缘光：法线越接近垂直视线越亮，圆柱/曲面轮廓会提起来，
                // 低多边形模型在手机小屏上不再是一片灰
                "  float rim = pow(1.0 - abs(n.z), 3.0);\n" +
                // v1.7.0：uColor 作为 tint（有原色时为 1,1,1），vColor 是文件自带的每顶点 RGB
                "  vec3 c = (uColor * vColor) * (amb + diff * 0.78 + rim * 0.22);\n" +
                "  gl_FragColor = vec4(c, uAlpha);\n" +
                "}\n";

            int vsId = loadShader(GLES20.GL_VERTEX_SHADER, vs);
            int fsId = loadShader(GLES20.GL_FRAGMENT_SHADER, fs);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program, vsId);
            GLES20.glAttachShader(program, fsId);
            GLES20.glLinkProgram(program);

            uMvp = GLES20.glGetUniformLocation(program, "uMvp");
            uModel = GLES20.glGetUniformLocation(program, "uModel");
            uLightDir = GLES20.glGetUniformLocation(program, "uLightDir");
            uColor = GLES20.glGetUniformLocation(program, "uColor");
            uClipOn = GLES20.glGetUniformLocation(program, "uClipOn");
            uClipN = GLES20.glGetUniformLocation(program, "uClipN");
            uClipD = GLES20.glGetUniformLocation(program, "uClipD");
            uUnlit = GLES20.glGetUniformLocation(program, "uUnlit");
            uAlpha = GLES20.glGetUniformLocation(program, "uAlpha");
            aPos = GLES20.glGetAttribLocation(program, "aPos");
            aNormal = GLES20.glGetAttribLocation(program, "aNormal");
            aColor = GLES20.glGetAttribLocation(program, "aColor");

            patchBmp = Bitmap.createBitmap(PATCH, PATCH, Bitmap.Config.ARGB_8888);
            patchPixels = new int[PATCH * PATCH];
            patchBuf = ByteBuffer.allocateDirect(PATCH * PATCH * 4).order(ByteOrder.nativeOrder());
        }

        /**
         * v1.7.0：绑定模型颜色。有原色且开关开启 → uColor=白(纯 tint)，aColor 指向颜色 VBO；
         * 否则 aColor 用常量 1（白），uColor 用原灰白。边线 / 线框 / 剖面盖都走后者。
         */
        private void bindModelColor(boolean useVertexColors) {
            if (aColor < 0) return;
            if (useVertexColors && colBuf != null) {
                GLES20.glEnableVertexAttribArray(aColor);
                GLES20.glVertexAttribPointer(aColor, 3, GLES20.GL_FLOAT, false, 0, colBuf);
                GLES20.glUniform3f(uColor, 1f, 1f, 1f);
            } else {
                GLES20.glDisableVertexAttribArray(aColor);
                GLES20.glVertexAttrib3f(aColor, 1f, 1f, 1f);
                GLES20.glUniform3f(uColor, 0.72f, 0.76f, 0.80f);
            }
        }

        /** 非模型几何（边线 / 线框 / 剖面盖）统一把 aColor 置为常量白，避免读到模型颜色 VBO 越界。 */
        private void bindConstantColor() {
            if (aColor < 0) return;
            GLES20.glDisableVertexAttribArray(aColor);
            GLES20.glVertexAttrib3f(aColor, 1f, 1f, 1f);
        }

        @Override
        public void onSurfaceChanged(GL10 gl, int w, int h) {
            GLES20.glViewport(0, 0, w, h);
            vw = w > 0 ? w : 1;
            vh = h > 0 ? h : 1;
            aspect = h > 0 ? (float) w / h : 1f;
        }

        /**
         * 画一帧模型。
         *
         * @param rot  旋转累积矩阵（分屏时每格一份）
         * @param zm   缩放倍率
         * @param asp  该格宽高比（分屏时是半屏的宽高比，不是整个视图的）
         * @param main 主视图：同时刷新方向指示器快照
         */
        private void drawScene(float[] rot, float zm, float asp, ClipPlane plane,
                               boolean drawCap, boolean main) {
            float z = camDist / Math.max(zm, 0.001f);
            // 爆炸后整体轮廓变大，相机同步后退，避免零件飞出画面
            if (explodeReady && explodeT > 0.001f) z *= (1f + 0.55f * explodeT);
            // near/far 按模型尺寸与相机距离动态计算：写死 0.01/1000 会让深度精度崩溃
            float nearPlane = Math.max(meshRadius * 0.02f, z - meshRadius * 1.8f);
            float farPlane = z + meshRadius * 3.0f;
            if (farPlane <= nearPlane * 1.05f) farPlane = nearPlane * 1.05f + meshRadius;
            Matrix.perspectiveM(proj, 0, 45f, asp, nearPlane, farPlane);
            Matrix.setLookAtM(view, 0, 0, 0, z, 0, 0, 0, 0, 1, 0);

            Matrix.setIdentityM(model, 0);
            Matrix.multiplyMM(model, 0, rot, 0, model, 0);
            if (meshZUp) Matrix.rotateM(model, 0, -90f, 1, 0, 0);

            // 快照给方向指示器（右下角 gizmo），节流：每帧至多一次 UI 重绘
            if (main) {
                synchronized (rotSnapshot) { System.arraycopy(model, 0, rotSnapshot, 0, 16); }
                synchronized (bookmarkSnap) { System.arraycopy(rot, 0, bookmarkSnap, 0, 16); }
                if (gizmo != null && !gizmoPending) {
                    gizmoPending = true;
                    final OrientationGizmo g = gizmo;
                    post(new Runnable() {
                        @Override public void run() { gizmoPending = false; g.invalidate(); }
                    });
                }
            }

            Matrix.multiplyMM(mvp, 0, view, 0, model, 0);
            Matrix.multiplyMM(mvp, 0, proj, 0, mvp, 0);

            GLES20.glUseProgram(program);
            GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
            GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0);
            GLES20.glUniform3f(uLightDir, 0.4f, 0.7f, 1.0f);
            GLES20.glUniform1f(uAlpha, 1f);
            // v1.14.0：透明零件与爆炸共用逐件路径（透明不移位，只做混合绘制）
            final boolean perPart = explodeReady && (explodeT > 0.001f || hasTransparency());
            final boolean useModelColors = (display3d.modelColors || diffActive)
                    && (perPart ? exColBuf != null : colBuf != null);
            // 爆炸时顶点缓冲是重排过的，颜色也必须指到同一套重排缓冲
            final FloatBuffer colBackup = colBuf;
            if (perPart && exColBuf != null) colBuf = exColBuf;
            bindModelColor(useModelColors);   // 替代原固定 uColor(0.72,0.76,0.80)
            GLES20.glUniform1f(uUnlit, 0f);
            setClipUniforms(plane);

            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, posBuf);
            GLES20.glEnableVertexAttribArray(aNormal);
            GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, norBuf);

            // 爆炸时线框 / 特征边 / 剖面盖用的是整块缓冲，逐件平移后对不上，先关掉
            final boolean wire = !perPart && display3d.wireframe && wireBuf != null && wireCount > 0;
            // 线框已经能看到全部三角形边，就没必要再叠特征边
            final boolean edge = !perPart && !wire && display3d.edges
                    && edgeBuf != null && edgeCount > 0;
            if (wire || edge) {
                // 实体稍微后退，线浮在表面之上，避免 z-fighting
                GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL);
                GLES20.glPolygonOffset(1f, 1f);
            }
            if (perPart) {
                GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, exPosBuf);
                GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, exNorBuf);
                drawExploded();
                colBuf = colBackup;     // 后续描边 / 剖面盖回到原缓冲
                // 恢复整块绘制的矩阵与属性，供后续描边 / 剖面盖使用
                GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0);
                GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0);
                GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, posBuf);
                GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, norBuf);
            } else {
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, triangleCount * 3);
            }
            if (wire || edge) GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL);

            if (wire || edge) {
                int bg = display3d.effectiveBg();
                int lum = (((bg >> 16) & 0xFF) * 299 + ((bg >> 8) & 0xFF) * 587
                        + (bg & 0xFF) * 114) / 1000;
                GLES20.glDisableVertexAttribArray(aNormal);
                GLES20.glVertexAttrib3f(aNormal, 0f, 0f, 1f);   // 常量法线
                bindConstantColor();                              // 边线 buffer 不读颜色 VBO
                GLES20.glUniform1f(uUnlit, 1f);
                if (edge) {
                    // 边描用深色：实体是浅灰（被照亮后 0.75~0.85），之前按背景取色
                    // 在深底上描浅灰 0.86，和表面几乎同色，小屏上根本看不见。
                    // 深色线在浅灰实体上是强对比，深浅背景都清晰，像铅笔稿。
                    GLES20.glUniform3f(uColor, 0.15f, 0.15f, 0.17f);
                    GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, edgeBuf);
                    GLES20.glDrawArrays(GLES20.GL_LINES, 0, edgeCount);
                }
                if (wire) {
                    float lc = lum > 140 ? 0.12f : 0.95f;
                    GLES20.glUniform3f(uColor, lc, lc, lc);
                    GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, wireBuf);
                    GLES20.glDrawArrays(GLES20.GL_LINES, 0, wireCount);
                }
                // 恢复实体属性，供剖面盖的计数 pass 使用
                GLES20.glEnableVertexAttribArray(aNormal);
                GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, norBuf);
                GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, posBuf);
                GLES20.glUniform1f(uUnlit, 0f);
                bindModelColor(useModelColors);
            }

            if (drawCap && !perPart) drawSectionCap(plane);
            GLES20.glDisableVertexAttribArray(aPos);
            GLES20.glDisableVertexAttribArray(aNormal);
            bindConstantColor();

            // 保存本帧矩阵快照，供射线拾取与标注投影使用
            System.arraycopy(mvp, 0, curMvp, 0, 16);
            System.arraycopy(model, 0, curModel, 0, 16);
            curCamZ = z;
        }

        /** v1.13.0：逐件绘制（每件一个平移矩阵），顶点缓冲已按件重排成连续区间。
         *  v1.14.0：透明件开混合、关深度写入，画完恢复，让外壳「看得到里面」。 */
        private void drawExploded() {
            final float s = explodeT * exShift;
            for (int i = 0; i < exStart.length; i++) {
                if (exCount[i] <= 0) continue;
                boolean trans = exTrans != null && i < exTrans.length && exTrans[i];
                if (trans) {
                    GLES20.glEnable(GLES20.GL_BLEND);
                    GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
                    GLES20.glDepthMask(false);
                    GLES20.glUniform1f(uAlpha, TRANSPARENT_ALPHA);
                }
                Matrix.setIdentityM(offM, 0);
                Matrix.translateM(offM, 0, exDir[i * 3] * s, exDir[i * 3 + 1] * s,
                        exDir[i * 3 + 2] * s);
                Matrix.multiplyMM(partModel, 0, model, 0, offM, 0);
                Matrix.multiplyMM(partMvp, 0, view, 0, partModel, 0);
                Matrix.multiplyMM(partMvp, 0, proj, 0, partMvp, 0);
                GLES20.glUniformMatrix4fv(uMvp, 1, false, partMvp, 0);
                GLES20.glUniformMatrix4fv(uModel, 1, false, partModel, 0);
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, exStart[i], exCount[i]);
                if (trans) {
                    GLES20.glDepthMask(true);
                    GLES20.glDisable(GLES20.GL_BLEND);
                    GLES20.glUniform1f(uAlpha, 1f);
                }
            }
        }

        @Override
        public void onDrawFrame(GL10 gl) {
            float[] clear = display3d.clearColor();
            GLES20.glClearColor(clear[0], clear[1], clear[2], 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT
                    | GLES20.GL_STENCIL_BUFFER_BIT);
            if (posBuf == null || program == 0 || triangleCount == 0) return;

            // v1.8.0 自动旋转演示：每帧绕 Y 轴 0.45°；用户手势后 1.5 秒内暂停
            if (autoRotate && System.currentTimeMillis() > autoRotatePauseUntil) {
                Matrix.setIdentityM(rotY, 0);
                Matrix.rotateM(rotY, 0, 0.45f, 0, 1, 0);
                if (splitMode) {
                    for (int q = 0; q < 4; q++) {
                        Matrix.multiplyMM(splitMats[q], 0, rotY, 0, splitMats[q], 0);
                    }
                } else {
                    Matrix.multiplyMM(rotAccum, 0, rotY, 0, rotAccum, 0);
                }
            }

            // 剖面状态快照（GL 线程每帧读取一次，UI 线程改 volatile 即可实时生效）
            final ClipPlane plane = clipOn
                    ? new ClipPlane(clipAxis, clipPos, clipFlip, meshRadius) : null;
            final boolean drawCap = clipOn && clipCap;

            if (splitMode && splitReady) {
                // 2×2 分屏：每格独立视角，各自 glViewport + 裁剪矩形
                int w = vw, h = vh;
                int hw = (w + 1) / 2, hh = (h + 1) / 2;
                for (int q = 0; q < 4; q++) {
                    int qx = (q % 2 == 0) ? 0 : hw;
                    int qy = (q < 2) ? hh : 0;      // GL 原点在左下：前两格在上半屏
                    int qw = (q % 2 == 0) ? hw : w - hw;
                    int qh = (q < 2) ? hh : h - hh;
                    if (qw <= 0 || qh <= 0) continue;
                    GLES20.glViewport(qx, qy, qw, qh);
                    GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
                    GLES20.glScissor(qx, qy, qw, qh);
                    drawScene(splitMats[q], splitZooms[q], (float) qw / qh,
                            plane, drawCap, false);
                    GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                }
                GLES20.glViewport(0, 0, w, h);
            } else {
                drawScene(rotAccum, zoom, aspect, plane, drawCap, true);
            }

            if (picking && !splitMode) {
                final float fx = pickX, fy = pickY;
                final float cy = cursorY(fx, fy);   // 拾取点 = 选取十字位置
                PickFeature.Result r = null;
                if (pickDirty) {
                    pickDirty = false;
                    r = pickFeature(fx, cy);
                    lastResult = r;
                }
                final int[] frame = readPatch(fx, cy);
                final PickFeature.Result rr = r;
                post(new Runnable() {
                    @Override public void run() {
                        if (magnifier == null || !magnifier.isActive()) return;
                        magnifier.setFrame(patchBmp, frame[0], frame[1]);
                        magnifier.update(fx, fy, cy, rr);
                    }
                });
            }
            updateMeasureOverlay();

            // 快照请求：读取刚渲染完成的帧（尚未交换缓冲）
            final SnapshotCallback cb = snapCb;
            if (cb != null) {
                snapCb = null;
                int w = getWidth(), h = getHeight();
                if (w > 0 && h > 0) {
                    java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocateDirect(w * h * 4);
                    GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf);
                    final Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    bmp.copyPixelsFromBuffer(buf);
                    post(new Runnable() {
                        @Override public void run() {
                            android.graphics.Bitmap out = Bitmap.createBitmap(
                                    bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
                            android.graphics.Canvas cv = new android.graphics.Canvas(out);
                            android.graphics.Matrix flip = new android.graphics.Matrix();
                            flip.setTranslate(0, bmp.getHeight());
                            flip.setScale(1f, -1f);
                            cv.drawBitmap(bmp, flip, null);
                            cb.onReady(out);
                        }
                    });
                }
            }
        }

        /** 当前帧的智能拾取（GL 线程调用）。 */
        PickFeature.Result pickFeature(float sx, float sy) {
            PickIndex idx = pickIndex;
            if (idx == null || localPos == null) return new PickFeature.Result();
            PickFeature.Result r = PickEngine.pick3D(sx, sy, curMvp, curModel, curCamZ,
                    vw, vh, idx, config);
            // 剖面开启时，被剖掉一侧的特征不可见，从拾取结果中剔除
            if (clipOn && r != null) {
                ClipPlane p = new ClipPlane(clipAxis, clipPos, clipFlip, meshRadius);
                if (r.best != null && !p.keeps(r.best.x, r.best.y, r.best.z)) r.best = null;
                if (r.fallback != null && !p.keeps(r.fallback[0], r.fallback[1], r.fallback[2]))
                    r.fallback = null;
                if (r.candidates != null && r.candidates.length > 0) {
                    int keep = 0;
                    for (PickFeature c : r.candidates)
                        if (c != null && p.keeps(c.x, c.y, c.z)) r.candidates[keep++] = c;
                    PickFeature[] out = new PickFeature[keep];
                    System.arraycopy(r.candidates, 0, out, 0, keep);
                    r.candidates = out;
                }
            }
            return r;
        }

        // ---------------- 剖面渲染 ----------------

        private void setClipUniforms(ClipPlane plane) {
            if (uClipOn < 0) return;
            GLES20.glUniform1f(uClipOn, plane != null ? 1f : 0f);
            if (plane != null) {
                GLES20.glUniform3f(uClipN, plane.nx, plane.ny, plane.nz);
                GLES20.glUniform1f(uClipD, plane.d);
            }
        }

        /**
         * 剖面填充盖（两步 stencil 差分，等价于 CAD Assistant 的剖面填充）：
         * 1) 不写颜色/深度、关深度测试，把剖切后仍保留的网格按屏幕朝向差分计数
         *    （正面 DECR / 背面 INCR）；被 discard 的剖掉侧片元不参与计数；
         *    stencil > 0 的像素即「有内壁无外壳」的开口区域。
         * 2) 在剖切平面上画一块覆盖模型包围盒的四边形，仅在 stencil≠0 且未被
         *    前景遮挡（深度测试）处着色，即得到剖面截面。
         */
        private void drawSectionCap(ClipPlane plane) {
            ensureCapQuad(plane);

            GLES20.glEnable(GLES20.GL_STENCIL_TEST);
            GLES20.glStencilFunc(GLES20.GL_ALWAYS, 0, 0xff);
            GLES20.glStencilOpSeparate(GLES20.GL_FRONT,
                    GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_DECR_WRAP);
            GLES20.glStencilOpSeparate(GLES20.GL_BACK,
                    GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_INCR_WRAP);
            GLES20.glColorMask(false, false, false, false);
            GLES20.glDepthMask(false);
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_CULL_FACE); // 正反两面都要参与计数，朝向由 stencil op 区分
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, triangleCount * 3); // uClipOn 仍为 1

            GLES20.glColorMask(true, true, true, true);
            GLES20.glDepthMask(true);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
            GLES20.glStencilFunc(GLES20.GL_NOTEQUAL, 0, 0xff);
            GLES20.glStencilOp(GLES20.GL_KEEP, GLES20.GL_KEEP, GLES20.GL_KEEP);
            GLES20.glDisable(GLES20.GL_CULL_FACE);
            GLES20.glUniform1f(uClipOn, 0f);                 // 盖本身不做平面裁剪
            GLES20.glUniform3f(uLightDir, plane.nx, plane.ny, plane.nz); // 均匀受光
            GLES20.glUniform3f(uColor, 0.50f, 0.55f, 0.62f); // 截面比外壳略暗
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 0, capPosBuf);
            GLES20.glVertexAttribPointer(aNormal, 3, GLES20.GL_FLOAT, false, 0, capNorBuf);
            bindConstantColor();   // 盖只有 6 个顶点，不能读模型颜色 VBO
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6);
            GLES20.glDisable(GLES20.GL_STENCIL_TEST);
            GLES20.glDisable(GLES20.GL_CULL_FACE);
        }

        /** 在剖切平面处生成覆盖模型包围盒的四边形（局部坐标），轴/位置变化时重建。 */
        private void ensureCapQuad(ClipPlane p) {
            if (capPosBuf != null && capAxis == capAxis(p)
                    && Math.abs(capOffset - p.planePos()) < meshRadius * 0.0005f) return;
            capAxis = capAxis(p);
            capOffset = p.planePos();
            capNormalArr = p.normal();
            float e = meshRadius * 1.25f, d = p.planePos();
            float[] v = new float[18]; // 2 个三角形 × 3 顶点 × 3 分量
            float[] uv = {-e, -e, e, -e, e, e, -e, -e, e, e, -e, e};
            int ax = capAxis;
            for (int i = 0; i < 6; i++) {
                float u = uv[i * 2], w = uv[i * 2 + 1];
                if (ax == 0) { v[i * 3] = d; v[i * 3 + 1] = u; v[i * 3 + 2] = w; }
                else if (ax == 1) { v[i * 3] = u; v[i * 3 + 1] = d; v[i * 3 + 2] = w; }
                else { v[i * 3] = u; v[i * 3 + 1] = w; v[i * 3 + 2] = d; }
            }
            capPosBuf = floatBuffer(v);
            float[] n = new float[18];
            for (int i = 0; i < 6; i++) {
                n[i * 3] = capNormalArr[0];
                n[i * 3 + 1] = capNormalArr[1];
                n[i * 3 + 2] = capNormalArr[2];
            }
            capNorBuf = floatBuffer(n);
        }

        private int capAxis(ClipPlane p) {
            if (p.nx != 0f) return 0;
            if (p.ny != 0f) return 1;
            return 2;
        }

        /**
         * 读取指尖附近 PATCH×PATCH 的帧像素作为放大镜源，返回该帧覆盖的屏幕左上角 {left, top}。
         * GL 原点在左下，需要做 Y 翻转并把 RGBA 字节重排成 ARGB_8888。
         */
        private int[] readPatch(float fx, float fy) {
            if (patchBmp == null || patchBuf == null) return new int[]{0, 0};
            int glX = Math.round(fx) - PATCH / 2;
            int glY = Math.round(vh - fy) - PATCH / 2;
            glX = Math.max(0, Math.min(glX, Math.max(0, vw - PATCH)));
            glY = Math.max(0, Math.min(glY, Math.max(0, vh - PATCH)));
            try {
                patchBuf.position(0);
                GLES20.glReadPixels(glX, glY, PATCH, PATCH,
                        GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, patchBuf);
                patchBuf.position(0);
                for (int row = 0; row < PATCH; row++) {
                    int dst = (PATCH - 1 - row) * PATCH;
                    for (int col = 0; col < PATCH; col++) {
                        int r = patchBuf.get() & 0xFF;
                        int g = patchBuf.get() & 0xFF;
                        int b = patchBuf.get() & 0xFF;
                        int a = patchBuf.get() & 0xFF;
                        patchPixels[dst + col] = (a << 24) | (r << 16) | (g << 8) | b;
                    }
                }
                patchBmp.setPixels(patchPixels, 0, PATCH, 0, 0, PATCH, PATCH);
            } catch (Exception ignored) {
                // glReadPixels 在个别驱动上失败时，放大镜仍显示边框与候选标记
            }
            return new int[]{glX, vh - glY - PATCH};
        }

        /** 把已取的模型局部坐标点投影到屏幕，交给叠加层绘制。
         *  面距 / 点面距 / 轴面距额外画垂直距离段：从第二点到它在第一面（或轴线）
         *  上的垂足，而不是两拾取点之间的斜连线。 */
        private void updateMeasureOverlay() {
            if (overlay == null) return;
            final float[] screen;
            final float[] perpSeg;
            synchronized (measurePts) {
                int kind = measureKind3D;
                if (measurePts.isEmpty()) {
                    screen = new float[0];
                    perpSeg = new float[0];
                } else {
                    screen = new float[measurePts.size() * 2];
                    boolean ok = true;
                    for (int i = 0; i < measurePts.size(); i++) {
                        float[] p = project(measurePts.get(i));
                        if (p == null) { ok = false; break; }
                        screen[i * 2] = p[0];
                        screen[i * 2 + 1] = p[1];
                    }
                    if (!ok) return;
                    perpSeg = projectPerp(kind);
                }
            }
            // v1.12.0：面轮廓折线（模型坐标 -> 屏幕）；v1.14.0 多面面积 / 一圈周长复用同一折线
            float[] poly = new float[0];
            if (measureKind3D == 14 || measureKind3D == 15
                    || measureKind3D == 16 || measureKind3D == 17) {
                float[] ol = outlineLine;
                if (ol.length >= 6) {
                    float[] tmp = new float[ol.length / 3 * 2];
                    boolean ok = true;
                    for (int i = 0, k = 0; i + 2 < ol.length; i += 3) {
                        float[] q = project(new float[]{ol[i], ol[i + 1], ol[i + 2]});
                        if (q == null) { ok = false; break; }
                        tmp[k++] = q[0];
                        tmp[k++] = q[1];
                    }
                    if (ok) poly = tmp;
                }
            }
            final float[] fpoly = poly;
            post(new Runnable() {
                @Override public void run() {
                    overlay.setOutline(fpoly);
                    overlay.setData(screen, perpSeg, null);
                }
            });
        }

        /** 垂直距离段：投影 perpModel 里缓存的模型坐标端点（含截断后的垂足）。 */
        private float[] projectPerp(int kind) {
            float[] pm = perpModel;
            // 自动板厚只取一个点也要画出尺寸线，不再要求必须两个拾取点
            if (pm == null || pm.length != 6 || measurePts.isEmpty()) return new float[0];
            float[] s1 = project(new float[]{pm[0], pm[1], pm[2]});
            float[] s2 = project(new float[]{pm[3], pm[4], pm[5]});
            if (s1 == null || s2 == null) return new float[0];
            if (kind == 11) {
                // 垂直距离：尺寸线一律画成屏幕竖直，避免旋转 / 等轴测视角后看着像斜线。
                // 顶视时模型 up 轴投影会缩成一个点，给一个最小可见长度保证标注看得见。
                float dy = s2[1] - s1[1];
                float len = Math.abs(dy);
                if (len < 30f) len = 30f;
                float dir = dy >= 0f ? 1f : -1f;
                return new float[]{s1[0], s1[1], s1[0], s1[1] + dir * len};
            }
            return new float[]{s1[0], s1[1], s2[0], s2[1]};
        }

        private float[] project(float[] w) {
            float[] c = MeasureMath.xform(curMvp, w[0], w[1], w[2], 1f);
            if (c[3] <= 1e-9f) return null;
            return new float[]{(c[0] / c[3] + 1f) * vw / 2f,
                    (1f - c[1] / c[3]) * vh / 2f};
        }

        /** 裸射线拾取（返回模型局部坐标表面点），供调试使用。
         *  mvp 直接作用于局部坐标，故反投影射线已在局部系，不需二次变换。 */
        float[] pick(float sx, float sy) {
            if (localPos == null || localPos.length < 9) return null;
            float[] invMvp = MeasureMath.invert4(curMvp);
            if (invMvp == null) return null;
            float nx = 2f * sx / vw - 1f, ny = 1f - 2f * sy / vh;
            float[] a = MeasureMath.xform(invMvp, nx, ny, -1f, 1f);
            float[] b = MeasureMath.xform(invMvp, nx, ny, 1f, 1f);
            if (Math.abs(a[3]) < 1e-9f || Math.abs(b[3]) < 1e-9f) return null;
            float[] o = {a[0] / a[3], a[1] / a[3], a[2] / a[3]};
            float[] f = {b[0] / b[3], b[1] / b[3], b[2] / b[3]};
            float[] rd = {f[0] - o[0], f[1] - o[1], f[2] - o[2]};
            MeasureMath.normalize(rd);
            float bestT = Float.MAX_VALUE;
            float[] p = localPos;
            for (int i = 0; i + 8 < p.length; i += 9) {
                float t = MeasureMath.rayTri(o, rd,
                        p[i], p[i + 1], p[i + 2],
                        p[i + 3], p[i + 4], p[i + 5],
                        p[i + 6], p[i + 7], p[i + 8]);
                if (t > 1e-6f && t < bestT) bestT = t;
            }
            if (bestT == Float.MAX_VALUE) return null;
            return new float[]{o[0] + rd[0] * bestT, o[1] + rd[1] * bestT,
                    o[2] + rd[2] * bestT};
        }
    }
}
