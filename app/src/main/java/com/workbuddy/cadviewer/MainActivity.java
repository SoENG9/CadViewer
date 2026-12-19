package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** 首页：打开文件 + 内置 2D/3D 示例图纸列表。 */
public class MainActivity extends Activity {

    private static final int REQ_OPEN_2D = 1;
    private static final int REQ_OPEN_3D = 2;
    private LinearLayout recentBox;

    /** {assets 文件名, 列表显示名} —— v1.20.0：示例精简到 2D / 3D 各 1 个代表，其余移除。 */
    private static final String[][] SAMPLES_2D = {
            {"01_flange.dxf", "法兰盘工程图 · DXF（文字 / 尺寸 / 中心线，可直接试测量）"},
    };
    private static final String[][] SAMPLES_3D = {
            {"11_flange.stl", "法兰盘 · STL（可直接试旋转 / 测量）"},
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        Button btn2d = findViewById(R.id.btnOpen2d);
        Button btn3d = findViewById(R.id.btnOpen3d);

        // v1.6.9：主按钮琥珀卡片 + 按压缩放反馈（色板统一 Ui.ACCENT_DK）
        Ui.cardButton(btn2d, this, Ui.ACCENT_DK, 0xFF8A6000, Ui.ACCENT_LT, 12, 0);
        Ui.cardButton(btn3d, this, Ui.ACCENT_DK, 0xFF8A6000, Ui.ACCENT_LT, 12, 0);

        btn2d.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFile(REQ_OPEN_2D); }
        });
        btn3d.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { pickFile(REQ_OPEN_3D); }
        });


        LinearLayout list = findViewById(R.id.sampleList);
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        recentBox.setVisibility(View.GONE);
        addHeader(list, "最近打开", recentBox);
        refreshRecent();
        addGroup(list, "内置 2D 示例图纸（" + SAMPLES_2D.length + "）", SAMPLES_2D, false);
        addGroup(list, "内置 3D 示例模型（" + SAMPLES_3D.length + "）", SAMPLES_3D, true);
        addInfoGroup(list, "格式兼容与转换指引（PRT 等原生 CAD 格式）",
                "原生 CAD 格式（.prt / .sldprt / .ipt / .CATPart / .x_t / .jt 等）"
                        + "是厂商私有的参数化 B-rep 二进制文件，无公开规范、需商业内核授权，"
                        + "手机端无法直接解析。\n\n"
                        + "请在桌面端「另存为 / 导出」为 STEP、IGES、STL、OBJ、glTF、PDF 或 DXF，"
                        + "再传到手机打开 —— 这些格式本 App 均已支持，且能测量、拾取。\n\n"
                        + "点下方按钮查看完整对照表与原因说明。");

        // v1.21.0：支持从文件管理器「打开方式」、聊天/相册「分享」进入，统一分流。
        // v1.26.0：提取为方法，冷启动与「已在后台时跳转打开」复用同一入口。
        handleIncoming(getIntent());
    }

    /**
     * v1.26.0：App 已在后台时，从外部 App「跳转打开」会复用本实例、只回调 onNewIntent，
     * 不再走 onCreate。若只在 onCreate 里读 getIntent()，新传来的文件就被丢掉——
     * 这正是「跳转打开有时没反应 / 打不开」的根因之一。这里统一处理两种入口。
     */
    @Override protected void onNewIntent(Intent incoming) {
        super.onNewIntent(incoming);
        setIntent(incoming); // 让 displayNameFor / extFromUri 读到本次的新 intent
        handleIncoming(incoming);
    }

    /** 从 VIEW(getData) 或 SEND(EXTRA_STREAM) 中取出外部文件 URI 并分流。 */
    private void handleIncoming(Intent incoming) {
        Uri data = null;
        if (incoming != null) {
            data = incoming.getData();
            if (data == null && incoming.getExtras() != null) {
                Object extra = incoming.getExtras().get(Intent.EXTRA_STREAM);
                if (extra instanceof Uri) {
                    data = (Uri) extra;
                } else if (extra instanceof java.util.ArrayList) {
                    java.util.ArrayList<?> uris = (java.util.ArrayList<?>) extra;
                    if (!uris.isEmpty() && uris.get(0) instanceof Uri) data = (Uri) uris.get(0);
                }
            }
        }
        if (data != null) dispatchExternal(data);
    }

    /**
     * v1.21.0：统一处理外部传入的文件 URI。
     * ① 先尝试持久化读权限（SAF 授权），避免重启后「最近打开」失效；
     * ② 识别扩展名分流；识别不出时不再直接拒绝，而是让用户选「按 2D / 3D 打开」。
     */
    private void dispatchExternal(final Uri uri) {
        // v1.26.0：外部 URI  atypical（伪造/已失效/无权限）可能在 query/Mime 判定阶段抛异常，
        // 这里是打开总入口，兜住后可给出提示而不是首页直接闪退。
        try {
            dispatchExternalInner(uri);
        } catch (final Throwable t) {
            String m = t.getMessage();
            Toast.makeText(this, "打开文件失败：" + (m == null ? t.getClass().getSimpleName() : m),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void dispatchExternalInner(final Uri uri) {
        persistUriPermission(uri);
        final String ext = extFromUri(uri);
        if (FileTypes.isProprietary(ext)) {
            // 冷启动时等窗口就绪再弹窗，避免 token 未建立
            final String e2 = ext;
            View anchor = findViewById(R.id.sampleList);
            if (anchor == null) anchor = getWindow().getDecorView();
            anchor.post(new Runnable() {
                @Override public void run() { FormatGuideDialog.showForExt(MainActivity.this, e2); }
            });
            return;
        }
        int kind;
        if (ZipOpen.isZip(ext)) kind = 2;
        else if (FileTypes.is2d(ext)) kind = 0;
        else if (FileTypes.is3d(ext)) kind = 1;
        else kind = -1; // 识别不出：让用户在两种查看器里选
        if (kind < 0) {
            // 部分 App（如钉钉/微信）只给 octet-stream 且文件名无后缀：让用户明确选，
            // 而不是直接判「打不开」——这是「有时没法打开」的主要来源之一。
            showOpenAsDialog(uri);
        } else {
            // v1.23.0：统一先本地化到 cache 再转交，彻底规避跨应用 content URI 授权二次转交失效。
            stageAndOpen(uri, ext, kind);
        }
    }

    /**
     * v1.23.0：外部 App（钉钉 / 微信 / 文件管理器 …）传来的 content URI 多为一次性读授权，
     * 且 provider 常 exported=false。若把原始 URI 直接转交查看页，二次授权在多数 ROM 上失效，
     * 查看页 openInputStream 抛 SecurityException（典型报错：Permission Denial ... not exported）。
     *
     * 解决：在 MainActivity 仍持有授权的此刻，先把内容复制到本 App 私有 cache（保留真实扩展名），
     * 再用本地路径转交查看页——全程不再依赖跨进程 URI 授权。复制在后台线程进行，避免卡 UI。
     *
     * @param kind 0=2D, 1=3D, 2=zip
     */
    private void stageAndOpen(final Uri uri, final String ext, final int kind) {
        stageAndOpen(uri, ext, kind, null, null);
    }

    /**
     * v1.26.1：可指定「失败时清理的失效记录 uri」与「成功时写入最近打开的真实文件名」。
     * @param purgeUriOnFail 本地化失败（如临时授权过期）时要从最近打开移除的 uri，可为 null
     * @param recentName     成功时写入最近打开的显示名，可为 null（则用 displayNameFor 推断）
     */
    private void stageAndOpen(final Uri uri, final String ext, final int kind,
                              final String purgeUriOnFail, final String recentName) {
        final ProgressDialog pd = new ProgressDialog(this);
        pd.setMessage("正在打开文件…");
        pd.setCancelable(false);
        pd.show();
        new AsyncTask<Void, Void, Object>() {
            @Override protected Object doInBackground(Void... ignored) {
                InputStream in = null;
                OutputStream out = null;
                try {
                    // 关键：此处 MainActivity 仍持有外部 intent 授予的读权限，openInputStream 可用
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) return new Exception("无法读取该文件（来源未提供读取权限）");
                    String e = ext;
                    if (e == null || e.isEmpty()) e = "bin";
                    String safe = e.replaceAll("[^A-Za-z0-9]", "");
                    if (safe.isEmpty()) safe = "bin";
                    File dir = new File(getCacheDir(), "incoming");
                    if (!dir.exists()) dir.mkdirs();
                    // 每次用时间戳避免同名覆盖；查看页以 label 显示友好名
                    File dst = new File(dir, "in_" + System.currentTimeMillis() + "." + safe);
                    out = new FileOutputStream(dst);
                    byte[] buf = new byte[16384];
                    int n;
                    long total = 0;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        // 240MB 上限，防超大文件耗尽存储
                        if (total > 240L * 1024 * 1024) {
                            return new Exception("文件超过 240MB，暂不支持");
                        }
                        out.write(buf, 0, n);
                    }
                    out.flush();
                    return dst;
                } catch (Exception e) {
                    return e;
                } finally {
                    try { if (in != null) in.close(); } catch (Exception ignored2) { }
                    try { if (out != null) out.close(); } catch (Exception ignored2) { }
                }
            }

            @Override protected void onPostExecute(Object result) {
                try { pd.dismiss(); } catch (Exception ignored) { }
                if (isFinishing()) return;
                if (result instanceof Exception) {
                    // v1.26.1：从「最近打开」进来且本地化失败 = 该记录的临时授权已过期，
                    // 自动移除这条坏记录，避免每次点都报同一个错。
                    final boolean fromRecent = purgeUriOnFail != null && !purgeUriOnFail.isEmpty();
                    if (fromRecent) {
                        AppPrefs.removeRecentByUri(MainActivity.this, purgeUriOnFail);
                        refreshRecent();
                    }
                    final String msg = ((Exception) result).getMessage();
                    String title = fromRecent ? "这个文件已无法打开" : "无法读取外部文件";
                    String body = fromRecent
                            ? "「最近打开」里的这条记录来自钉钉 / 微信等应用的临时文件，访问授权已过期，"
                                    + "已自动从列表移除。\n\n请在钉钉 / 文件管理器里重新点开该文件并选择本 App，"
                                    + "或先把文件保存到手机「下载」再打开。"
                            : "来源应用限制了本文件的读取权限（" + msg + "）。\n\n"
                                    + "请先把文件保存到手机「下载 / 文件管理」，再在本 App 内用「打开文件」选择它；"
                                    + "或直接把文件作为附件重新分享一次。";
                    new android.app.AlertDialog.Builder(MainActivity.this)
                            .setTitle(title)
                            .setMessage(body)
                            .setPositiveButton("知道了", null)
                            .show();
                    return;
                }
                File local = (File) result;
                String label = recentName != null && !recentName.isEmpty()
                        ? recentName : displayNameFor(uri, ext);
                // v1.26.1：用本地化后的 file:// 路径回填「最近打开」，下次点开不再依赖外部授权。
                // 显示名用真实文件名，uri 用本地路径；zip 同样记一条，进 zip 浏览页。
                String localUri = android.net.Uri.fromFile(local).toString();
                String shownName = (label != null && !label.isEmpty()) ? label : local.getName();
                AppPrefs.addRecent(MainActivity.this, shownName, localUri, "", kind == 1, shownName);
                Intent it;
                if (kind == 2) {
                    it = new Intent(MainActivity.this, ZipBrowserActivity.class);
                    it.setData(android.net.Uri.fromFile(local));
                    it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } else {
                    it = new Intent(MainActivity.this, kind == 1 ? Model3DActivity.class : DxfActivity.class);
                    it.putExtra("tempFile", local.getAbsolutePath());
                    it.putExtra("label", label);
                }
                try {
                    startActivity(it);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "无法打开：" + e.getMessage(), Toast.LENGTH_SHORT).show();
                }
            }
        }.execute();
    }

    /** 从 URI 尽量取一个友好显示名（用于查看页标题与「最近打开」），失败则用扩展名占位。 */
    private String displayNameFor(Uri uri, String ext) {
        // 分享场景：EXTRA_SUBJECT / EXTRA_TITLE 常带真实文件名（钉钉/微信等）
        Intent in = getIntent();
        if (in != null) {
            String[] keys = {Intent.EXTRA_SUBJECT, Intent.EXTRA_TITLE};
            for (String k : keys) {
                String s = in.getStringExtra(k);
                if (s != null && !s.trim().isEmpty()) {
                    String e = FileTypes.extOf(s);
                    if (!e.isEmpty()) return s.trim(); // 带扩展名才当文件名，纯标题跳过
                }
            }
        }
        // SAF / content provider 的 DISPLAY_NAME
        Cursor c = null;
        try {
            c = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String n = c.getString(i);
                    if (n != null && !n.isEmpty()) return n;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        // URI path 末段（file:// 或路径里带名字的 content）
        String path = uri != null ? uri.getLastPathSegment() : null;
        if (path != null && !path.isEmpty() && path.contains(".")) return path;
        return ext != null && !ext.isEmpty() ? ("文件." + ext) : "外部文件";
    }

    /** 转交给查看页时必须带上读权限 flag，否则 content URI 在子页 openInputStream 会 SecurityException。 */
    private void launchViewer(Uri uri, Class<?> cls) {
        Intent it = new Intent(this, cls);
        it.setData(uri);
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(it);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** v1.22.0：zip 包交给浏览页列出包内文件。 */
    private void launchZipBrowser(Uri uri) {
        Intent it = new Intent(this, ZipBrowserActivity.class);
        it.setData(uri);
        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(it);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开压缩包：" + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    /** SAF 选择的文件可持久化授权，重启后「最近打开」仍能读取；普通 VIEW 无此 flag 时静默跳过。 */
    private void persistUriPermission(Uri uri) {
        Intent in = getIntent();
        if (uri == null || in == null || !"content".equalsIgnoreCase(uri.getScheme())
                || (in.getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0) return;
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) { }
    }

    /** 无法识别类型时，让用户明确选择按 2D 图纸还是 3D 模型打开。 */
    private void showOpenAsDialog(final Uri uri) {
        String[] opts = {"按 2D 图纸打开（DXF / PDF / 图片 …）", "按 3D 模型打开（STL / STEP / OBJ …）"};
        new android.app.AlertDialog.Builder(this)
                .setTitle("无法识别文件类型，按哪种方式打开？")
                .setItems(opts, new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface d, int which) {
                        String e = extFromUri(uri);
                        if (e.isEmpty()) e = which == 0 ? "dxf" : "stl";
                        stageAndOpen(uri, e, which == 0 ? 0 : 1);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 上次异常启动过时，在首页顶部给一条可点提示（不打扰正常使用）。 */
    @Override protected void onResume() {
        super.onResume();
        refreshRecent();
    }

    /** 首页「最近打开」分组：从本地偏好读取，返回首页时自动刷新。 */
    private void refreshRecent() {
        if (recentBox == null) return;
        recentBox.removeAllViews();
        final java.util.List<AppPrefs.Recent> recents = AppPrefs.loadRecent(this);
        // v1.24.0：过滤历史空壳/临时记录（"图纸"/"模型"占位、in_ 时间戳缓存名），
        // 并跳过本地化文件已被系统清理的失效项，避免列表被垃圾条目污染。
        java.util.List<AppPrefs.Recent> valid = new java.util.ArrayList<>();
        for (AppPrefs.Recent r : recents) {
            String shown = (r.display != null && !r.display.isEmpty()) ? r.display : r.name;
            if (shown == null || shown.isEmpty()) continue;
            if (shown.equals("图纸") || shown.equals("模型")
                    || shown.matches("in_\\d+\\..*")) continue;
            // 本地化 cache 文件随系统清理可能已不存在：校验 file:// 路径是否还在
            if (r.uri != null && r.uri.startsWith("file://")) {
                String p = r.uri.substring(7);
                if (!new java.io.File(p).exists()) continue;
            }
            valid.add(r);
        }
        if (valid.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText("暂无记录 · 打开任意图纸/模型后会自动出现在这里");
            tv.setTextColor(Ui.TXT_SUB);
            tv.setTextSize(12);
            tv.setPadding(0, 4, 0, 8);
            recentBox.addView(tv);
            return;
        }
        for (final AppPrefs.Recent r : valid) {
            final String shown = (r.display != null && !r.display.isEmpty()) ? r.display : r.name;
            // v1.6.9：列表项改「2D/3D 徽章 + 文件名」卡片；v1.24.0 用友好显示名
            LinearLayout row = Ui.listItem(this, r.is3d ? "3D" : "2D",
                    r.is3d ? Ui.GREEN : Ui.BLUE, shown, true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    final String shown = (r.display != null && !r.display.isEmpty()) ? r.display : r.name;
                    // v1.24.0：zip 记录进浏览页（历史记录里 zip 的 is3d=false，旧版会误进 2D 页）
                    boolean isZip = ZipOpen.isZip(FileTypes.extOf(shown));
                    final int kind = isZip ? 2 : (r.is3d ? 1 : 0);
                    if (!r.asset.isEmpty()) {
                        // 内置示例：本地 assets，直接打开
                        Intent it = new Intent(MainActivity.this,
                                kind == 1 ? Model3DActivity.class : DxfActivity.class);
                        it.putExtra("asset", r.asset);
                        it.putExtra("label", shown);
                        try { startActivity(it); }
                        catch (Exception ex) {
                            Toast.makeText(MainActivity.this, "无法打开：" + ex.getMessage(),
                                    Toast.LENGTH_SHORT).show();
                        }
                        return;
                    }
                    if (r.uri.isEmpty()) {
                        Toast.makeText(MainActivity.this, "记录已失效，请重新选择文件",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Uri u = Uri.parse(r.uri);
                    String scheme = u.getScheme();
                    if ("content".equalsIgnoreCase(scheme)) {
                        // v1.26.1：历史记录里的 content URI（如钉钉 fileprovider）临时授权多半已过期。
                        // 不再裸转交（会报 No content provider / Permission Denial），而是先本地化；
                        // 失败即自动清理该坏记录并给可落地提示。
                        String ext = FileTypes.extOf(shown);
                        if (ext.isEmpty()) ext = FileTypes.extOf(r.uri);
                        stageAndOpen(u, ext, kind, r.uri, shown);
                    } else {
                        // file:// 本地缓存：直接打开，无需再本地化
                        Intent it = new Intent(MainActivity.this,
                                kind == 2 ? ZipBrowserActivity.class
                                        : (kind == 1 ? Model3DActivity.class : DxfActivity.class));
                        it.setData(u);
                        it.putExtra("label", shown);
                        if ("content".equalsIgnoreCase(scheme)) {
                            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        }
                        try { startActivity(it); }
                        catch (Exception ex) {
                            Toast.makeText(MainActivity.this, "无法打开：" + ex.getMessage(),
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, 6);
            recentBox.addView(row, lp);
        }
        Button clear = new Button(this);
        clear.setText("清空最近打开");
        clear.setTextSize(12);
        clear.setAllCaps(false);
        clear.setStateListAnimator(null);
        Ui.cardButton(clear, this, Ui.CARD, Ui.CARD_HI, Ui.TXT_SUB, 10, Ui.STROKE);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                AppPrefs.clearRecent(MainActivity.this);
                refreshRecent();
            }
        });
        recentBox.addView(clear);
    }

    /**
     * 可折叠示例分组：标题点击展开/收起，默认收起，避免示例变多后首页被长列表占满。
     */
    private void addGroup(LinearLayout parent, final String title, final String[][] items,
                          final boolean is3d) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setVisibility(View.GONE);

        for (int i = 0; i < items.length; i++) {
            final String asset = items[i][0];
            // v1.6.9：列表项改「2D/3D 徽章 + 名称」卡片
            LinearLayout row = Ui.listItem(this, is3d ? "3D" : "2D",
                    is3d ? Ui.GREEN : Ui.BLUE, items[i][1], true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, 0, 0, 6);
            row.setLayoutParams(lp);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent it = new Intent(MainActivity.this,
                            is3d ? Model3DActivity.class : DxfActivity.class);
                    it.putExtra("asset", asset);
                    it.putExtra("label", asset);
                    startActivity(it);
                }
            });
            box.addView(row);
        }

        addHeader(parent, title, box);
    }

    /** 可折叠的图文说明分组（与示例分组共用同一套折叠标题）。 */
    private void addInfoGroup(LinearLayout parent, String title, String summary) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setVisibility(View.GONE);

        TextView tv = new TextView(this);
        tv.setText(summary);
        tv.setTextColor(Ui.TXT_SUB);
        tv.setTextSize(13);
        tv.setLineSpacing(4f, 1f);
        tv.setPadding(8, 4, 8, 12);
        box.addView(tv);

        Button b = new Button(this);
        b.setText("查看完整格式对照表与原因说明");
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setStateListAnimator(null);
        Ui.cardButton(b, this, Ui.CARD, Ui.CARD_HI, Ui.TXT, 10, Ui.STROKE);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { FormatGuideDialog.showFullGuide(MainActivity.this); }
        });
        box.addView(b);

        addHeader(parent, title, box);
    }

    /** ▸ / ▾ 折叠标题，点击展开或收起内容盒（v1.18.0：改为低饱和卡片底，干净整洁）。 */
    private void addHeader(LinearLayout parent, final String title, final LinearLayout box) {
        final TextView h = new TextView(this);
        h.setText("▸  " + title);
        h.setTextColor(Ui.TXT);
        h.setTextSize(14);
        int hp = (int) (getResources().getDisplayMetrics().density * 12);
        h.setPadding(hp, hp, hp, hp);
        h.setBackground(Ui.round(this, Ui.CARD, 10, 0, 0));
        h.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean open = box.getVisibility() == View.VISIBLE;
                h.setText((open ? "▸  " : "▾  ") + title);
                if (open) {
                    box.setVisibility(View.GONE);
                } else {
                    box.setAlpha(0f);
                    box.setVisibility(View.VISIBLE);
                    box.animate().alpha(1f).setDuration(160).start();
                }
            }
        });
        parent.addView(h);
        parent.addView(box);
    }

    /**
     * SAF / content URI 的 path 常是 /document/1234 之类，不含真实扩展名。
     * 依次尝试 显式 EXTRA → path → DISPLAY_NAME → MIME 类型，尽量拿到可用于分流的扩展名。
     */
    private String extFromUri(Uri uri) {
        // 0) 优先用传递进来的文件名（SEND 场景常带 EXTRA_SUBJECT / clip description）
        Intent in = getIntent();
        if (in != null) {
            String sub = in.getStringExtra(Intent.EXTRA_SUBJECT);
            String e = FileTypes.extOf(sub);
            if (FileTypes.isSupported(e) || FileTypes.isProprietary(e) || ZipOpen.isZip(e)) return e;
        }
        // 1) URI path（file:// 或直接带名字的 content）
        String ext = FileTypes.extOf(uri.getPath());
        if (FileTypes.isSupported(ext) || FileTypes.isProprietary(ext) || ZipOpen.isZip(ext)) return ext;
        // 2) DISPLAY_NAME（用显式投影，兼容对 null projection 敏感的 provider）
        Cursor c = null;
        try {
            c = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String e = FileTypes.extOf(c.getString(i));
                    if (FileTypes.isSupported(e) || FileTypes.isProprietary(e) || ZipOpen.isZip(e)) return e;
                    if (!e.isEmpty()) ext = e;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        // 3) MIME 回退：覆盖 CAD / 模型常见 MIME 与 octet-stream 下的再一次文件名线索
        try {
            String type = getContentResolver().getType(uri);
            if (type != null) {
                String t = type.toLowerCase();
                if (t.contains("pdf")) return "pdf";
                if (t.startsWith("image/")) {
                    // 注意：svg 是矢量图纸，交给 DxfActivity 的 SVG 解析器，不能当位图 png
                    if (t.contains("svg")) return "svg";
                    if (t.contains("gif")) return "gif";
                    if (t.contains("webp")) return "webp";
                    if (t.contains("jpeg") || t.contains("jpg")) return "jpg";
                    if (t.contains("bmp")) return "bmp";
                    if (t.contains("heic") || t.contains("heif")) return "png"; // 尽力，解码失败会给提示
                    return "png";
                }
                if (t.contains("xml") && t.contains("svg")) return "svg";
                if (t.contains("dxf")) return "dxf";
                if (t.contains("dwg")) return "dwg";
                if (t.contains("step") || t.contains("stp") || t.contains("p21")) return "step";
                if (t.contains("iges") || t.contains("igs")) return "iges";
                if (t.contains("stl")) return "stl";
                if (t.contains("obj")) return "obj";
                if (t.contains("gltf") || t.contains("glb") || t.startsWith("model/")) return "glb";
                if (t.contains("ply")) return "ply";
                if (t.contains("3mf")) return "3mf";
                if (t.contains("zip") || t.contains("compressed") || t.contains("x-zip")) return "zip";
            }
        } catch (Exception ignored) { }
        return ext;
    }









    private void postToast(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void pickFile(int requestCode) {        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        Intent extra = new Intent(Intent.ACTION_GET_CONTENT);
        extra.setType("*/*");
        Intent chooser = Intent.createChooser(it, "选择文件");
        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{extra});
        try {
            startActivityForResult(chooser, requestCode);
        } catch (Exception e) {
            Toast.makeText(this, "未找到文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        takePersistablePermissionForResult(uri);
        String ext = extFromUri(uri);
        if (FileTypes.isProprietary(ext)) {
            FormatGuideDialog.showForExt(this, ext);
            return;
        }
        int kind;
        if (ZipOpen.isZip(ext)) kind = 2;
        else if (FileTypes.is2d(ext)) kind = 0;
        else if (FileTypes.is3d(ext)) kind = 1;
        else kind = (requestCode == REQ_OPEN_2D) ? 0 : 1; // 未识别：按用户所选按钮的类型尝试
        // v1.23.0：同样先本地化再转交，消除所有 URI 授权传递隐患
        stageAndOpen(uri, ext, kind);
    }

    /** onActivityResult 场景：持久化 SAF 授权（若 intent 允许）。 */
    private void takePersistablePermissionForResult(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) { }
    }
}
