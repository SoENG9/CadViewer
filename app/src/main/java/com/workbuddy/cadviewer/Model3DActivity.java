package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.util.ArrayList;

/**
 * 3D 模型查看页：STL/OBJ/PLY/OFF/3MF/glTF/STEP/IGES，带表面两点测量。
 *
 * <p>界面为两级菜单：底部一级页签（浏览 / 测量 / 视图 / 文件），
 * 二级命令按左「选择」右「操作」分到两侧竖栏。
 */
public class Model3DActivity extends Activity {

    private static final int TAB_BROWSE = 0;
    private static final int TAB_MEASURE = 1;
    private static final int TAB_VIEW = 2;
    private static final int TAB_FILE = 3;

    /** v1.10.0：标注包导出 / 导入 / 选第二份模型。 */

    private Model3DView glView;
    private TextView resultTv;
    /** 二级信息条左侧：模式说明 / 明细。 */
    private TextView infoTv;
    /** 底部信息条（左说明 / 右数值）。 */
    private LinearLayout infoRow;
    /** 本次会话测量记录。 */
    private final MeasureLog measureLog = new MeasureLog();
    private MagnifierOverlay magnifier;
    private final PickConfig config = new PickConfig();
    private DrawSettings display;
    /** v1.9.0：公差判定（全局一份，2D/3D 共用）。 */
    private Tolerance tolerance;
    private SideMenu menu;
    private Button fullExitBtn;
    private String openedName = "";
    private int curTab = TAB_BROWSE;
    /** 一级/二级菜单当前是否可见（用于退出全屏时重算安全区）。 */
    private boolean barsShown = true;
    /** v1.10.0：根容器（框选层加在这里），与 2D 一致。 */
    private FrameLayout contentRoot;
    private CropOverlay cropOverlay;
    /** 等系统「保存到」回调再落盘的标注包。 */
    /** v1.12.0 装配树结果（按连通体拆件，切文件后失效）。 */
    /** 最近一次 3D 对比结果（导出差异表要用）。 */

    /** 3D 测量标签；索引严格对应 Model3DView 的 kind/case 编号。
     *  v1.17.0：修正索引 7~15 的长期错位（原标签与实际算法、提示文案对不上）。 */
    private static final String[] KIND3D = {
            "距离", "坐标", "夹角", "累计", "孔径", "面距", "壁厚", "孔距",
            "点面距", "轴面距", "体积", "垂距", "点线", "定向", "面周长", "多面", "圈长", "胶条圈"};

