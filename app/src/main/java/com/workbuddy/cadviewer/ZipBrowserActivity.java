package com.workbuddy.cadviewer;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;

/** v1.22.0：zip 包浏览页——列出包内可打开的图纸 / 模型，选中后解到 cache 再进对应查看页。 */
public class ZipBrowserActivity extends Activity {

    /** 单条解压上限 200MB，防 zip bomb。 */
    private static final long MAX_ENTRY = 200L * 1024 * 1024;
    /** 最多列出 200 个条目。 */
    private static final int MAX_COUNT = 200;

    private LinearLayout listBox;
    private Uri zipUri;
    private ArrayList<ZipOpen.Entry> entries;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applyFullscreen();
        int pad = (int) (getResources().getDisplayMetrics().density * 16);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0E1116);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("压缩包内的图纸 / 模型");
        title.setTextColor(Ui.TXT);
        title.setTextSize(18);
        title.setPadding(0, 0, 0, 4);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("正在扫描压缩包…");
        sub.setTextColor(Ui.TXT_SUB);
        sub.setTextSize(12);
        root.addView(sub);

        ScrollView sv = new ScrollView(this);
        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        sv.addView(listBox, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        zipUri = getIntent() != null ? getIntent().getData() : null;
        if (zipUri == null) {
            Toast.makeText(this, "未指定压缩包", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        // 外部分享进来的 URI 可能带读权限
        Intent in = getIntent();
        if (in.getFlags() != 0) {
            try { getContentResolver().takePersistableUriPermission(zipUri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
        }
        scanZip(sub);
    }

    private void applyFullscreen() {
        View decor = getWindow().getDecorView();
        decor.setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void scanZip(final TextView status) {
        AsyncTask.THREAD_POOL_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                final ArrayList<ZipOpen.Entry> result = new ArrayList<ZipOpen.Entry>();
                Throwable err = null;
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(zipUri);
                    if (in == null) throw new Exception("无法读取压缩包");
                    result.addAll(ZipOpen.listDrawings(in, MAX_COUNT));
                } catch (Throwable t) {
                    err = t;
                } finally {
                    if (in != null) try { in.close(); } catch (Exception ignored) { }
                }
                final Throwable finalErr = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() { showList(result, finalErr, status); }
                });
            }
        });
    }

    private void showList(ArrayList<ZipOpen.Entry> result, Throwable err, TextView status) {
        if (err != null) {
            status.setText("扫描失败：" + (err.getMessage() == null ? err.toString() : err.getMessage()));
            return;
        }
        entries = result;
        if (entries.isEmpty()) {
            status.setText("压缩包内没有可打开的图纸 / 模型（支持 DXF / DWG / PDF / 图片 / STL / STEP 等）");
            return;
        }
        status.setText("共 " + entries.size() + " 个文件，点按打开：");
        for (int i = 0; i < entries.size(); i++) {
            final ZipOpen.Entry e = entries.get(i);
            int color = e.kind == 0 ? Ui.BLUE : e.kind == 1 ? Ui.GREEN : Ui.ACCENT;
            LinearLayout row = Ui.listItem(this, e.kindText(), color, e.name, true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openEntry(e); }
            });
            listBox.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) row.getLayoutParams();
            lp.bottomMargin = (int) (getResources().getDisplayMetrics().density * 6);
        }
    }

    private void openEntry(final ZipOpen.Entry e) {
        AsyncTask.THREAD_POOL_EXECUTOR.execute(new Runnable() {
            @Override public void run() {
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(zipUri);
                    if (in == null) throw new Exception("无法读取压缩包");
                    byte[] data = ZipOpen.extract(in, e.rawName, MAX_ENTRY);
                    if (data == null) throw new Exception("包内找不到该文件");
                    String safe = ZipOpen.safeName(e.name);
                    File tmp = new File(getCacheDir(), "zip_" + System.nanoTime() + "_" + safe);
                    FileOutputStream fos = new FileOutputStream(tmp);
                    fos.write(data);
                    fos.close();
                    final File target = tmp;
                    runOnUiThread(new Runnable() {
                        @Override public void run() { launchViewer(target, e); }
                    });
                } catch (final Throwable ex) {
                    // v1.26.0：兜住解压大条目时的 OOM，避免 zip 浏览页闪退
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            String m = ex.getMessage();
                            String why = (ex instanceof OutOfMemoryError)
                                    ? "包内文件过大，设备内存不足"
                                    : (m == null ? ex.toString() : m);
                            Toast.makeText(ZipBrowserActivity.this,
                                    "解压失败：" + why, Toast.LENGTH_LONG).show();
                        }
                    });
                } finally {
                    if (in != null) try { in.close(); } catch (Exception ignored) { }
                }
            }
        });
    }

    private void launchViewer(File file, ZipOpen.Entry e) {
        Intent it = new Intent(this, e.kind == 1 ? Model3DActivity.class : DxfActivity.class);
        it.putExtra("tempFile", file.getAbsolutePath());
        it.putExtra("label", e.name);
        try {
            startActivity(it);
        } catch (Exception ex) {
            Toast.makeText(this, "无法打开：" + ex.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }
}
