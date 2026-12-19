package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

/**
 * 批注清单：列出全部批注（类型 / 内容 / 点数）。
 * 点条目 → 图纸定位到该批注；长按条目 → 删除单条（宿主回调持久化）。
 */
public final class AnnoListDialog {

    private static final String[] TYPE_NAMES = {"自由线", "箭头", "云线", "文字", "橡皮", "平移"};

    private AnnoListDialog() {}

    public static void show(final Activity act, final AnnotationOverlay overlay,
                            final Cad2DView cadView, final Runnable onChanged) {
        final ArrayList<Annotation> items = new ArrayList<>(overlay.items());
        if (items.isEmpty()) {
            Toast.makeText(act, "还没有批注。进入批注模式后即可在图上标注。", Toast.LENGTH_SHORT).show();
            return;
        }

        BaseAdapter ad = new BaseAdapter() {
            @Override public int getCount() { return items.size(); }
            @Override public Object getItem(int position) { return items.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                row.setPadding(24, 18, 24, 18);

                Annotation a = items.get(position);
                String name = a.type >= 0 && a.type < TYPE_NAMES.length ? TYPE_NAMES[a.type] : "?";
                String content = a.type == Annotation.TEXT && !a.text.isEmpty()
                        ? "「" + a.text + "」" : (a.pts.length / 2 + " 点");
                TextView tv = new TextView(act);
                tv.setText(String.format("%d. %s · %s", position + 1, name, content));
                tv.setTextSize(14);
                tv.setTextColor(0xFFECEFF1);
                tv.setSingleLine(true);
                row.addView(tv, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView hint = new TextView(act);
                hint.setText("点按定位 · 长按删除");
                hint.setTextColor(0xFF6E7B85);
                hint.setTextSize(11);
                row.addView(hint);
                return row;
            }
        };

        final AlertDialog[] holder = new AlertDialog[1];
        ListView lv = new ListView(act);
        lv.setAdapter(ad);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view,
                                              int position, long id) {
                Annotation a = items.get(position);
                if (a.pts.length >= 2) cadView.focusDrawingPoint(a.pts[0], a.pts[1]);
                holder[0].dismiss();
            }
        });
        lv.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view,
                                                     final int position, long id) {
                new AlertDialog.Builder(act)
                        .setTitle("删除第 " + (position + 1) + " 条批注？")
                        .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int w) {
                                overlay.removeAt(position);
                                if (onChanged != null) onChanged.run();
                                Toast.makeText(act, "已删除", Toast.LENGTH_SHORT).show();
                                holder[0].dismiss();
                                show(act, overlay, cadView, onChanged);   // 刷新列表
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
                return true;
            }
        });

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("批注清单（" + items.size() + " 条）")
                .setView(lv)
                .setNegativeButton("关闭", null)
                .show();
        holder[0] = dlg;
    }
}