    /** v1.18.0：聚焦通用看图，菜单只显示 8 种核心测量；周长族（面周长/圈长/胶条圈）
     *  等 10 种专业测量隐藏入口，底层算法与绘制代码完整保留（避免精度回归）。 */
    private static final int[] KEEP_KINDS = {0, 1, 2, 3, 4, 5, 10, 15};
    /** 与 KIND3D / 底层 kind 编号一一对应；v1.17.0 同步修正 7~15 位错位。 */
    private static final String[] KIND3D_HINT = {
            "长按两个特征点，读空间距离与 ΔX/ΔY/ΔZ",
            "长按一点，读该点模型坐标（相对包围盒中心）",
            "依次取起点 / 顶点 / 终点，读夹角与两边长度",
            "连续取点（最多 12 点），读累计折线长度",
            "对准孔壁或端面长按，自动读直径、半径、轴向与深度；非圆孔再取一点直读孔宽",
            "点一个面即自动读板厚；也可取两个面读间距与夹角",
            "点在实体表面长按，沿法线量到对侧，读壁厚",
            "在两个孔壁上各取一点，自动拟合两条轴线，读孔距（公垂线）；拟合失败自动两点直读",
            "第一点选参考面，第二点选任意点，读垂直距离",
            "第一点选孔壁定轴线，第二点选目标点，读垂距与轴向深度；拟合失败自动两点直读",
            "无需取点：自动累加闭合网格，读体积与表面积",
            "在上下两个面（不同高度）各取一点，直接读垂直距离 / 板厚，画竖直尺寸线，无需拟合",
            "点到线距离：前两点定基准直线，第三点为待测点，读垂距、线段距与垂足，纯坐标计算",
            "任意方向垂直距离：前三点定参考面，第四点为待测点；倾斜 / 横放板件也能读真实厚度",
            "长按一个平面，自动提取该面的完整轮廓（含内孔），读周长、边长与面积",
            "连续长按多个平面，逐面累计表面积（算料 / 喷涂面积）；撤销撤掉最后一个面",
            "点圆柱 / 孔壁自动读一圈周长（π×Ø）；点腰形孔、多边形孔、垫片等复杂轮廓边附近，自动取离点最近的闭合环求周长",
            "点在粘好的胶条圈（O 形圈、方条圈、椭圆圈、D 形圈）上，自动量胶条展开长度＝(外圈周长+内圈周长)/2，即沿圈中心线一周的下料长度"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // 一级菜单固定在最上面（窗口顶部），并用安全区内边距避开状态栏 / 摄像头挖孔
        menu = new SideMenu(this);
        root.addView(menu.getTabBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout content = new FrameLayout(this);
        contentRoot = content;
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        glView = new Model3DView(this);
        glView.setPickConfig(config);
        display = AppPrefs.loadDisplay(this);
        tolerance = AppPrefs.loadTolerance(this);
        glView.setDrawSettings(display);
        content.addView(glView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 测量标注层：不拦截触摸，事件继续传给下方 GLSurfaceView
        final Model3DView.MeasureOverlay overlay = glView.createOverlay(this);
        overlay.setClickable(false);
        overlay.setFocusable(false);
        content.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 放大镜层
        magnifier = new MagnifierOverlay(this);
        magnifier.setConfig(config);
        glView.setMagnifierOverlay(magnifier);

        // ---------- 二级菜单：按页签分列视口左右 ----------
        // 顶部信息条改为最多 3 行后，两侧按钮整体下移一段留白，不与变高的提示文字挤在一起。
        // 信息条本身是 root 的独立一行，其高度增加会把 content（连同两栏）一起往下推，
        // 这里的 topMargin 是额外的呼吸空间，保证 1~3 行时按钮都稳定在提示词下方。
        int barsTop = (int) (getResources().getDisplayMetrics().density * 10);
        FrameLayout.LayoutParams leftLp = new FrameLayout.LayoutParams(
                menu.getBarWidth(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.TOP);
        leftLp.topMargin = barsTop;
        FrameLayout.LayoutParams rightLp = new FrameLayout.LayoutParams(
                menu.getBarWidth(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.TOP);
        rightLp.topMargin = barsTop;
        content.addView(menu.getLeftBar(), leftLp);
        content.addView(menu.getRightBar(), rightLp);
        magnifier.setSideInset(menu.getBarWidth());

        // 右下角方向指示器（视图立方简化版）：随模型旋转实时更新
        OrientationGizmo gizmo = new OrientationGizmo(this, glView);
        FrameLayout.LayoutParams gizmoLp = new FrameLayout.LayoutParams(
                (int) (getResources().getDisplayMetrics().density * 74),
                (int) (getResources().getDisplayMetrics().density * 74),
                Gravity.BOTTOM | Gravity.END);
        gizmoLp.rightMargin = menu.getBarWidth() + 8;
        gizmoLp.bottomMargin = 8;
        content.addView(gizmo, gizmoLp);
        glView.setOrientationGizmo(gizmo);

        // 二级信息条：左模式说明 / 右主数值（v1.6.6 圆角卡片样式）
        infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setBackground(Ui.round(this, Ui.BAR_BG, 12, 0, 0));
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        int ip3 = Ui.dp(this, 10);
        infoRow.setPadding(ip3, ip3 * 7 / 10, ip3, ip3 * 7 / 10);

        infoTv = new TextView(this);
        infoTv.setText("单指旋转 · 双指缩放 · 双击复位");
        infoTv.setTextColor(Ui.TXT_SUB);
        infoTv.setTextSize(13);
        // 提示 / 明细文字允许 2~3 行：之前 setSingleLine(true) 会把长文案直接截成一行，
        // 在真机上看起来像「超出一行就不显示了」。
        infoTv.setSingleLine(false);
        infoTv.setMaxLines(3);
        infoTv.setEllipsize(TextUtils.TruncateAt.END);
        infoTv.setLineSpacing(0f, 1.08f);
        infoRow.addView(infoTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        resultTv = new TextView(this);
        resultTv.setText("");
        resultTv.setTextColor(Ui.ACCENT_LT);
        resultTv.setTextSize(16);
        resultTv.setTypeface(Typeface.DEFAULT_BOLD);
        resultTv.setGravity(Gravity.END);
        resultTv.setSingleLine(false);
        resultTv.setMaxLines(3);
        resultTv.setEllipsize(TextUtils.TruncateAt.END);
        resultTv.setLineSpacing(0f, 1.08f);
        resultTv.setPadding(12, 0, 0, 0);
        resultTv.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.58f));
        infoRow.addView(resultTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // 长按信息条：把当前测量结果复制到剪贴板（发给同事 / 记到备忘录）
        View.OnLongClickListener copy = new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                String main = resultTv.getText().toString().trim();
                String detail = infoTv.getText().toString().trim();
                String all = (main + (detail.isEmpty() ? "" : " · " + detail)).trim();
                if (all.isEmpty()) return false;
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm == null) return false;
                cm.setPrimaryClip(android.content.ClipData.newPlainText("测量结果", all));
                Toast.makeText(v.getContext(), "已复制：" + all, Toast.LENGTH_SHORT).show();
                return true;
            }
        };
        infoRow.setOnLongClickListener(copy);
        // 信息条插在页签栏正下方（索引 1）：左右留边距，与两侧按钮对齐成卡片带
        LinearLayout.LayoutParams ilp3 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int im3 = Ui.dp(this, 5);
        ilp3.setMargins(im3, im3, im3, 0);
        root.addView(infoRow, 1, ilp3);

        glView.setMeasureListener(new Model3DView.MeasureListener() {
            @Override public void onMeasureChanged(String main, String detail) {
                // 双单位并排 + 公差判定，覆盖当前 8 种常用 3D 测量模式
                int k = glView.getMeasureKind3D();
                String mode = (k >= 0 && k < KIND3D.length) ? KIND3D[k] : "";
                ResultDecorator.Out o = ResultDecorator.decorate(main, detail,
                        display.dualUnits, tolerance, mode);
                resultTv.setText(o.main);
                infoTv.setText(o.detail);
                resultTv.setTextColor(o.color != null ? o.color : Ui.ACCENT_LT);
            }
        });

        fullExitBtn = new Button(this);
        fullExitBtn.setText("退出全屏");
        fullExitBtn.setTextSize(12);
        fullExitBtn.setAllCaps(false);
        fullExitBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleFullscreen(); }
        });
        FrameLayout.LayoutParams exitLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.RIGHT);
        exitLp.setMargins(0, 0, 16, 16);
        content.addView(fullExitBtn, exitLp);
        fullExitBtn.setVisibility(View.GONE);

        content.addView(magnifier, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        menu.setTabs(new String[]{"浏览", "测量", "视图", "文件"});
        menu.setTabListener(new SideMenu.TabListener() {
            @Override public void onTab(int index) { onTabSelected(index); }
        });
        menu.selectTab(TAB_BROWSE, true);
        applyFullscreen();
        applySafeArea();

        // ---------- 文件来源 ----------
        String asset = getIntent().getStringExtra("asset");
        boolean legacySample = getIntent().getBooleanExtra("sample", false);
        if (asset == null && legacySample) asset = "11_flange.stl"; // 兼容旧版示例入口
        String label = getIntent().getStringExtra("label");
        Uri uri = getIntent().getData();
        // v1.22.0：zip 包内文件解到 cache 后，以 tempFile 路径传入
        String tempFile = getIntent().getStringExtra("tempFile");
        if (asset == null && tempFile != null && !tempFile.isEmpty()) {
            uri = Uri.fromFile(new java.io.File(tempFile));
        }

        if (asset != null) {
            loadAsync(null, asset, label != null ? label : asset);
        } else if (uri != null) {
            loadAsync(uri, null, label);
        } else {
            Toast.makeText(this, "未指定文件", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    // ================================================================
    // 两级菜单
    // ================================================================
    private void onTabSelected(int tab) {
        int prev = curTab;
        curTab = tab;
        if (prev == TAB_MEASURE && tab != TAB_MEASURE) saveMeasureEntry();

        boolean measuring = tab == TAB_MEASURE;
        glView.setMeasureMode(measuring);
        if (measuring) {
            setHint("长按 300ms 放大镜取点 · 点错用「撤销 / 清点」");
        } else {
            setHint("单指旋转 · 双指缩放 · 双击复位");
        }
        buildSides();
        applyFullscreen();
    }

    private void buildSides() {
        ArrayList<SideMenu.Item> items = new ArrayList<>();
        int leftSplit = -1;   // <0 表示按数量对半
        switch (curTab) {
            case TAB_MEASURE:
                // v1.17.0：只遍历白名单里的常用测量；kind 编号保持不变（对应渲染层 case）
                for (int i = 0; i < KEEP_KINDS.length; i++) {
                    final int k = KEEP_KINDS[i];
                    items.add(new SideMenu.Item(KIND3D[k], new Runnable() {
                        @Override public void run() {
                            glView.setMeasureKind3D(k);
                            setHint("测量模式：" + KIND3D[k] + " · " + KIND3D_HINT[k]);
                            buildSides();
                        }
                    }).active(glView.getMeasureKind3D() == k));
                }
                // 8 项测量：左栏前 4（距离/坐标/夹角/累计），右栏后 4（孔径/面距/体积/多面）+ 操作
                leftSplit = 4;
                // v1.6.6：点错可撤销 / 清点，不必长按触发新一轮清空重取
                items.add(new SideMenu.Item("撤销", new Runnable() {
                    @Override public void run() {
                        glView.removeLastPoint();
                        setHint("已撤销最后一个测量点");
                    }
                }));
                items.add(new SideMenu.Item("清点", new Runnable() {
                    @Override public void run() {
                        glView.clearMeasure();
                        setHint("已清空本轮测量点 · 继续长按重新取点");
                    }
                }));
                // v1.9.0：公差 / 双单位设置（与 2D 共用同一份全局设置）
                items.add(new SideMenu.Item("公差", new Runnable() {
                    @Override public void run() {
                        ToleranceDialog.show(Model3DActivity.this, tolerance, display.dualUnits,
                                new ToleranceDialog.OnSaved() {
                                    @Override public void onSaved(Tolerance t, boolean dual) {
                                        tolerance = t;
                                        display.dualUnits = dual;
                                        AppPrefs.saveTolerance(Model3DActivity.this, t);
                                        AppPrefs.saveDisplay(Model3DActivity.this, display);
                                        glView.refreshMeasure();
                                        setHint(t.summary());
                                    }
                                });
                    }
                }).active(tolerance != null && tolerance.enabled));
                break;

            case TAB_VIEW:
                items.add(new SideMenu.Item("剖面", new Runnable() {
                    @Override public void run() { SectionDialog.show(Model3DActivity.this, glView); }
                }));
                items.add(new SideMenu.Item("显示", new Runnable() {
                    @Override public void run() {
                        DisplayDialog.show(Model3DActivity.this, display, true, new Runnable() {
                            @Override public void run() { glView.setDrawSettings(display); }
                        });
                    }
                }));
                items.add(new SideMenu.Item("拾取", new Runnable() {
                    @Override public void run() {
                        PickSettings.show(Model3DActivity.this, config, new Runnable() {
                            @Override public void run() { glView.setPickConfig(config); }
                        });
                    }
                }));
                break;

            case TAB_FILE:
                items.add(new SideMenu.Item("导出", new Runnable() {
                    @Override public void run() {
                        glView.requestSnapshot(new Model3DView.SnapshotCallback() {
                            @Override public void onReady(android.graphics.Bitmap bmp) {
                                Exporter.share(Model3DActivity.this, bmp, openedName);
                            }
                        });
                    }
                }));
                items.add(new SideMenu.Item("打印", new Runnable() {
                    @Override public void run() {
                        glView.requestSnapshot(new Model3DView.SnapshotCallback() {
                            @Override public void onReady(android.graphics.Bitmap bmp) {
                                Exporter.printBitmap(Model3DActivity.this, bmp, openedName);
                            }
                        });
                    }
                }));
                items.add(new SideMenu.Item("框选", new Runnable() {
                    @Override public void run() { startCrop(); }
                }));
                items.add(new SideMenu.Item("记录", new Runnable() {
                    @Override public void run() {
                        MeasureLogDialog.show(Model3DActivity.this, measureLog, openedName,
                                new Runnable() {
                                    @Override public void run() {
                                        AppPrefs.saveMeasureLog(Model3DActivity.this,
                                                modelKey(), measureLog.toJson());
                                    }
                                }, display.dualUnits, tolerance);
                    }
                }));
                break;

            case TAB_BROWSE:
            default:
                items.add(new SideMenu.Item("复位", new Runnable() {
                    @Override public void run() { glView.resetView(); }
                }));
                items.add(new SideMenu.Item("全屏", new Runnable() {
                    @Override public void run() { toggleFullscreen(); }
                }));
                break;
        }
        if (leftSplit >= 0) menu.setItems(items, leftSplit);
        else menu.setItems(items);
    }

    /** 「两点距离」→「距离」；两字标签在 48dp 竖栏内可完整显示。 */
    private static String shortLabel(String s) {
        if (s == null) return "";
        if (s.length() <= 2) return s;
        return s.substring(0, 2);
    }

    // ==================== v1.10.0：标注包 / 打印 / 框选 / 3D 对比 ====================




    /** 框选局部截图：盖一层拖拽选框，抬手裁剪当前画面。 */
    private void startCrop() {
        if (cropOverlay == null) {
            cropOverlay = new CropOverlay(this);
            cropOverlay.setCallback(new CropOverlay.Callback() {
                @Override public void onCropped(android.graphics.Rect r) { cropAndShare(r); }
                @Override public void onCancelled() {
                    hideCrop();
                    setHint("已取消框选");
                }
            });
            contentRoot.addView(cropOverlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        cropOverlay.reset();
        cropOverlay.setVisibility(View.VISIBLE);
        cropOverlay.bringToFront();
        setHint("拖动框选要导出的区域，抬手即分享");
    }

    private void hideCrop() {
        if (cropOverlay != null) cropOverlay.setVisibility(View.GONE);
    }

    private void cropAndShare(final android.graphics.Rect r) {
        hideCrop();
        final int[] ov = new int[2], gl = new int[2];
        cropOverlay.getLocationInWindow(ov);
        glView.getLocationInWindow(gl);
        final int dx = gl[0] - ov[0], dy = gl[1] - ov[1];
        glView.requestSnapshot(new Model3DView.SnapshotCallback() {
            @Override public void onReady(android.graphics.Bitmap bmp) {
                android.graphics.Bitmap out = Exporter.cropRegion(bmp,
                        r.left + dx, r.top + dy, r.width(), r.height());
                if (out == null) {
                    Toast.makeText(Model3DActivity.this, "框选区域超出画面，请重新框选",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                Exporter.share(Model3DActivity.this, out, openedName + "_局部");
                setHint("已导出框选区域 " + out.getWidth() + " × " + out.getHeight() + " px");
            }
        });
    }

    /** v1.10.0：按模型文件名取存储 key；空名回退旧 key 兼容历史记录。 */
    private String modelKey() {
        return openedName == null || openedName.isEmpty() ? "model" : "model:" + openedName;
    }

    private void toggleFullscreen() {
        display.fullscreen = !display.fullscreen;
        AppPrefs.saveDisplay(this, display);
        applyFullscreen();
    }

    /** 二级信息条只显示左侧说明、右侧数值清空。 */
    private void setHint(String s) {
        if (infoTv != null) infoTv.setText(s);
        if (resultTv != null) resultTv.setText("");
    }

    /** 测量完整结果存入记录（退出测量时调用）并持久化。 */
    private void saveMeasureEntry() {
        Model3DView.CompleteResult r = glView.lastCompleteResult();
        if (r == null) return;
        // v1.10.0：同一条结果不重复入库（来回切页签 / 导出前补存）
        java.util.List<MeasureLog.Entry> list = measureLog.entries();
        if (!list.isEmpty()) {
            MeasureLog.Entry last = list.get(list.size() - 1);
            String ld = last.detail == null ? "" : last.detail;
            if (last.main.equals(r.main) && ld.equals(r.detail == null ? "" : r.detail)) return;
        }
        measureLog.add(r.mode, r.main, r.detail);
        AppPrefs.saveMeasureLog(this, modelKey(), measureLog.toJson());
    }

    /** 顶部页签避让状态栏 / 摄像头挖孔：按实际屏幕位置补内边距，非全面屏机型不加。 */
    private void applySafeArea() {
        final View bar = menu.getTabBar();
        if (bar == null) return;
        // 布局完成后按「页签行在屏幕上的实际 Y」与安全区比较，差多少补多少。
        // 普通机型窗口本来就在状态栏下方（差值 <= 0），不会多出空白。
        bar.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override public void onGlobalLayout() {
                        if (bar.getVisibility() != View.VISIBLE || bar.getWidth() == 0) return;
                        int need = safeTopInset();
                        int[] loc = new int[2];
                        bar.getLocationOnScreen(loc);
                        int pad = need - loc[1];
                        if (pad < 0) pad = 0;
                        if (bar.getPaddingTop() != pad) {
                            bar.setPadding(0, pad, 0, 0);   // 触发下一次布局后再校验
                        } else if (need > 0) {
                            // 只有在确实拿到了状态栏/挖孔高度后才停止校验，
                            // 避免首次布局时 insets 尚未就绪（返回 0）就永久放弃。
                            bar.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                        }
                    }
                });
    }

    /** 状态栏高度与挖孔安全区取大者（px）。 */
    private int safeTopInset() {
        if (android.os.Build.VERSION.SDK_INT < 23) return 0;
        android.view.WindowInsets wi = getWindow().getDecorView().getRootWindowInsets();
        if (wi == null) return 0;
        int top = wi.getSystemWindowInsetTop();
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            android.view.DisplayCutout cut = wi.getDisplayCutout();
            if (cut != null && cut.getSafeInsetTop() > top) top = cut.getSafeInsetTop();
        }
        return top;
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        applySafeArea();
    }

    private void applyFullscreen() {
        if (menu == null || infoRow == null || magnifier == null || fullExitBtn == null) return;
        boolean fs = display.fullscreen;
        boolean wasHidden = !barsShown;
        barsShown = !fs;
        menu.setBarsVisible(!fs);
        infoRow.setVisibility(fs ? View.GONE : View.VISIBLE);
        fullExitBtn.setVisibility(fs ? View.VISIBLE : View.GONE);
        magnifier.setTopInset(0f);
        magnifier.setSideInset(fs ? 0f : menu.getBarWidth());
        if (!fs && wasHidden) applySafeArea();
    }

    private void loadAsync(final Uri uri, final String asset, final String label) {
        final String name = asset != null ? asset : fileName(uri);
        final String title = label != null ? label : name;
        openedName = name;
        // v1.10.0：测量记录按模型分开存，否则换模型还挂着上一个的尺寸
        measureLog.loadJson(AppPrefs.loadMeasureLog(this, modelKey()));
        AppPrefs.addRecent(this, name, uri == null ? "" : uri.toString(),
                asset == null ? "" : asset, true, title);
        setTitle(title + " - 加载中…");
        AsyncTask.THREAD_POOL_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                try {
                    InputStream in = asset != null
                            ? getAssets().open(asset)
                            : getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("无法读取文件");
                    final MeshParser.Mesh m;
                    String ext = FileTypes.extOf(name);
                    if (FileTypes.isStep(ext)) {
                        m = StepParser.parse(Model3DActivity.this, in, ext);
                    } else {
                        m = parseByExt(in, name, ext, asset);
                    }
                    in.close();
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            glView.setMesh(m);
                            int lv = glView.qualityLevel();
                            String note = Perf.notice(lv);
                            setTitle(title + " · " + m.triangleCount() + " 面"
                                    + (lv == Perf.FULL ? "" : " · " + Perf.levelName(lv)));
                            if (!note.isEmpty())
                                Toast.makeText(Model3DActivity.this, note, Toast.LENGTH_LONG).show();
                        }
                    });
                } catch (final Throwable e) {
                    // v1.26.0：兜住 OOM 等 Error，避免大模型解析时直接闪退
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            setTitle(title);
                            String m = e.getMessage();
                            String why = (e instanceof OutOfMemoryError)
                                    ? "模型过大或设备内存不足，请换用更小的模型"
                                    : (m == null ? e.getClass().getSimpleName() : m);
                            FormatGuideDialog.showFailure(Model3DActivity.this, "模型解析失败",
                                    FileTypes.extOf(name), "模型解析失败: " + why);
                        }
                    });
                }
            }
        });
    }

    /** 按扩展名选择解析器：网格 / CAD 交换 / 科学可视化。 */
    private MeshParser.Mesh parseByExt(InputStream in, final String name,
                                       final String ext, final String asset)
            throws Exception {
        if (ext.equals("ply")) return new PlyParser().parse(in);
        if (ext.equals("off") || ext.equals("coff")) return new OffParser().parse(in);
        if (ext.equals("3mf")) return new ThreeMfParser().parse(in);
        if (ext.equals("amf")) return new AmfParser().parse(in);
        if (ext.equals("gltf") || ext.equals("glb"))
            return new GltfParser().parse(in, name);
        if (ext.equals("x3d")) {
            // X3D 同时存在经典编码（VRML 语法）与 XML 编码，按文件头嗅探分流
            if (!in.markSupported()) in = new java.io.BufferedInputStream(in);
            in.mark(512);
            byte[] head = new byte[512];
            int n = in.read(head);
            in.reset();
            String h = n > 0 ? new String(head, 0, n, "US-ASCII") : "";
            if (h.indexOf("<X3D") >= 0 || h.indexOf("<?xml") >= 0 || h.indexOf("<Scene") >= 0)
                return new X3dXmlParser().parse(in);
            return new VrmlParser().parse(in);
        }
        if (ext.equals("wrl") || ext.equals("vrml") || ext.equals("x3dv"))
            return new VrmlParser().parse(in);
        if (ext.equals("vtk")) return new VtkParser().parse(in);
        if (ext.equals("dae")) return new DaeParser().parse(in);
        // OBJ 的 MTL 通常在同目录：内置示例可读 assets 兄弟文件；
        // 外部 content Uri 无法定位同目录 .mtl，退回按材质名派生区分色
        final MeshParser.SiblingProvider sib = asset != null
                ? new MeshParser.SiblingProvider() {
                    @Override public InputStream open(String sibling) throws java.io.IOException {
                        int slash = asset.lastIndexOf('/');
                        String dir = slash >= 0 ? asset.substring(0, slash + 1) : "";
                        return getAssets().open(dir + sibling);
                    }
                } : null;
        return MeshParser.parse(in, name, sib); // STL / OBJ（含格式自动探测）
    }

    private String fileName(Uri uri) {
        // v1.22.0：zip 解压出的 cache 文件是 file:// URI，直接从 path 取名（query 无效）
        if (uri != null && "file".equalsIgnoreCase(uri.getScheme())) {
            String p = uri.getPath();
            if (p != null) {
                int slash = p.lastIndexOf('/');
                String base = slash >= 0 ? p.substring(slash + 1) : p;
                if (base.startsWith("zip_")) {
                    int second = base.indexOf('_', 4);
                    if (second > 4) base = base.substring(second + 1);
                }
                if (!base.isEmpty()) return base;
            }
        }
        String name = "模型";
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) name = c.getString(i);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (name == null || name.isEmpty()) name = "模型.stl";
        return name;
    }

    @Override
    protected void onPause() {
        super.onPause();
        glView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        glView.onResume();
    }
}
