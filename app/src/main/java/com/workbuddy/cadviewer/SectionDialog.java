package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * 3D 剖面对话框（操作逻辑类似 Open CASCADE 的 CAD Assistant）：
 * 选择剖切平面轴向（X / Y / Z，模型局部坐标）、拖动滑块实时移动剖切位置、
 * 反方向剖切、显示/关闭剖面填充；旋转缩放与测量拾取在剖面开启时照常可用。
 */
public final class SectionDialog {

    private SectionDialog() {}

    public static void show(final Activity act, final Model3DView glView) {
        final int axis = glView.getClipAxis();
        final LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 24, 36, 12);

        TextView tip = new TextView(act);
        tip.setText("剖切平面垂直于所选轴（模型局部坐标）。拖动滑块实时移动平面，"
                + "保留滑块一侧的模型；剖面填充显示开口处的截面。\n"
                + "剖开后旋转、缩放、测量照常可用，被剖掉一侧的特征不再参与拾取。");
        tip.setTextSize(13f);
        tip.setTextColor(0xFFB0BEC5);
        tip.setPadding(0, 0, 0, 20);
        root.addView(tip);

        // ---- 轴选择 ----
        TextView axisTitle = new TextView(act);
        axisTitle.setText("剖切平面");
        axisTitle.setTextSize(15f);
        axisTitle.setTextColor(0xFFFFE082);
        root.addView(axisTitle);

        final Button[] axisBtns = new Button[3];
        final String[] axisNames = {"X（左右剖）", "Y（前后剖）", "Z（上下剖）"};
        final boolean[] updating = {false};
        LinearLayout axisRow = new LinearLayout(act);
        axisRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = new Button(act);
            b.setText(axisNames[i]);
            b.setTextSize(13);
            b.setAllCaps(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(4, 8, 4, 4);
            axisRow.addView(b, lp);
            axisBtns[i] = b;
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    glView.setClip(true, idx, glView.getClipPos(),
                            glView.isClipFlip(), glView.isClipCap());
                    highlight(axisBtns, idx);
                }
            });
        }
        highlight(axisBtns, axis);
        root.addView(axisRow);

        // ---- 位置滑块 ----
        final TextView posTv = new TextView(act);
        posTv.setTextSize(15f);
        posTv.setTextColor(0xFFFFE082);
        posTv.setPadding(0, 20, 0, 0);
        root.addView(posTv);
        final SeekBar posBar = new SeekBar(act);
        posBar.setMax(2000);
        posBar.setProgress(Math.round((glView.getClipPos() + 1f) * 1000f));
        posTv.setText("剖切位置：" + posText(glView.getClipPos()) + "（左 = 剖得少）");
        posBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (!fromUser) return;
                float pos = (p - 1000f) / 1000f;
                glView.setClip(true, glView.getClipAxis(), pos,
                        glView.isClipFlip(), glView.isClipCap());
                posTv.setText("剖切位置：" + posText(pos) + "（左 = 剖得少）");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(posBar);

        // ---- 选项 ----
        CheckBox flip = new CheckBox(act);
        flip.setText("反方向（保留另一侧）");
        flip.setChecked(glView.isClipFlip());
        flip.setTextColor(0xFFCFD8DC);
        flip.setTextSize(14f);
        flip.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                glView.setClip(true, glView.getClipAxis(), glView.getClipPos(),
                        on, glView.isClipCap());
            }
        });
        root.addView(flip);

        CheckBox cap = new CheckBox(act);
        cap.setText("显示剖面填充");
        cap.setChecked(glView.isClipCap());
        cap.setTextColor(0xFFCFD8DC);
        cap.setTextSize(14f);
        cap.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                glView.setClip(true, glView.getClipAxis(), glView.getClipPos(),
                        glView.isClipFlip(), on);
            }
        });
        root.addView(cap);

        // ---- 关闭剖面 ----
        Button off = new Button(act);
        off.setText("关闭剖面");
        off.setTextSize(14);
        off.setAllCaps(false);
        LinearLayout.LayoutParams offLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        offLp.topMargin = 16;
        offLp.gravity = Gravity.CENTER_HORIZONTAL;
        off.setLayoutParams(offLp);
        root.addView(off);

        AlertDialog d = new AlertDialog.Builder(act)
                .setTitle("剖面")
                .setView(root)
                .setPositiveButton("完成", null)
                .create();
        off.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                glView.setClip(false, glView.getClipAxis(), glView.getClipPos(),
                        glView.isClipFlip(), glView.isClipCap());
                d.dismiss();
            }
        });
        d.show();
    }

    private static void highlight(Button[] btns, int sel) {
        for (int i = 0; i < btns.length; i++) {
            btns[i].setTextColor(i == sel ? 0xFFFFE082 : 0xFFCFD8DC);
        }
    }

    private static String posText(float p) {
        return String.format(java.util.Locale.US, "%+.0f%%", p * 100f);
    }
}
