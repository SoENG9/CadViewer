package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.zip.GZIPInputStream;

/**
 * 2D 图纸 / 位图页查看页：自由长度、水平长度、竖直长度、角度、弧长、面积、坐标七种测量，
 * 位图页（PDF / 扫描图）可用「设比例」标定后显示实际尺寸。
 *
 * <p>界面为两级菜单：底部一级页签（浏览 / 测量 / 标注 / 视图 / 文件），
 * 二级命令按左「选择」右「操作」分到两侧竖栏，中间视口不再被整块面板遮挡。
 */
public class DxfActivity extends Activity {

    private static final int TAB_BROWSE = 0;
    private static final int TAB_MEASURE = 1;
    private static final int TAB_ANNO = 2;
    private static final int TAB_VIEW = 3;
    private static final int TAB_FILE = 4;

    private Cad2DView cadView;
    private TextView resultTv;
    /** 二级信息条左侧：模式说明与明细。 */
    private TextView infoTv;
    private MagnifierOverlay magnifier;
    private final PickConfig config = new PickConfig();
    private DrawSettings display;
    /** v1.9.0：公差判定（全局一份，2D/3D 共用）。 */
    private Tolerance tolerance;
    /** 底部信息条（左说明 / 右数值），全屏时隐藏。 */
    private LinearLayout infoRow;
    /** 两级工具菜单：底部一级页签 + 两侧二级竖栏。 */
    private SideMenu menu;
    /** 本次会话测量记录（按文件 key 持久化）。 */
    private final MeasureLog measureLog = new MeasureLog();
    private Button fullExitBtn;
    private AnnotationOverlay annoOverlay;
    private String annoKey = "";
    private String openedName = "";
    private int curTab = TAB_BROWSE;
    /** 一级/二级菜单当前是否可见（用于退出全屏时重算安全区）。 */
    private boolean barsShown = true;
    /** 本图的视图书签（含上次退出视角）。 */
    private final ViewBookmarks bookmarks = new ViewBookmarks();
    /** 图元查询：只对下一次轻点生效，避免误触弹窗。 */
    /** v1.13.0：删除固化标注的一次性取点态（点中即删）。 */
    private boolean dimPickMode = false;
    /** v1.10.0：根容器（框选层加在这里）。 */
    private FrameLayout contentRoot;
    private CropOverlay cropOverlay;
    /** 等系统「保存到」回调再落盘的标注包。 */

    // PDF 多页
    private PdfRenderer pdfRenderer;
    /**
     * v1.26.2：必须持有 PFD 的强引用直到 PdfRenderer 关闭。
     * 之前 pfd 是 loadPageFromStream 里的局部变量，方法返回后被 GC，其 finalize 会关闭底层
     * 文件描述符；而 onDestroy 只 close 了 renderer 没 close pfd。描述符一旦失效，异步
     * pdfWorker 渲染时 Page.render 静默产出黑图（流程仍弹「默认按页面像素测量」toast），
     * 这正是用户看到的「PDF 打开全黑」。持有引用并在 onDestroy 统一关闭即可根治。
     */
    private ParcelFileDescriptor pdfPfd;
    private int pdfPageIndex = 0, pdfPageCount = 0;
    private File pdfTempFile;
    private String pageTitle;
    /** v1.11.0：页位图 LRU 缓存（当前页 + 相邻页）与预渲染队列。 */
    private PdfPageCache pdfCache;
    private final java.util.ArrayDeque<Integer> pdfQueue = new java.util.ArrayDeque<>();
    private boolean pdfWorkerRunning = false;
    /** 打开 PDF 时按内存水位确定的渲染档位 / 分辨率系数。 */
    private int pdfLevel = Perf.FULL;
    private float pdfScale = 1f;

    // v1.8.0：图纸对比（选第二份矢量图纸，按几何签名差分）
    /** v1.10.0：标注包导出 / 导入。 */

    /**
     * 批注/固化尺寸/测量记录的存储 key：按 PDF 页号隔离。
     * 第 1 页沿用不带页号的 base key（兼容历史数据）；其余页为「base#p页号」。
     * 此前所有页共用一个 key，导致第 1 页的批注串到第 2、3…页上。
     */
    private String pageKey(int page) {
        if (annoKey.isEmpty() || page <= 0) return annoKey;
        return annoKey + "#p" + page;
    }

    private String curPageKey() { return pageKey(pdfPageIndex); }

    /** 翻页前：把当前页的批注、固化尺寸与测量记录落盘。 */
    private void savePageState() {
        String k = curPageKey();
        if (k.isEmpty()) return;
        AppPrefs.saveAnnotations(this, k, annoOverlay.toJson());
        AppPrefs.saveDims(this, k, cadView.dimsToJson());
        AppPrefs.saveMeasureLog(this, k, measureLog.toJson());
    }

