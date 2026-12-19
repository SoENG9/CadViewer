package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 测量记录对话框：列表浏览、复制文本、导出 CSV、清空。
 * 记录由宿主 Activity 在测量完成 / 退出测量时写入 MeasureLog 并持久化。
 */
public final class MeasureLogDialog {

    private MeasureLogDialog() {}

    public static void show(final Activity act, final MeasureLog log,
                            final String title, final Runnable onChanged) {
        show(act, log, title, onChanged, false, null);
    }

    /** v1.9.0：带双单位换算与公差判定的记录视图。 */
    public static void show(final Activity act, final MeasureLog log,
                            final String title, final Runnable onChanged,
                            final boolean dualUnits, final Tolerance tol) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (act.getResources().getDisplayMetrics().density * 14);
        root.setPadding(pad, pad, pad, pad);

        // v1.13.0：单条删除后重建对话框（先关旧的，避免层层叠加）
        final AlertDialog[] holder = new AlertDialog[1];
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = new Runnable() {
            @Override public void run() {
                if (holder[0] != null) holder[0].dismiss();
                show(act, log, title, onChanged, dualUnits, tol);
            }
        };

        if (log.size() == 0) {
            TextView empty = new TextView(act);
            empty.setText("暂无记录。测量得到完整结果后（退出测量或切换模式）会自动存入这里。");
            empty.setTextColor(0xFF9E9E9E);
            empty.setTextSize(13);
            root.addView(empty);
        } else {
            ScrollView sc = new ScrollView(act);
            LinearLayout list = new LinearLayout(act);
            list.setOrientation(LinearLayout.VERTICAL);
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);
            for (int i = log.size() - 1; i >= 0; i--) {
                MeasureLog.Entry e = log.entries().get(i);
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, pad / 2, 0, pad / 2);
                TextView t1 = new TextView(act);
                t1.setText((i + 1) + ". [" + e.mode + "]  " + e.main
                        + ResultDecorator.entrySuffix(e.main, dualUnits, tol, e.mode));
                Integer verdictColor = ResultDecorator.entryColor(e.main, tol, e.mode);
                t1.setTextColor(verdictColor != null ? verdictColor : 0xFFFFE082);
                t1.setTextSize(14);
                row.addView(t1);
                if (!e.detail.isEmpty()) {
                    TextView t2 = new TextView(act);
                    t2.setText(e.detail);
                    t2.setTextColor(0xFF9FB0BC);
                    t2.setTextSize(12);
                    row.addView(t2);
                }
                TextView t3 = new TextView(act);
                t3.setText(f.format(new Date(e.time)));
                t3.setTextColor(0xFF6E7B85);
                t3.setTextSize(11);
                row.addView(t3);

                LinearLayout wrap = new LinearLayout(act);
                wrap.setOrientation(LinearLayout.HORIZONTAL);
                wrap.setGravity(Gravity.CENTER_VERTICAL);
                wrap.addView(row, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                final int delIndex = i;
                TextView del = new TextView(act);
                del.setText("删除");
                del.setTextSize(12);
                del.setTextColor(0xFFEF9A9A);
                del.setPadding(pad / 2, pad / 2, pad / 2, pad / 2);
                del.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        log.remove(delIndex);
                        if (onChanged != null) onChanged.run();
                        Toast.makeText(act, "已删除 1 条记录", Toast.LENGTH_SHORT).show();
                        act.getWindow().getDecorView().post(rebuild[0]);
                    }
                });
                wrap.addView(del);
                list.addView(wrap);
            }
            sc.addView(list);
            root.addView(sc, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        LinearLayout btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER);
        if (log.size() > 0) {
            btns.addView(action(act, "复制全部", new Runnable() {
                @Override public void run() {
                    ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("measure", log.toText(title)));
                    Toast.makeText(act, "已复制 " + log.size() + " 条记录", Toast.LENGTH_SHORT).show();
                }
            }));
            btns.addView(action(act, "导出 CSV", new Runnable() {
                @Override public void run() {
                    Exporter.saveCsv(act, log.toCsv(title), title);
                    if (onChanged != null) onChanged.run();
                }
            }));
            btns.addView(action(act, "清空", new Runnable() {
                @Override public void run() {
                    log.clear();
                    if (onChanged != null) onChanged.run();
                    Toast.makeText(act, "记录已清空", Toast.LENGTH_SHORT).show();
                    act.getWindow().getDecorView().post(rebuild[0]);
                }
            }));
        }
        btns.addView(action(act, "关闭", null));
        root.addView(btns);


        holder[0] = new AlertDialog.Builder(act)
                .setTitle("测量记录（" + log.size() + " 条）")
                .setView(root)
                .show();
    }

    private static Button action(Activity act, String label, final Runnable r) {
        Button b = new Button(act);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(18, 10, 18, 10);
        if (r != null) {
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { r.run(); }
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(6, 0, 6, 0);
        b.setLayoutParams(lp);
        return b;
    }
}
