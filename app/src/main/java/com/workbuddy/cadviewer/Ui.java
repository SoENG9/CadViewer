package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 统一的深色工程主题视觉（v1.6.6 建立圆角卡片，v1.6.9 升级为集中色板）。
 *
 * <p>所有界面配色集中在 Ui 色板：深蓝黑底 → 卡片 → 琥珀强调，
 * 按压反馈统一为「变色 + 轻微缩放」，列表项统一为「类型徽章 + 文件名」卡片。
 * 全部纯代码实现，无资源依赖。
 */
public final class Ui {
    private Ui() { }

    // ================= 统一色板（v1.6.9） =================
    /** 窗口底色：近黑蓝。 */
    public static final int BG        = 0xFF0E1116;
    /** 卡片底色（一级表面）。 */
    public static final int CARD      = 0xFF1A2129;
    /** 卡片按压态。 */
    public static final int CARD_HI   = 0xFF232D38;
    /** 卡片描边（不透明，避免与深浅不一的底色混色发灰）。 */
    public static final int STROKE    = 0xFF2A333D;
    /** 主文本。 */
    public static final int TXT       = 0xFFE6EDF3;
    /** 次级文本 / 提示。 */
    public static final int TXT_SUB   = 0xFF9FB0BC;
    /** 琥珀强调（页签指示条 / 选中态）。 */
    public static final int ACCENT    = 0xFFFFB300;
    /** 琥珀浅（结果数值文字）。 */
    public static final int ACCENT_LT = 0xFFFFE082;
    /** 琥珀深（主按钮底）。 */
    public static final int ACCENT_DK = 0xFF6B4A00;
    /** 徽章 2D 用蓝青。 */
    public static final int BLUE      = 0xFF4FC3F7;
    /** 徽章 3D 用绿。 */
    public static final int GREEN     = 0xFF66BB6A;
    /** 信息条 / 页签栏半透明底。 */
    public static final int BAR_BG    = 0xF20E1116;

    public static int dp(Context c, float v) {
        return (int) (c.getResources().getDisplayMetrics().density * v + 0.5f);
    }

    /**
     * 圆角背景。strokeColor 传 0 表示不描边。
     * 注意：同一 Drawable 实例不要在多个 View 间共享（按压变色会互相影响）。
     */
    public static GradientDrawable round(Context c, int fill, float radiusDp,
                                         int strokeColor, float strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (strokeColor != 0) {
            g.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        }
        return g;
    }

    /**
     * 统一按压反馈：背景变色 + 轻微缩放（0.97）。
     * 任何自带圆角背景的容器 / 按钮都可以套用。
     */
    public static void pressable(final View v, final int fillNormal, final int fillPressed) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View vv, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        GradientDrawable g = (GradientDrawable) v.getBackground();
                        if (g != null) g.setColor(fillPressed);
                        v.animate().scaleX(0.97f).scaleY(0.97f)
                                .setDuration(70).start();
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        GradientDrawable g2 = (GradientDrawable) v.getBackground();
                        if (g2 != null) g2.setColor(fillNormal);
                        v.animate().scaleX(1f).scaleY(1f)
                                .setDuration(120).start();
                        break;
                }
                return false;   // 不消费，onClick 照常触发
            }
        });
    }

    /** 圆角卡片按钮：统一下沉按压变色反馈；active 态由调用方传入填充色与文字色。 */
    public static void cardButton(final Button b, Context c,
                                  final int fillNormal, final int fillPressed,
                                  int textColor, float radiusDp, int strokeColor) {
        b.setTextColor(textColor);
        b.setAllCaps(false);
        b.setSingleLine(false);
        b.setStateListAnimator(null);   // 去掉默认投影，保持平面卡片
        b.setBackground(round(c, fillNormal, radiusDp, strokeColor, 1f));
        int p = dp(c, 8);
        b.setPadding(p, p, p, p);
        pressable(b, fillNormal, fillPressed);
    }

    /**
     * 徽章列表项（v1.6.9）：左侧小胶囊类型徽章（2D/3D）+ 右侧文件名，
     * 整体为一张可按压的圆角卡片。徽章底色用低透明度同色系。
     */
    public static LinearLayout listItem(Context c, String badge, int badgeColor,
                                        String text, boolean enabled) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round(c, CARD, 10, STROKE, 1));
        int pad = dp(c, 11);
        row.setPadding(dp(c, 8), pad - dp(c, 3), pad, pad - dp(c, 3));

        TextView bv = new TextView(c);
        bv.setText(badge);
        bv.setTextSize(11);
        bv.setTypeface(Typeface.DEFAULT_BOLD);
        bv.setTextColor(badgeColor);
        bv.setIncludeFontPadding(false);
        bv.setGravity(Gravity.CENTER);
        bv.setPadding(dp(c, 7), dp(c, 4), dp(c, 7), dp(c, 4));
        bv.setBackground(round(c, (badgeColor & 0x00FFFFFF) | 0x22000000, 7, 0, 0));
        row.addView(bv);

        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(enabled ? TXT : TXT_SUB);
        tv.setPadding(dp(c, 10), 0, 0, 0);
        row.addView(tv, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        pressable(row, CARD, CARD_HI);
        return row;
    }
}
