package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;

/** 显示设置：背景色、反色、线宽倍率、全屏沉浸（2D）；3D 时额外显示线框叠加开关。 */
public final class DisplayDialog {

    private DisplayDialog() {}

    public static void show(final Activity act, final DrawSettings s,
                            final boolean is3d, final Runnable onChanged) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 20, 32, 10);

        TextView tip = new TextView(act);
        tip.setText(is3d
                ? "设置对 3D 视图生效；背景色与反色同时作用于模型底色。"
                : "设置对 2D 图纸生效；反色会把线条/文字颜色取反，方便查看浅底扫描图。");
        tip.setTextSize(12f);
        tip.setTextColor(0xFFB0BEC5);
        tip.setPadding(0, 0, 0, 16);
        root.addView(tip);

        TextView bgTitle = new TextView(act);
        bgTitle.setText("背景颜色");
        bgTitle.setTextSize(14f);
        bgTitle.setTextColor(0xFFFFE082);
        root.addView(bgTitle);

        final RadioGroup bg = new RadioGroup(act);
        bg.setOrientation(RadioGroup.HORIZONTAL);
        final int[] bgColors = {DrawSettings.BG_DARK, DrawSettings.BG_LIGHT, DrawSettings.BG_BLUE};
        String[] names = {"深色", "浅色", "蓝图"};
        for (int i = 0; i < names.length; i++) {
            RadioButton rb = new RadioButton(act);
            rb.setText(names[i]);
            rb.setTextSize(12f);
            rb.setId(i + 1);
            bg.addView(rb);
            if (bgColors[i] == s.bgColor) bg.check(i + 1);
        }
        root.addView(bg);

        final CheckBox invert = new CheckBox(act);
        invert.setText("反色显示（线条/文字颜色取反）");
        invert.setTextSize(13f);
        invert.setChecked(s.invert);
        root.addView(invert);

        if (!is3d) {
            final TextView lwTv = new TextView(act);
            lwTv.setText("线宽倍率：" + String.format("%.1f", s.lineWidthScale) + " ×");
            lwTv.setTextSize(14f);
            lwTv.setTextColor(0xFFFFE082);
            lwTv.setPadding(0, 14, 0, 0);
            root.addView(lwTv);
            SeekBar lw = new SeekBar(act);
            lw.setMax(25);
            lw.setProgress(Math.round(s.lineWidthScale * 10f) - 5);
            lw.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                    lwTv.setText("线宽倍率：" + String.format("%.1f", (p + 5) / 10f) + " ×");
                }
                @Override public void onStartTrackingTouch(SeekBar b) { }
                @Override public void onStopTrackingTouch(SeekBar b) { }
            });
            root.addView(lw);
            final SeekBar lwBar = lw;

            final CheckBox fs = new CheckBox(act);
            fs.setText("全屏沉浸（隐藏顶栏与底部面板）");
            fs.setTextSize(13f);
            fs.setChecked(s.fullscreen);
            root.addView(fs);

            new AlertDialog.Builder(act)
                    .setTitle("显示设置")
                    .setView(root)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            int id = bg.getCheckedRadioButtonId();
                            s.bgColor = (id >= 1 && id <= 3) ? bgColors[id - 1] : DrawSettings.BG_DARK;
                            s.invert = invert.isChecked();
                            s.lineWidthScale = (lwBar.getProgress() + 5) / 10f;
                            s.fullscreen = fs.isChecked();
                            s.clamp();
                            AppPrefs.saveDisplay(act, s);
                            if (onChanged != null) onChanged.run();
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        } else {
            final CheckBox edge = new CheckBox(act);
            edge.setText("边描（台阶 / 端面 / 轮廓线）");
            edge.setTextSize(13f);
            edge.setChecked(s.edges);
            root.addView(edge);
            final CheckBox colors = new CheckBox(act);
            colors.setText("模型原色（读取文件自带颜色 / 材质）");
            colors.setTextSize(13f);
            colors.setChecked(s.modelColors);
            root.addView(colors);
            new AlertDialog.Builder(act)
                    .setTitle("3D 显示设置")
                    .setView(root)
                    .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int w) {
                            int id = bg.getCheckedRadioButtonId();
                            s.bgColor = (id >= 1 && id <= 3) ? bgColors[id - 1] : DrawSettings.BG_DARK;
                            s.invert = invert.isChecked();
                            s.edges = edge.isChecked();
                            s.modelColors = colors.isChecked();
                            s.clamp();
                            AppPrefs.saveDisplay(act, s);
                            if (onChanged != null) onChanged.run();
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }
    }
}
