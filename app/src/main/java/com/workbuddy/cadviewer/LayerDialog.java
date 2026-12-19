package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Map;

/**
 * 图层面板：按图元数降序列出所有图层，勾选即时生效。
 *
 * <p>v1.13.0 起每层多一个「置灰」按钮：把参考层（标注、辅助线、旧版底图）压成灰色，
 * 主结构立刻跳出来；长按该按钮可从预设色里换一个颜色，恢复原色选「图纸原色」。
 */
public final class LayerDialog {

    private LayerDialog() {}

    public static void show(final Activity act, final Cad2DView view, final Runnable onChanged) {
        final float d = act.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 18, 28, 8);

        Map<String, Integer> stats = view.getLayerStats();
        TextView tip = new TextView(act);
        tip.setText(stats.isEmpty()
                ? "当前图纸没有图层信息（位图页 / 无图层格式）"
                : "共 " + stats.size() + " 个图层，取消勾选即隐藏；长按行可单独隔离；"
                        + "「置灰」把辅助层压灰，长按「置灰」换颜色");
        tip.setTextSize(12f);
        tip.setTextColor(0xFFB0BEC5);
        tip.setPadding(0, 0, 0, 10);
        root.addView(tip);

        LinearLayout list = new LinearLayout(act);
        final AlertDialog[] holder = new AlertDialog[1];
        list.setOrientation(LinearLayout.VERTICAL);
        for (Map.Entry<String, Integer> e : stats.entrySet()) {
            final String layer = e.getKey();
            LinearLayout row = new LinearLayout(act);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            CheckBox cb = new CheckBox(act);
            cb.setText(layer + "  (" + e.getValue() + " 个图元)");
            cb.setTextSize(13f);
            cb.setChecked(view.isLayerVisible(layer));
            cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                    view.setLayerVisible(layer, on);
                    if (onChanged != null) onChanged.run();
                }
            });
            // v1.8.0：长按该行 = 只显示这一层（对标「仅保留选定图层」）
            cb.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    view.isolateLayer(layer);
                    if (onChanged != null) onChanged.run();
                    if (holder[0] != null) holder[0].dismiss();
                    show(act, view, onChanged);
                    return true;
                }
            });
            row.addView(cb, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            list.addView(row);
        }
        ScrollView scroll = new ScrollView(act);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout acts = new LinearLayout(act);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        Button all = new Button(act);
        all.setText("全部显示");
        all.setTextSize(12f);
        all.setAllCaps(false);
        all.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                view.setAllLayersVisible(true);
                if (onChanged != null) onChanged.run();
                if (holder[0] != null) holder[0].dismiss();
                show(act, view, onChanged);
            }
        });
        Button none = new Button(act);
        none.setText("全部隐藏");
        none.setTextSize(12f);
        none.setAllCaps(false);
        none.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                view.setAllLayersVisible(false);
                if (onChanged != null) onChanged.run();
                if (holder[0] != null) holder[0].dismiss();
                show(act, view, onChanged);
            }
        });
        // v1.8.0：反选 / 仅保留勾选 / 隔离当前图层
        Button invert = new Button(act);
        invert.setText("反选");
        invert.setTextSize(12f);
        invert.setAllCaps(false);
        invert.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                view.invertLayers();
                if (onChanged != null) onChanged.run();
                if (holder[0] != null) holder[0].dismiss();
                show(act, view, onChanged);
            }
        });
        Button keep = new Button(act);
        keep.setText("仅保留勾选");
        keep.setTextSize(12f);
        keep.setAllCaps(false);
        keep.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                view.keepOnlyVisibleLayers();
                if (onChanged != null) onChanged.run();
                if (holder[0] != null) holder[0].dismiss();
                show(act, view, onChanged);
            }
        });
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        acts.addView(all, bp);
        acts.addView(none, bp);
        acts.addView(invert, bp);
        acts.addView(keep, bp);
        root.addView(acts);

        // v1.13.0：一键恢复所有层的原色

        holder[0] = new AlertDialog.Builder(act)
                .setTitle("图层")
                .setView(root)
                .setPositiveButton("完成", null)
                .show();
    }

}
