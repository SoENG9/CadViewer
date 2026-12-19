package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** 拾取参数配置对话框：吸附阈值（默认 10px，可 4–32）与放大镜倍率（2–4×）。 */
public final class PickSettings {

    private PickSettings() {}

    public static void show(Activity act, final PickConfig cfg, final Runnable onChanged) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 24, 36, 12);

        TextView tip = new TextView(act);
        tip.setText("长按 300ms 进入拾取：选取十字在手指上方，十字位置就是实际选取点；"
                + "放大镜固定显示在左上角，拖动实时预览，松手锁定最佳特征。\n"
                + "吸附优先级：交点 > 圆心/中心 > 顶点 > 边中点 > 面中心；"
                + "背面与被遮挡的内部特征自动剔除。");
        tip.setTextSize(13f);
        tip.setTextColor(0xFFB0BEC5);
        tip.setPadding(0, 0, 0, 20);
        root.addView(tip);

        final TextView snapTv = new TextView(act);
        snapTv.setTextSize(15f);
        snapTv.setTextColor(0xFFFFE082);
        root.addView(snapTv);
        final SeekBar snapBar = new SeekBar(act);
        snapBar.setMax(32 - 4);
        snapBar.setProgress(Math.max(0, Math.min(28, cfg.snapPx - 4)));
        snapTv.setText("吸附阈值：" + cfg.snapPx + " px");
        snapBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                snapTv.setText("吸附阈值：" + (4 + p) + " px");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(snapBar);

        final TextView magTv = new TextView(act);
        magTv.setTextSize(15f);
        magTv.setTextColor(0xFFFFE082);
        magTv.setPadding(0, 20, 0, 0);
        root.addView(magTv);
        final SeekBar magBar = new SeekBar(act);
        magBar.setMax(4);                       // 2.0 + 0.5 * i
        int mp = Math.round((cfg.magnify - 2f) / 0.5f);
        magBar.setProgress(Math.max(0, Math.min(4, mp)));
        magTv.setText("放大镜：" + String.format("%.1f", cfg.magnify) + " ×");
        magBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                magTv.setText("放大镜：" + String.format("%.1f", 2f + 0.5f * p) + " ×");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(magBar);

        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("拾取设置");
        b.setView(root);
        b.setPositiveButton("确定", new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface dialog, int which) {
                cfg.snapPx = 4 + snapBar.getProgress();
                cfg.magnify = 2f + 0.5f * magBar.getProgress();
                cfg.clamp();
                if (onChanged != null) onChanged.run();
            }
        });
        b.setNegativeButton("取消", null);
        b.show();
    }
}
