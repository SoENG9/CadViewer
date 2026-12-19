package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * 比例尺标定对话框。PDF / 扫描图片是位图，测量值本身只有「页面像素」；
 * 标定之后所有长度、弧长、面积都会换算成实际单位（面积按比例尺平方换算）。
 */
public final class MeasureScaleDialog {

    private MeasureScaleDialog() {}

    public static void show(final Activity act, final Cad2DView view, final Runnable onChanged) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(36, 20, 36, 12);

        TextView head = new TextView(act);
        head.setTextSize(13f);
        head.setTextColor(0xFFB0BEC5);
        head.setText("图片 / PDF 按页面像素测量。用图纸上一段已知长度标定后，"
                + "结果即显示实际尺寸。矢量图纸（有真实单位）也可用于修正单位。");
        head.setPadding(0, 0, 0, 14);
        root.addView(head);

        final TextView cur = new TextView(act);
        cur.setTextSize(14f);
        cur.setTextColor(0xFFFFE082);
        cur.setPadding(0, 0, 0, 12);
        root.addView(cur);

        float[] xy = view.getMeasurePointsFlat();
        final StringBuilder info = new StringBuilder();
        info.append(currentScaleText(view));
        if (xy.length >= 4) {
            double drawn = Math.hypot(xy[2] - xy[0], xy[3] - xy[1]);
            info.append("\n当前图上两点距离：")
                    .append(String.format(Locale.US, "%.2f %s", drawn, view.getBaseUnit()));
        } else {
            info.append("\n尚未取点；「按已知两点标定」需先在图上取 2 点。");
        }
        cur.setText(info.toString());

        final RadioGroup rg = new RadioGroup(act);
        rg.setOrientation(RadioGroup.VERTICAL);
        final RadioButton rbPoints = new RadioButton(act);
        rbPoints.setText("按图上已知长度标定（先在图上取 2 点）");
        rbPoints.setTextSize(13f);
        rbPoints.setId(1);
        final RadioButton rbDirect = new RadioButton(act);
        rbDirect.setText("直接输入比例：1 图纸单位 = X 实际单位");
        rbDirect.setTextSize(13f);
        rbDirect.setId(2);
        rg.addView(rbPoints);
        rg.addView(rbDirect);
        rg.check(xy.length >= 4 ? 1 : 2);
        root.addView(rg);

        final TextView valueLabel = new TextView(act);
        valueLabel.setTextSize(13f);
        valueLabel.setTextColor(0xFFCFD8DC);
        valueLabel.setPadding(0, 14, 0, 4);
        root.addView(valueLabel);

        final EditText valueEt = new EditText(act);
        valueEt.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        valueEt.setTextSize(16f);
        root.addView(valueEt);

        TextView unitLabel = new TextView(act);
        unitLabel.setText("实际单位（如 mm / cm / m / inch）");
        unitLabel.setTextSize(12f);
        unitLabel.setTextColor(0xFF90A4AE);
        unitLabel.setPadding(0, 12, 0, 4);
        root.addView(unitLabel);

        final EditText unitEt = new EditText(act);
        unitEt.setTextSize(16f);
        String u = view.getMeasureScaleUnit();
        unitEt.setText(u == null || u.isEmpty() ? "mm" : u);
        root.addView(unitEt);

        final Runnable updateLabel = new Runnable() {
            @Override public void run() {
                if (rbPoints.isChecked()) {
                    valueLabel.setText("这两点对应的实际长度");
                    valueEt.setHint("例如 100");
                } else {
                    valueLabel.setText("1 图纸单位（图片为 1 px）对应的实际长度");
                    valueEt.setHint("例如 0.2646");
                }
            }
        };
        updateLabel.run();
        rg.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup group, int checkedId) {
                updateLabel.run();
            }
        });

        // 自定义按钮行：校验失败时保持对话框不关闭
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 18, 0, 0);
        final AlertDialog[] holder = new AlertDialog[1];

        Button resetBtn = makeButton(act, "恢复 1:1");
        Button cancelBtn = makeButton(act, "取消");
        Button okBtn = makeButton(act, "确定");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        row.addView(resetBtn, lp);
        row.addView(cancelBtn, lp);
        row.addView(okBtn, lp);
        root.addView(row);

        resetBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                view.setMeasureScale(1.0, "");
                if (onChanged != null) onChanged.run();
                Toast.makeText(act, "已恢复 1:1（按图纸原始单位显示）", Toast.LENGTH_SHORT).show();
                holder[0].dismiss();
            }
        });
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { holder[0].dismiss(); }
        });
        okBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                double input;
                try {
                    input = Double.parseDouble(valueEt.getText().toString().trim());
                } catch (Exception e) {
                    Toast.makeText(act, "请输入有效数值", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!(input > 0) || Double.isNaN(input) || Double.isInfinite(input)) {
                    Toast.makeText(act, "数值必须大于 0", Toast.LENGTH_SHORT).show();
                    return;
                }
                double scale;
                if (rbPoints.isChecked()) {
                    float[] pts = view.getMeasurePointsFlat();
                    if (pts.length < 4) {
                        Toast.makeText(act, "请先在图上取 2 点", Toast.LENGTH_LONG).show();
                        return;
                    }
                    double drawn = Math.hypot(pts[2] - pts[0], pts[3] - pts[1]);
                    if (drawn < 1e-9) {
                        Toast.makeText(act, "两点重合，无法标定", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    scale = input / drawn;
                } else {
                    scale = input;
                }
                String unit = unitEt.getText().toString().trim();
                if (unit.isEmpty()) unit = "mm";
                view.setMeasureScale(scale, unit);
                if (onChanged != null) onChanged.run();
                Toast.makeText(act, String.format(Locale.US,
                        "已标定：1 %s = %.6g %s", view.getBaseUnit(), scale, unit),
                        Toast.LENGTH_LONG).show();
                holder[0].dismiss();
            }
        });

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle("设比例")
                .setView(root)
                .setCancelable(true)
                .create();
        holder[0] = dlg;
        dlg.show();
    }

    private static Button makeButton(Activity act, String text) {
        Button b = new Button(act);
        b.setText(text);
        b.setTextSize(12f);
        b.setAllCaps(false);
        return b;
    }

    static String currentScaleText(Cad2DView view) {
        String u = view.getMeasureScaleUnit();
        if (u == null || u.isEmpty()) {
            return "当前比例：1:1（按图纸原始单位 " + view.getBaseUnit() + " 显示）";
        }
        return String.format(Locale.US, "当前比例：1 %s = %.6g %s",
                view.getBaseUnit(), view.getMeasureScale(), u);
    }
}
