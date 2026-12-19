package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * v1.9.0：公差判定与双单位显示设置。
 * 2D / 3D 查看页共用一个入口，设置全局持久化（AppPrefs）。
 */
public final class ToleranceDialog {

    private ToleranceDialog() {}

    public interface OnSaved {
        void onSaved(Tolerance t, boolean dualUnits);
    }

    public static void show(final Activity act, Tolerance current, final boolean dualUnits,
                            final OnSaved cb) {
        final Tolerance t = current == null ? Tolerance.create() : current;
        final int d = (int) act.getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(16 * d, 12 * d, 16 * d, 8 * d);

        TextView tip = new TextView(act);
        tip.setText("设定名义尺寸与上下偏差后，测量结果会直接标注「合格 / 超差」；"
                + "超差在结果条与测量记录里标红。尺寸需与当前显示单位一致。");
        tip.setTextSize(12f);
        tip.setTextColor(Ui.TXT_SUB);
        tip.setPadding(0, 0, 0, 10 * d);
        root.addView(tip);

        final CheckBox enable = new CheckBox(act);
        enable.setText("启用公差判定");
        enable.setTextSize(14f);
        enable.setChecked(t.enabled);
        enable.setTextColor(Ui.ACCENT_LT);
        root.addView(enable);

        // 名义值 / 上偏差 / 下偏差
        LinearLayout vals = new LinearLayout(act);
        vals.setOrientation(LinearLayout.HORIZONTAL);
        final EditText nominal = field(act, "名义值", String.format(Locale.US, "%.3f", t.nominal));
        final EditText upper = field(act, "上偏差", String.format(Locale.US, "%+.3f", t.upper));
        final EditText lower = field(act, "下偏差", String.format(Locale.US, "%+.3f", t.lower));
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        fp.setMargins(0, 0, 6 * d, 0);
        vals.addView(nominal, fp);
        vals.addView(upper, fp);
        vals.addView(lower, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(vals);

        // 常用对称公差预设
        TextView presetLabel = new TextView(act);
        presetLabel.setText("对称公差快捷填入");
        presetLabel.setTextSize(12f);
        presetLabel.setTextColor(Ui.TXT_SUB);
        presetLabel.setPadding(0, 8 * d, 0, 4 * d);
        root.addView(presetLabel);
        LinearLayout presets = new LinearLayout(act);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        final double[] ts = {0.01, 0.05, 0.1, 0.2, 0.5, 1.0};
        for (final double tv : ts) {
            Button b = new Button(act);
            b.setText("±" + tv);
            b.setTextSize(11f);
            b.setAllCaps(false);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            Ui.pressable(b, Ui.CARD, Ui.CARD_HI);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    upper.setText(String.format(Locale.US, "%+.3f", tv));
                    lower.setText(String.format(Locale.US, "%+.3f", -tv));
                }
            });
            presets.addView(b, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(presets);

        // 适用范围
        TextView scopeLabel = new TextView(act);
        scopeLabel.setText("适用范围");
        scopeLabel.setTextSize(12f);
        scopeLabel.setTextColor(Ui.TXT_SUB);
        scopeLabel.setPadding(0, 8 * d, 0, 2 * d);
        root.addView(scopeLabel);
        final Spinner scope = new Spinner(act);
        ArrayAdapter<String> ad = new ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, Tolerance.SCOPES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        scope.setAdapter(ad);
        for (int i = 0; i < Tolerance.SCOPES.length; i++) {
            if (Tolerance.SCOPES[i].equals(t.scope)) { scope.setSelection(i); break; }
        }
        root.addView(scope);

        final EditText keyword = field(act, "模式关键字（按测量模式时填，如「孔径」）",
                t.customKeyword);
        keyword.setInputType(InputType.TYPE_CLASS_TEXT);
        root.addView(keyword);

        final CheckBox dual = new CheckBox(act);
        dual.setText("双单位并排（mm ↔ inch，面积 / 体积同步换算）");
        dual.setTextSize(13f);
        dual.setChecked(dualUnits);
        dual.setTextColor(Ui.TXT);
        dual.setPadding(0, 8 * d, 0, 0);
        root.addView(dual);

        new AlertDialog.Builder(act)
                .setTitle("公差判定 / 单位")
                .setView(root)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        try {
                            t.enabled = enable.isChecked();
                            t.nominal = num(nominal, t.nominal);
                            t.upper = num(upper, t.upper);
                            t.lower = num(lower, t.lower);
                            t.scope = Tolerance.SCOPES[scope.getSelectedItemPosition()];
                            t.customKeyword = keyword.getText().toString().trim();
                            t.normalize();
                            if (cb != null) cb.onSaved(t, dual.isChecked());
                            Toast.makeText(act, t.summary(), Toast.LENGTH_SHORT).show();
                        } catch (Exception e) {
                            Toast.makeText(act, "输入无效：" + e.getMessage(),
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static EditText field(Activity act, String hint, String value) {
        EditText e = new EditText(act);
        e.setHint(hint);
        e.setText(value);
        e.setTextSize(13f);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL
                | InputType.TYPE_NUMBER_FLAG_SIGNED);
        return e;
    }

    private static double num(EditText e, double fallback) {
        try { return Double.parseDouble(e.getText().toString().trim()); }
        catch (Exception ignored) { return fallback; }
    }
}