    /** 翻页后：载入目标页的批注、固化尺寸与测量记录。 */
    private void restorePageState(int page) {
        String k = pageKey(page);
        annoOverlay.loadJson(AppPrefs.loadAnnotations(this, k));
        cadView.loadDimsJson(AppPrefs.loadDims(this, k));
        measureLog.loadJson(AppPrefs.loadMeasureLog(this, k));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 根布局为垂直流式：一级页签 + 信息条 + 图纸区(weight=1)，任何一块显隐都不会压扁视口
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

        display = AppPrefs.loadDisplay(this);
        tolerance = AppPrefs.loadTolerance(this);
        cadView = new Cad2DView(this);
        cadView.setPickConfig(config);
        cadView.setDrawSettings(display);
        content.addView(cadView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 放大镜叠加层：最后加入，保证绘制在图纸与工具条之上
        magnifier = new MagnifierOverlay(this);
        magnifier.setConfig(config);
        cadView.setMagnifierOverlay(magnifier);

        // 批注层：默认不拦截触摸，事件继续下传给图纸 View；批注模式开启后独占
        annoOverlay = new AnnotationOverlay(this, cadView);
        cadView.setAnnotationOverlay(annoOverlay);
        annoOverlay.setTextRequest(new AnnotationOverlay.TextRequest() {
            @Override public void onTextRequested(float sx, float sy) {
                promptAnnotationText(sx, sy);
            }
            @Override public void onChanged() {
                if (!curPageKey().isEmpty())
                    AppPrefs.saveAnnotations(DxfActivity.this, curPageKey(), annoOverlay.toJson());
            }
        });
        // v1.8.0：引线画完后弹出文字输入
        annoOverlay.setLeaderRequest(new AnnotationOverlay.LeaderRequest() {
            @Override public void onLeaderRequested(float[] pts) { promptLeaderText(pts); }
        });
        content.addView(annoOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---------- 二级菜单：按页签分列视口左右 ----------
        content.addView(menu.getLeftBar(), new FrameLayout.LayoutParams(
                menu.getBarWidth(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.TOP));
        content.addView(menu.getRightBar(), new FrameLayout.LayoutParams(
                menu.getBarWidth(), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.TOP));
        magnifier.setSideInset(menu.getBarWidth());

        // 二级信息条：左侧模式/明细说明，右侧主数值，左右两端对齐（v1.6.6 圆角卡片样式）
        infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setBackground(Ui.round(this, Ui.BAR_BG, 12, 0, 0));
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        int ip2 = Ui.dp(this, 10);
        infoRow.setPadding(ip2, ip2 * 6 / 10, ip2, ip2 * 6 / 10);

        infoTv = new TextView(this);
        infoTv.setText("单指平移 · 双指缩放 · 双击复位");
        infoTv.setTextColor(Ui.TXT_SUB);
        infoTv.setTextSize(13);
        infoTv.setSingleLine(false);
        infoTv.setMaxLines(2);
        infoTv.setEllipsize(TextUtils.TruncateAt.END);
        infoRow.addView(infoTv, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        resultTv = new TextView(this);
        resultTv.setText("");
        resultTv.setTextColor(Ui.ACCENT_LT);
        resultTv.setTextSize(16);
        resultTv.setTypeface(Typeface.DEFAULT_BOLD);
        resultTv.setGravity(Gravity.END);
        resultTv.setSingleLine(false);
        resultTv.setMaxLines(2);
        resultTv.setEllipsize(TextUtils.TruncateAt.END);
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
        LinearLayout.LayoutParams ilp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int im2 = Ui.dp(this, 5);
        ilp2.setMargins(im2, im2, im2, 0);
        root.addView(infoRow, 1, ilp2);

        cadView.setTapListener(new Cad2DView.TapListener() {
            @Override public void onTap(float sx, float sy) {
                if (dimPickMode) {
                    dimPickMode = false;
                    int idx = cadView.dimAt(sx, sy);
                    if (idx < 0) {
                        setHint("没对准标注，已退出删除模式");
                        Toast.makeText(DxfActivity.this, "此处没有固化标注",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String txt = cadView.dimText(idx);
                    cadView.removeDim(idx);
                    AppPrefs.saveDims(DxfActivity.this, curPageKey(), cadView.dimsToJson());
                    setHint("已删除标注：" + txt + " · 剩余 " + cadView.dimCount() + " 处");
                    buildSides();
                    return;
                }
            }
        });

        cadView.setMeasureListener(new Cad2DView.MeasureListener() {
            @Override public void onMeasureChanged(String main, String detail) {
                // v1.9.0：双单位并排 + 公差判定，统一在这里装饰，覆盖全部测量模式
                ResultDecorator.Out o = ResultDecorator.decorate(main, detail,
                        display.dualUnits, tolerance, cadView.getMeasureKind().label);
                resultTv.setText(o.main);
                infoTv.setText(o.detail);
                resultTv.setTextColor(o.color != null ? o.color : Ui.ACCENT_LT);
            }
        });

        // 全屏时保留的退出按钮（右下角，始终可点）
        fullExitBtn = new Button(this);
        fullExitBtn.setText("退出全屏");
        fullExitBtn.setTextSize(12);
        fullExitBtn.setAllCaps(false);
        fullExitBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                display.fullscreen = false;
                AppPrefs.saveDisplay(DxfActivity.this, display);
                applyFullscreen();
            }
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

        menu.setTabs(new String[]{"浏览", "测量", "标注", "视图", "文件"});
        menu.setTabListener(new SideMenu.TabListener() {
            @Override public void onTab(int index) { onTabSelected(index); }
        });
        menu.selectTab(TAB_BROWSE, true);
        applyFullscreen();
        applySafeArea();

        // ---------- 文件来源 ----------
        String asset = getIntent().getStringExtra("asset");
        boolean legacySample = getIntent().getBooleanExtra("sample", false);
        if (asset == null && legacySample) asset = "01_flange.dxf"; // 兼容旧版示例入口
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

    /** 一级页签切换：同步测量/批注模式，再重建二级按钮。 */
    private void onTabSelected(int tab) {
        int prev = curTab;
        curTab = tab;
        if (prev == TAB_MEASURE && tab != TAB_MEASURE) saveMeasureEntry();

        boolean measuring = tab == TAB_MEASURE;
        boolean annotating = tab == TAB_ANNO;
        cadView.setMeasureMode(measuring);
        annoOverlay.setEnabled(annotating);
        if (measuring && prev != TAB_MEASURE) cadView.clearMeasure();

        if (measuring) {
            MeasureMode k = cadView.getMeasureKind();
            setHint(k.label + "：" + k.hint + " · 轻点取点 / 长按吸附 · 点错用「撤销 / 清点」");
        } else if (annotating) {
            setHint("批注：选工具后在图上绘制；「平移」可移动图纸");
        } else {
            setHint("单指平移 · 双指缩放 · 双击复位");
        }
        buildSides();
        applyFullscreen();
    }

    /** 按当前页签重建两侧二级按钮（左栏选择类、右栏操作类）。 */
    private void buildSides() {
        ArrayList<SideMenu.Item> items = new ArrayList<>();
        int leftSplit = -1;   // <0 表示按数量对半
        switch (curTab) {
            case TAB_MEASURE:
                for (final MeasureMode m : MeasureMode.values()) {
                    items.add(new SideMenu.Item(shortLabel(m.label), new Runnable() {
                        @Override public void run() {
                            saveMeasureEntry();
                            cadView.setMeasureKind(m);
                            MeasureMode k = cadView.getMeasureKind();
                            setHint(k.label + "：" + k.hint + " · 轻点取点 / 长按放大镜吸附");
                            cadView.post(new Runnable() {
                                @Override public void run() { buildSides(); }
                            });
                        }
                    }).active(cadView.getMeasureKind() == m));
                }
                items.add(new SideMenu.Item("比例", new Runnable() {
                    @Override public void run() {
                        MeasureScaleDialog.show(DxfActivity.this, cadView, null);
                    }
                }));
                items.add(new SideMenu.Item("正交", new Runnable() {
                    @Override public void run() {
                        boolean on = !cadView.isOrthoSnap();
                        cadView.setOrthoSnap(on);
                        setHint(on ? "正交约束：轻点取点自动锁水平 / 竖直（长按精确吸附不受影响）"
                                : "正交约束已关闭：轻点取点恢复自由");
                        buildSides();
                    }
                }).active(cadView.isOrthoSnap()));
                // v1.6.6：点错可撤销 / 清点，不必重新选一轮
                items.add(new SideMenu.Item("撤销", new Runnable() {
                    @Override public void run() {
                        cadView.removeLastPoint();
                        setHint("已撤销最后一个测量点");
                    }
                }));
                items.add(new SideMenu.Item("清点", new Runnable() {
                    @Override public void run() {
                        cadView.clearMeasure();
                        setHint("已清空本轮测量点 · 继续取点即可");
                    }
                }));
                // v1.9.0：公差 / 双单位设置
                items.add(new SideMenu.Item("公差", new Runnable() {
                    @Override public void run() {
                        ToleranceDialog.show(DxfActivity.this, tolerance, display.dualUnits,
                                new ToleranceDialog.OnSaved() {
                                    @Override public void onSaved(Tolerance t, boolean dual) {
                                        tolerance = t;
                                        display.dualUnits = dual;
                                        AppPrefs.saveTolerance(DxfActivity.this, t);
                                        AppPrefs.saveDisplay(DxfActivity.this, display);
                                        cadView.refreshMeasure();   // 让当前结果立刻按新设置重算
                                        setHint(t.summary());
                                    }
                                });
                    }
                }).active(tolerance != null && tolerance.enabled));
                // v1.9.0：面积模式把某条边改成真实圆弧（精确面积 / 周长）
                items.add(new SideMenu.Item("弧段", new Runnable() {
                    @Override public void run() {
                        if (cadView.getMeasureKind() != MeasureMode.AREA) {
                            Toast.makeText(DxfActivity.this, "请先切到「面积」模式",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (cadView.getMeasurePointsFlat().length < 2) {
                            Toast.makeText(DxfActivity.this,
                                    "先在面积模式取至少 1 个边界点，再添加圆弧段",
                                    Toast.LENGTH_SHORT).show();
                            return;
                        }
                        cadView.startArcSegment();
                        setHint("圆弧边界：起点自动用上一个边界点，接着取「弧上点」与「终点」");
                    }
                }).active(cadView.isArcPicking()));
                items.add(new SideMenu.Item("撤弧", new Runnable() {
                    @Override public void run() {
                        cadView.clearArcSegments();
                        setHint("已清除全部圆弧段，面积恢复按折线计算");
                    }
                }));
                leftSplit = 4;   // 左栏四种线性量测，右栏面积/坐标/半径/比例/正交/撤销/清点/公差/弧段/撤弧
                break;

            case TAB_ANNO: {
                String[] names = {"自由线", "箭头", "引线", "云线", "文字", "平移",
                        "橡皮", "撤销", "颜色", "清空", "完成"};
                final int[] modes = {Annotation.FREE, Annotation.ARROW, Annotation.LEADER,
                        Annotation.CLOUD, Annotation.TEXT, Annotation.PAN, Annotation.ERASER};
                for (int i = 0; i < names.length; i++) {
                    if (i < 7) {
                        final int m = modes[i];
                        items.add(new SideMenu.Item(shortLabel(names[i]), new Runnable() {
                            @Override public void run() {
                                annoOverlay.setMode(m);
                                setHint("批注工具：" + annoName(m) + " · 在图上拖动绘制");
                                annoOverlay.post(new Runnable() {
                                    @Override public void run() { buildSides(); }
                                });
                            }
                        }).active(annoOverlay.getMode() == m));
                    } else if (i == 7) {
                        items.add(new SideMenu.Item("撤销", new Runnable() {
                            @Override public void run() { annoOverlay.undo(); }
                        }));
                    } else if (i == 8) {
                        items.add(new SideMenu.Item("颜色", new Runnable() {
                            @Override public void run() { cycleAnnotationColor(); }
                        }));
                    } else if (i == 9) {
                        items.add(new SideMenu.Item("清空", new Runnable() {
                            @Override public void run() { annoOverlay.clear(); }
                        }));
                    } else {
                        items.add(new SideMenu.Item("完成", new Runnable() {
                            @Override public void run() { menu.selectTab(TAB_BROWSE, true); }
                        }));
                    }
                }
                break;
            }

            case TAB_VIEW:
                items.add(new SideMenu.Item("图层", new Runnable() {
                    @Override public void run() { LayerDialog.show(DxfActivity.this, cadView, null); }
                }));
                items.add(new SideMenu.Item("显示", new Runnable() {
                    @Override public void run() {
                        DisplayDialog.show(DxfActivity.this, display, false, new Runnable() {
                            @Override public void run() {
                                cadView.setDrawSettings(display);
                                applyFullscreen();
                            }
                        });
                    }
                }));
                items.add(new SideMenu.Item("拾取", new Runnable() {
                    @Override public void run() {
                        PickSettings.show(DxfActivity.this, config, new Runnable() {
                            @Override public void run() { cadView.setPickConfig(config); }
                        });
                    }
                }));
                items.add(new SideMenu.Item("反色", new Runnable() {
                    @Override public void run() { toggleInvert(); }
                }).active(display.invert));
                items.add(new SideMenu.Item("全屏", new Runnable() {
                    @Override public void run() { toggleFullscreen(); }
                }));
                items.add(new SideMenu.Item("复位", new Runnable() {
                    @Override public void run() { cadView.resetView(); }
                }));
                items.add(new SideMenu.Item("清标注", new Runnable() {
                    @Override public void run() {
                        cadView.clearMeasure();
                        setHint("已清除当前测量标注");
                    }
                }));
                break;

            case TAB_BROWSE:
            default:
                items.add(new SideMenu.Item("复位", new Runnable() {
                    @Override public void run() { cadView.resetView(); }
                }));
                items.add(new SideMenu.Item("反色", new Runnable() {
                    @Override public void run() { toggleInvert(); }
                }).active(display.invert));
                items.add(new SideMenu.Item("全屏", new Runnable() {
                    @Override public void run() { toggleFullscreen(); }
                }));
                break;

            case TAB_FILE:
                items.add(new SideMenu.Item("导出", new Runnable() {
                    @Override public void run() {
                        Exporter.share(DxfActivity.this, cadView.exportBitmap(), openedName);
                    }
                }));
                items.add(new SideMenu.Item("打印", new Runnable() {
                    @Override public void run() {
                        Exporter.printBitmap(DxfActivity.this, cadView.exportBitmap(), openedName);
                    }
                }));
                items.add(new SideMenu.Item("框选", new Runnable() {
                    @Override public void run() { startCrop(); }
                }));
                items.add(new SideMenu.Item("记录", new Runnable() {
                    @Override public void run() { showMeasureLog(); }
                }));
                items.add(new SideMenu.Item("单位", new Runnable() {
                    @Override public void run() { showUnitMenu(); }
                }));
                items.add(new SideMenu.Item("固化", new Runnable() {
                    @Override public void run() { pinMeasure(); }
                }));
                if (cadView.dimCount() > 0) {
                    // v1.13.0：逐条删除固化标注（点哪条删哪条）
                    items.add(new SideMenu.Item("固删", new Runnable() {
                        @Override public void run() {
                            dimPickMode = true;
                            menu.selectTab(TAB_BROWSE, true);
                            setHint("点一下图纸上的固化标注即删除；点空白处退出");
                        }
                    }));
                    items.add(new SideMenu.Item("固清", new Runnable() {
                        @Override public void run() {
                            cadView.clearDims();
                            AppPrefs.saveDims(DxfActivity.this, curPageKey(), cadView.dimsToJson());
                            setHint("已清除固化尺寸");
                            buildSides();
                        }
                    }));
                }
                items.add(new SideMenu.Item("清单", new Runnable() {
                    @Override public void run() {
                        AnnoListDialog.show(DxfActivity.this, cadView.getAnnotationOverlay(), cadView,
                                new Runnable() {
                                    @Override public void run() {
                                        if (!curPageKey().isEmpty())
                                            AppPrefs.saveAnnotations(DxfActivity.this, curPageKey(),
                                                    annoOverlay.toJson());
                                    }
                                });
                    }
                }));
                if (pdfPageCount > 1) {
                    items.add(new SideMenu.Item("上页", new Runnable() {
                        @Override public void run() { prevPage(); }
                    }));
                    items.add(new SideMenu.Item("下页", new Runnable() {
                        @Override public void run() { nextPage(); }
                    }));
                }
                break;
        }
        if (leftSplit >= 0) menu.setItems(items, leftSplit);
        else menu.setItems(items);
    }

    /** 报告副标题用的时间戳。 */
    private static String dateStamp() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                .format(new java.util.Date());
    }

    /** 「自由长度」→「自由」；两字标签在 48dp 竖栏内可完整显示。 */
    private static String shortLabel(String s) {
        if (s == null) return "";
        if (s.length() <= 2) return s;
        return s.substring(0, 2);
    }

    private static String annoName(int mode) {
        switch (mode) {
            case Annotation.FREE: return "自由线";
            case Annotation.ARROW: return "箭头";
            case Annotation.LEADER: return "引线（画完输入文字）";
            case Annotation.CLOUD: return "云线";
            case Annotation.TEXT: return "文字";
            case Annotation.PAN: return "平移";
            case Annotation.ERASER: return "橡皮";
            default: return "批注";
        }
    }

    private void toggleInvert() {
        display.invert = !display.invert;
        AppPrefs.saveDisplay(this, display);
        cadView.setDrawSettings(display);
        buildSides();
    }

    private void toggleFullscreen() {
        display.fullscreen = !display.fullscreen;
        AppPrefs.saveDisplay(this, display);
        applyFullscreen();
    }

    private void pinMeasure() {
        if (cadView.pinMeasurement()) {
            AppPrefs.saveDims(this, curPageKey(), cadView.dimsToJson());
            Toast.makeText(this, "已固化尺寸标注（" + cadView.dimCount() + " 处）",
                    Toast.LENGTH_SHORT).show();
            buildSides();
        } else {
            Toast.makeText(this, "先完成一次测量再固化", Toast.LENGTH_SHORT).show();
        }
    }

    /** 把当前完整测量结果存入记录并持久化（退出测量 / 切换模式时调用）。 */
    private void saveMeasureEntry() {
        if (!cadView.hasCompleteResult()) return;
        String main = cadView.currentResultMain();
        String detail = cadView.currentResultDetail();
        // v1.10.0：来回切页签 / 导出前补存时，同一条结果不重复入库
        java.util.List<MeasureLog.Entry> list = measureLog.entries();
        if (!list.isEmpty()) {
            MeasureLog.Entry last = list.get(list.size() - 1);
            String ld = last.detail == null ? "" : last.detail;
            if (last.main.equals(main) && ld.equals(detail == null ? "" : detail)) return;
        }
        measureLog.add(cadView.getMeasureKind().label, main, detail);
        AppPrefs.saveMeasureLog(this, curPageKey(), measureLog.toJson());
    }

    private void showMeasureLog() {
        MeasureLogDialog.show(this, measureLog, openedName, new Runnable() {
            @Override public void run() {
                AppPrefs.saveMeasureLog(DxfActivity.this, curPageKey(), measureLog.toJson());
            }
        }, display.dualUnits, tolerance);
    }

    /** 显示单位选择：在比例尺标定基础上再做 mm/cm/m/in 换算。 */
    private void showUnitMenu() {
        final String[] opts = {"原始单位", "mm", "cm", "m", "inch"};
        final String cur = cadView.getDisplayUnit();
        int sel = 0;
        for (int i = 1; i < opts.length; i++) if (opts[i].equalsIgnoreCase(cur)) sel = i;
        new AlertDialog.Builder(this)
                .setTitle("显示单位")
                .setSingleChoiceItems(opts, sel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cadView.setDisplayUnit(w == 0 ? "" : opts[w]);
                        AppPrefs.saveUnit(DxfActivity.this, w == 0 ? "" : opts[w]);
                        d.dismiss();
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    // ================================================================
    // 批注
    // ================================================================
    private static final int[] ANNO_COLORS = {
            0xFFFF5252, 0xFFFFB300, 0xFF40C4FF, 0xFF69F0AE, 0xFFB388FF};
    private int annoColorIdx = 0;

    private void cycleAnnotationColor() {
        annoColorIdx = (annoColorIdx + 1) % ANNO_COLORS.length;
        annoOverlay.setColor(ANNO_COLORS[annoColorIdx]);
        Toast.makeText(this, "批注颜色已切换", Toast.LENGTH_SHORT).show();
    }

    /** 二级信息条只显示左侧说明、右侧数值清空。 */
    private void setHint(String s) {
        if (infoTv != null) infoTv.setText(s);
        if (resultTv != null) resultTv.setText("");
    }

    private void promptAnnotationText(final float sx, final float sy) {
        final EditText et = new EditText(this);
        et.setHint("输入批注文字");
        et.setTextSize(14);
        new AlertDialog.Builder(this)
                .setTitle("文字批注")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        annoOverlay.addText(sx, sy, et.getText().toString());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** v1.8.0：引线折线画完后输入说明文字。 */
    private void promptLeaderText(final float[] drawingPts) {
        final EditText et = new EditText(this);
        et.setHint("输入引线说明文字");
        et.setTextSize(14);
        new AlertDialog.Builder(this)
                .setTitle("引线标注")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        annoOverlay.addLeader(drawingPts, et.getText().toString());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ================================================================
    // v1.8.0：图纸对比（选第二份矢量图纸 → 几何签名差分 → 叠加高亮）
    // ================================================================





    // ==================== v1.10.0：标注包 / 框选 ====================















    // ================================================================
    // v1.13.0 按比例打印（1:1 / 1:2 …）
    // ================================================================



    private void startCrop() {        if (cropOverlay == null) {
            cropOverlay = new CropOverlay(this);
            cropOverlay.setCallback(new CropOverlay.Callback() {
                @Override public void onCropped(Rect r) { cropAndShare(r); }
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

    private void cropAndShare(Rect r) {
        hideCrop();
        Bitmap full = cadView.exportBitmap();
        if (full == null) {
            Toast.makeText(this, "画面尚未就绪，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        int[] ov = new int[2], cv = new int[2];
        cropOverlay.getLocationInWindow(ov);
        cadView.getLocationInWindow(cv);
        int dx = cv[0] - ov[0], dy = cv[1] - ov[1];
        Bitmap out = Exporter.cropRegion(full, r.left + dx, r.top + dy, r.width(), r.height());
        if (out == null) {
            Toast.makeText(this, "框选区域超出画面，请重新框选", Toast.LENGTH_SHORT).show();
            return;
        }
        Exporter.share(this, out, openedName + "_局部");
        setHint("已导出框选区域 " + out.getWidth() + " × " + out.getHeight() + " px");
    }

    @Override
    protected void onPause() {
        super.onPause();
        // 记住本图退出时的视角，下次打开直接回到原处（未加载成功时不写，避免存下单位矩阵）
        if (cadView != null && cadView.hasContent()) {
            bookmarks.last = cadView.saveViewState();
            AppPrefs.saveViewBookmarks(this, annoKey, bookmarks.toJson());
        }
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

    /** 全屏沉浸：隐藏一级页签、两侧竖栏与信息条，右下角保留退出按钮。 */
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
        annoKey = asset != null ? "asset:" + asset
                : "uri:" + (uri == null ? name : uri.toString());
        annoOverlay.loadJson(AppPrefs.loadAnnotations(this, annoKey));
        AppPrefs.addRecent(this, name, uri == null ? "" : uri.toString(),
                asset == null ? "" : asset, false, title);
        setTitle(title + " - 加载中…");
        AsyncTask.THREAD_POOL_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                try {
                    InputStream in = asset != null
                            ? getAssets().open(asset)
                            : getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("无法读取文件");
                    String ext = FileTypes.extOf(name);
                    if (FileTypes.isPage(ext)) {
                        try {
                            loadPageFromStream(in, name, ext, title);
                        } finally {
                            try { in.close(); } catch (Exception ignored) { }
                        }
                        return;
                    }
                    final DxfParser.Result[] holder = new DxfParser.Result[1];
                    final String[] notice = {null};
                    try {
                        holder[0] = parseByExt(DxfActivity.this, in, FileTypes.extOf(name));
                    } catch (Exception primary) {
                        // 内置示例的 DWG 若设备端原生库无法解码，回退到随包预转换的同名 DXF。
                        // 仅对 assets 内置示例生效；用户外部导入的 DWG 仍如实报错。
                        String mirror = (asset != null && name.toLowerCase().endsWith(".dwg"))
                                ? name.substring(0, name.length() - 4) + ".dxf" : null;
                        if (mirror == null) throw primary;
                        InputStream m = null;
                        try {
                            m = getAssets().open(mirror);
                            DxfParser.Result rr = new DxfParser().parse(m);
                            if (!rr.hasGeom || rr.entities.isEmpty()) throw primary;
                            holder[0] = rr;
                            notice[0] = "设备原生库暂不支持该 DWG，已显示随包预转换的 DXF（图形内容一致）";
                        } catch (Exception ignored) {
                            throw primary;
                        } finally {
                            if (m != null) try { m.close(); } catch (Exception ignored) { }
                        }
                    }
                    try { in.close(); } catch (Exception ignored) { }
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            DxfParser.Result r = holder[0];
                            setTitle(title + " · " + r.entities.size() + " 图元");
                            cadView.setResult(r);
                            // setResult 会清空尺寸标注，须在其后按文件 key 载入
                            cadView.loadDimsJson(AppPrefs.loadDims(DxfActivity.this, annoKey));
                            measureLog.loadJson(AppPrefs.loadMeasureLog(DxfActivity.this, annoKey));
                            cadView.setDisplayUnit(AppPrefs.loadUnit(DxfActivity.this));
                            // 恢复上次退出时的视角（无记录时保持 fitToScreen 结果）
                            ViewBookmarks bm = ViewBookmarks.load(
                                    AppPrefs.loadViewBookmarks(DxfActivity.this, annoKey));
                            bookmarks.marks.clear();
                            bookmarks.marks.addAll(bm.marks);
                            bookmarks.last = bm.last;
                            if (bookmarks.last != null) {
                                final float[] v = bookmarks.last;
                                cadView.post(new Runnable() {
                                    @Override public void run() { cadView.restoreViewState(v); }
                                });
                            }
                            if (notice[0] != null) {
                                Toast.makeText(DxfActivity.this, notice[0], Toast.LENGTH_LONG).show();
                            } else if (!r.hasGeom) {
                                Toast.makeText(DxfActivity.this,
                                        "未找到可显示的图元", Toast.LENGTH_LONG).show();
                            }
                        }
                    });
                } catch (final Throwable e) {
                    // v1.26.0：用 Throwable 兜住 OutOfMemoryError 等 Error——
                    // 大图 / 畸形文件在后台线程 OOM 时若只 catch(Exception) 会直接闪退。
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            setTitle(title);
                            String m = e.getMessage();
                            String why = (e instanceof OutOfMemoryError)
                                    ? "文件过大或设备内存不足，请换用更小的文件"
                                    : (m == null ? e.getClass().getSimpleName() : m);
                            FormatGuideDialog.showFailure(DxfActivity.this, "图纸解析失败",
                                    FileTypes.extOf(name), "解析失败: " + why);
                        }
                    });
                }
            }
        });
    }

    // ================================================================
    // 页面位图模式：PDF（系统 PdfRenderer）/ 扫描图片
    // ================================================================

    /**
     * v1.26.0：页面格式（PDF / 位图）统一「流式落盘 + 从文件解码」，不再把整份文件
     * 读进 byte[]。工程图纸 PDF 常有几十 MB，readAllBytes 会产生「输入流数据 +
     * ByteArrayOutputStream 内部数组 + toByteArray 副本 + 文件写出副本」多份内存，
     * 在低内存机型上直接 OOM——而 OOM 是 Error，原来的 catch(Exception) 抓不住，
     * 表现就是「打开闪退」。落盘后只读 1KB 文件头做校验，彻底消除这个峰值。
     */
    private void loadPageFromStream(InputStream in, String name, String ext,
                                    String title) throws Exception {
        final File f = File.createTempFile("cadpage",
                ext.equals("pdf") ? ".pdf" : ".img", getCacheDir());
        try {
            copyTo(in, f);
            if (ext.equals("pdf")) {
                // 只读文件头做校验，绝不全量载入
                byte[] head = readHead(f, 1024);
                String sig = new String(head, 0, Math.min(5, head.length), "US-ASCII");
                if (head.length < 5 || !sig.startsWith("%PDF")) {
                    throw new Exception("不是有效的 PDF 文件（文件头缺少 %PDF，可能已损坏或实际是其他格式）");
                }
                if (new String(head, "ISO-8859-1").contains("/Encrypt")) {
                    throw new Exception("该 PDF 已加密（受密码保护），暂不支持；请先在电脑上解除密码后重试");
                }
                pdfTempFile = f;
                // v1.26.2：先关掉上一份 PDF 的旧资源，再打开新的；PFD 存为成员字段保持强引用
                closePdfQuietly();
                try {
                    pdfPfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                    pdfRenderer = new PdfRenderer(pdfPfd);
                } catch (Throwable pe) {
                    closePdfQuietly();
                    throw new Exception("PDF 无法渲染（可能已损坏或格式不受支持）：" + pe.getMessage());
                }
                pdfPageCount = pdfRenderer.getPageCount();
                pdfPageIndex = 0;
                pageTitle = title;
                if (pdfPageCount <= 0) throw new Exception("PDF 没有页面");
                // v1.11.0：按水位决定页缓存张数与渲染分辨率
                pdfLevel = DeviceMemory.level();
                pdfScale = Perf.pdfScale(pdfLevel);
                int cap = Math.min(Perf.pdfPageCap(pdfLevel), pdfPageCount);
                long perPage = Math.max(1, Runtime.getRuntime().maxMemory() / 24);
                pdfCache = new PdfPageCache(cap, perPage * cap);
                renderPdfPage();
                return;
            }
            // 图片：从文件探测尺寸，按 2048 长边降采样解码，避免扫描大图 OOM
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), probe);
            int longest = Math.max(probe.outWidth, probe.outHeight);
            int sample = 1;
            while (longest / sample > 2048) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            final Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
            if (bmp == null) throw new Exception("无法解码图片：" + name);
            final String t = title;
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    cadView.setPageBitmap(bmp, "px");
                    setTitle(t + " · " + bmp.getWidth() + "×" + bmp.getHeight() + " px");
                    Toast.makeText(DxfActivity.this,
                            "图片为位图，默认按像素测量；点「测量」页签里的「比例」用已知长度标定后显示实际尺寸",
                            Toast.LENGTH_LONG).show();
                }
            });
        } finally {
            // PDF 由 pdfTempFile 持有、onDestroy 统一删除；校验失败的 PDF 与所有图片即时清理
            if (pdfTempFile != f) f.delete();
        }
    }

    /** 流式复制输入到本地文件（恒定 16KB 缓冲，内存占用与文件大小无关）。 */
    private static void copyTo(InputStream in, File dst) throws Exception {
        FileOutputStream fo = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
            fo.flush();
        } finally {
            fo.close();
        }
    }

    /** 只读取文件前 len 个字节用于格式校验。 */
    private static byte[] readHead(File f, int len) throws Exception {
        java.io.FileInputStream fi = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[len];
            int n = fi.read(b);
            return n <= 0 ? new byte[0] : java.util.Arrays.copyOf(b, n);
        } finally {
            fi.close();
        }
    }

    private volatile boolean pageRendering = false;
    /** PdfRenderer 同一时刻只允许打开一页，所有渲染串行进入这把锁。 */
    private final Object pdfLock = new Object();

    /**
     * v1.11.0：翻页即时显示 + 相邻页预渲染。
     *
     * <p>渲染走单线程队列：翻页请求插到队首并清掉积压（urgent），
     * 当前页渲染完再按顺序预渲染前后各一页。命中缓存时直接上屏，不再重新 openPage。
     */
    private void renderPdfPage() {
        enqueuePdfPage(pdfPageIndex, true);
    }

    private void enqueuePdfPage(int index, boolean urgent) {
        if (pdfRenderer == null) return;
        synchronized (pdfQueue) {
            if (urgent) {
                pdfQueue.clear();
                pdfQueue.addFirst(Integer.valueOf(index));
                pageRendering = true;
            } else {
                if (index < 0 || index >= pdfPageCount) return;
                if (pdfQueue.contains(Integer.valueOf(index))) return;
                PdfPageCache c = pdfCache;
                if (c != null && c.has(index)) return;
                pdfQueue.addLast(Integer.valueOf(index));
            }
            if (pdfWorkerRunning) return;
            pdfWorkerRunning = true;
        }
        AsyncTask.THREAD_POOL_EXECUTOR.execute(pdfWorker);
    }

    private final Runnable pdfWorker = new Runnable() {
        @Override public void run() {
            while (true) {
                int index;
                synchronized (pdfQueue) {
                    Integer head = pdfQueue.pollFirst();
                    if (head == null || pdfRenderer == null) {
                        pdfWorkerRunning = false;
                        return;
                    }
                    index = head.intValue();
                }
                // 已经翻走的预加载任务直接丢弃（省一次几十毫秒的渲染）
                if (index != pdfPageIndex && Math.abs(index - pdfPageIndex) > 1) continue;
                Bitmap bmp = pdfCache == null ? null : pdfCache.get(index);
                if (bmp == null) {
                    try {
                        bmp = renderPageBitmap(index);
                    } catch (Throwable t) {
                        bmp = null;
                    }
                    if (bmp != null && pdfCache != null) {
                        pdfCache.put(index, bmp, cadView.currentPageBitmap());
                    }
                }
                if (bmp == null) {
                    if (index == pdfPageIndex) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                pageRendering = false;
                                if (curTab == TAB_FILE) buildSides();
                                Toast.makeText(DxfActivity.this,
                                        "PDF 页渲染失败", Toast.LENGTH_LONG).show();
                            }
                        });
                    }
                    continue;
                }
                final Bitmap out = bmp;
                final boolean isCurrent = (index == pdfPageIndex);
                if (isCurrent) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (index != pdfPageIndex) return;   // 期间又翻页了
                            pageRendering = false;
                            cadView.setPageBitmap(out, "px");
                            // 载入本页专属的批注/固化尺寸/测量记录（修复跨页串显）
                            restorePageState(index);
                            setTitle(pageTitle + " · 第 " + (index + 1) + "/"
                                    + pdfPageCount + " 页");
                            if (curTab == TAB_FILE) buildSides();
                            if (index == 0) {
                                // v1.26.2：真正渲染失败（全黑）时给可落地提示，而不是让用户
                                // 对着黑屏以为是 App 坏了；正常页仍给测量说明。
                                if (isBlankBitmap(out)) {
                                    Toast.makeText(DxfActivity.this,
                                            "PDF 第一页渲染为空白/黑屏：文件可能已加密或使用了不受支持的图形特性。"
                                                    + "请用 Adobe Reader 打开后「另存为」标准 PDF 再试。",
                                            Toast.LENGTH_LONG).show();
                                } else {
                                    Toast.makeText(DxfActivity.this,
                                            "PDF 默认按页面像素测量；点「比例」标定后显示实际尺寸（翻页保留比例）",
                                            Toast.LENGTH_LONG).show();
                                }
                            }
                        }
                    });
                    // 当前页上屏后，后台预热前后各一页
                    enqueuePdfPage(index + 1, false);
                    enqueuePdfPage(index - 1, false);
                }
            }
        }
    };

    /** 渲染一页到新 Bitmap（串行）。分辨率按内存水位缩放。 */
    private Bitmap renderPageBitmap(int index) throws Exception {
        synchronized (pdfLock) {
            if (pdfRenderer == null) throw new Exception("PDF 未打开");
            PdfRenderer.Page page = pdfRenderer.openPage(index);
            try {
                int pw = page.getWidth(), ph = page.getHeight();
                // v1.26.4 真正根因：CAD 按 1:1 导出的工程图 PDF 页面尺寸极大（A0/A1 常达上万 point）。
                // 旧代码 `d<0.4 → 强制 0.4` 的本意是防止小图模糊，却把大幅面页面「反向放大」：
                // 20000×14000 的页面被放大成 8000×5600 位图 ≈ 179MB，直接 OOM 或渲染黑屏闪退。
                // 这正是「CAD 看图王能看（它做瓦片分块渲染）、本 App 不能看」的根本原因。
                // 新策略：以「位图总像素硬上限」为准自适应，永不放大小页、绝不超出内存预算。
                // 保留原设计对小页面的适度放大（长边约 2048，清晰），关键是删掉旧的
                // `if(d<0.4) d=0.4` —— 那句下限会把超大页面反向放大成上百 MB 位图。
                final long MAX_PIXELS = 4_000_000L;   // ≈16MB 硬上限，仅作双保险
                float d = Math.min(2048f / Math.max(1, Math.max(pw, ph)), 3f) * pdfScale;
                long px = (long) pw * ph;
                if (px * d * d > MAX_PIXELS) {
                    d = (float) Math.sqrt((double) MAX_PIXELS / px);
                }
                int bw = Math.max(1, (int) Math.floor(pw * d));
                int bh = Math.max(1, (int) Math.floor(ph * d));
                Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
                bmp.eraseColor(Color.WHITE);
                // 官方标准调用：transform=null 时 PDFium 用页面 MediaBox 等比适配、内容正立。
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                // 纯色页再尝试 PRINT 模式（少数 CAD 导出 PDF 只在 PRINT 模式出图）。
                if (isBlankBitmap(bmp)) {
                    bmp.eraseColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
                }
                return bmp;
            } finally {
                page.close();
            }
        }
    }

    /**
     * v1.26.3：检测一张页位图是否为「纯色空页」（整页几乎同一亮度 = 内容没画出来）。
     * 覆盖三种失败表现：全黑、全白、以及被 eraseColor 覆盖后未渲染的纯底。
     * 采样整幅画面的网格点，只要出现足够亮度的差异就说明有线/字，判为正常。
     */
    private static boolean isBlankBitmap(Bitmap b) {
        if (b == null || b.isRecycled()) return true;
        int w = b.getWidth(), h = b.getHeight();
        if (w < 8 || h < 8) return false;
        int steps = 16;
        int lo = 255, hi = 0;
        for (int i = 0; i <= steps; i++) {
            for (int j = 0; j <= steps; j++) {
                int x = w * i / steps, y = h * j / steps;
                if (x >= w) x = w - 1;
                if (y >= h) y = h - 1;
                int c = b.getPixel(x, y);
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, bl = c & 0xFF;
                int lum = (r * 299 + g * 587 + bl * 114) / 1000;
                if (lum < lo) lo = lum;
                if (lum > hi) hi = lum;
            }
        }
        // 亮度跨度极小 = 整页纯色（全黑 / 全白 / 单一底色），视为没有渲染出内容。
        // 正常工程图即便留白多，也必有线条边框产生明显明暗差（>24），不会误判。
        return (hi - lo) < 24;
    }

    private void prevPage() {
        if (pdfPageIndex > 0) {
            savePageState();            // 先落盘当前页，再切换（批注/尺寸/记录按页隔离）
            pdfPageIndex--;
            pageRendering = true;
            Bitmap hit = pdfCache == null ? null : pdfCache.get(pdfPageIndex);
            if (hit != null) {
                cadView.setPageBitmap(hit, "px");
                restorePageState(pdfPageIndex);
                setTitle(pageTitle + " · 第 " + (pdfPageIndex + 1) + "/" + pdfPageCount + " 页");
                pageRendering = false;
                if (curTab == TAB_FILE) buildSides();
            } else {
                renderPdfPage();
            }
        }
    }

    private void nextPage() {
        if (pdfPageIndex < pdfPageCount - 1) {
            savePageState();
            pdfPageIndex++;
            pageRendering = true;
            Bitmap hit = pdfCache == null ? null : pdfCache.get(pdfPageIndex);
            if (hit != null) {
                cadView.setPageBitmap(hit, "px");
                restorePageState(pdfPageIndex);
                setTitle(pageTitle + " · 第 " + (pdfPageIndex + 1) + "/" + pdfPageCount + " 页");
                pageRendering = false;
                if (curTab == TAB_FILE) buildSides();
                enqueuePdfPage(pdfPageIndex + 1, false);
            } else {
                renderPdfPage();
            }
        }
    }

    private static byte[] readAllBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /**
     * v1.26.2：统一关闭 PDF 资源。顺序必须先 renderer 后 PFD——
     * PdfRenderer.close() 释放 native 端，PFD.close() 再释放文件描述符；
     * 反过来会让 renderer 持有悬空 fd。两者都置 null 避免重复关闭。
     */
    private void closePdfQuietly() {
        if (pdfRenderer != null) {
            try { pdfRenderer.close(); } catch (Throwable ignored) { }
            pdfRenderer = null;
        }
        if (pdfPfd != null) {
            try { pdfPfd.close(); } catch (Throwable ignored) { }
            pdfPfd = null;
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        synchronized (pdfQueue) {
            pdfQueue.clear();
        }
        if (pdfCache != null) {
            pdfCache.clear(cadView == null ? null : cadView.currentPageBitmap());
            pdfCache = null;
        }
        closePdfQuietly();
        if (pdfTempFile != null) {
            pdfTempFile.delete();
            pdfTempFile = null;
        }
    }

    /** 按扩展名选择解析器：DXF / DWG / SVG(Z) / HPGL / G-code / Gerber。 */
    private static DxfParser.Result parseByExt(android.content.Context ctx, InputStream in,
                                               String ext) throws Exception {
        if (ext.equals("dwg")) return DwgParser.parse(ctx, in);
        if (ext.equals("svg")) return new SvgParser().parse(in);
        if (ext.equals("svgz")) return new SvgParser().parse(new GZIPInputStream(in));
        if (ext.equals("plt") || ext.equals("hpgl") || ext.equals("hpg")
                || ext.equals("hgl")) return new HpglParser().parse(in);
        if (ext.equals("nc") || ext.equals("gcode") || ext.equals("tap")
                || ext.equals("ngc") || ext.equals("cnc") || ext.equals("gco")
                || ext.equals("gc")) return new GcodeParser().parse(in);
        if (FileTypes.isGerber(ext)) return new GerberParser().parse(in);
        return new DxfParser().parse(in);
    }

    private String fileName(Uri uri) {
        // v1.22.0：zip 解压出的 cache 文件是 file:// URI，直接从 path 取名（query 无效）
        if (uri != null && "file".equalsIgnoreCase(uri.getScheme())) {
            String p = uri.getPath();
            if (p != null) {
                int slash = p.lastIndexOf('/');
                String base = slash >= 0 ? p.substring(slash + 1) : p;
                // 还原 zip_<时间戳>_<原名> 中的真实文件名（扩展名是分流关键）
                if (base.startsWith("zip_")) {
                    int second = base.indexOf('_', 4);
                    if (second > 4) base = base.substring(second + 1);
                }
                if (!base.isEmpty()) return base;
            }
        }
        String name = "图纸";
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
        if (name == null || name.isEmpty()) name = "图纸.dxf";
        return name;
    }
}
