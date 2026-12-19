package com.workbuddy.cadviewer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;

import java.util.List;

/**
 * 两级工具菜单（v1.3.0）。
 *
 * <p>一级：屏幕下方横向页签（浏览 / 测量 / 标注 / 视图 / 文件 / …），点击切换当前任务；
 * 二级：当前页签对应的具体命令，按数量对半分配到左右两条竖栏——左栏放「选择类」，
 * 右栏放「操作类」，中间视口完全留空，不再用底部整块面板遮挡图纸。
 *
 * <p>按钮统一两字标签（窄栏 48dp 内可完整显示），选中项琥珀色高亮。
 */
public class SideMenu {

    /** 一级页签切换回调。 */
    public interface TabListener {
        void onTab(int index);
    }

    /** 二级命令：短标签 + 动作 + 选中态（可空）。 */
    public static class Item {
        public final String label;
        public final Runnable action;
        public boolean active;

        public Item(String label, Runnable action) {
            this.label = label;
            this.action = action;
        }

        public Item active(boolean on) {
            this.active = on;
            return this;
        }
    }

    private static final int TXT = 0xFFAEBBC6;
    private static final int TXT_ON = 0xFFFFD98A;
    private static final int ACCENT = 0xFFFFC233;
    // v1.18.0：干净整洁——去描边纯色块，选中态单一琥珀底强调
    private static final int CARD = Ui.CARD;
    private static final int CARD_ON = 0xFF4A3A12;
    private static final int CARD_PR = Ui.CARD_HI;
    private static final int BG_TAB = Ui.BAR_BG;

    private final Context ctx;
    private final LinearLayout leftBar, rightBar, tabBar, tabRow, tabIndicators;
    private final java.util.ArrayList<Button> tabButtons = new java.util.ArrayList<>();
    private final java.util.ArrayList<View> tabMarks = new java.util.ArrayList<>();
    private final int barW;
    private final int btnH;
    private TabListener listener;
    private int selected = -1;

    public SideMenu(Context c) {
        ctx = c;
        float d = c.getResources().getDisplayMetrics().density;
        // v1.17.0 人体工学：栏宽 50→56dp、按钮 44→48dp（Material 拇指最小触控目标）
        barW = (int) (d * 56);
        btnH = (int) (d * 48);

        leftBar = column();
        rightBar = column();

        // 一级页签固定在窗口顶部：页签行 + 选中指示条，下方即视口
        tabBar = new LinearLayout(c);
        tabBar.setOrientation(LinearLayout.VERTICAL);
        tabBar.setBackgroundColor(BG_TAB);
        tabRow = new LinearLayout(c);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setBackgroundColor(BG_TAB);
        tabRow.setPadding((int) (d * 2), 0, (int) (d * 2), 0);
        // v1.17.0：页签高度 46→50dp
        tabBar.addView(tabRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (d * 50)));
        // 选中页签的琥珀色指示条（v1.6.6：此前只有文字变色，选中态不明显；
        // v1.6.9：加圆角成胶囊，视觉更柔和）
        tabIndicators = new LinearLayout(c);
        tabIndicators.setOrientation(LinearLayout.HORIZONTAL);
        // v1.18.0：指示条更薄、贴紧页签底部，去掉多余留白
        tabBar.addView(tabIndicators, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (d * 3)));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding((int) (ctx.getResources().getDisplayMetrics().density * 5), 0,
                (int) (ctx.getResources().getDisplayMetrics().density * 5), 0);
        // 顶对齐：竖屏时按钮组贴着提示词下方，而不是悬在屏幕中部
        l.setGravity(Gravity.TOP);
        return l;
    }

    public LinearLayout getLeftBar() { return leftBar; }
    public LinearLayout getRightBar() { return rightBar; }
    public LinearLayout getTabBar() { return tabBar; }
    /** 单侧竖栏宽度（px），放大镜需要避让。 */
    public int getBarWidth() { return barW; }

    public void setTabListener(TabListener l) { listener = l; }

    /** 建立一级页签。 */
    public void setTabs(String[] labels) {
        tabRow.removeAllViews();
        tabIndicators.removeAllViews();
        tabButtons.clear();
        tabMarks.clear();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            Button b = new Button(ctx);
            b.setText(labels[i]);
            b.setTextSize(14);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setMinHeight(0);
            b.setMinimumHeight(0);
            b.setStateListAnimator(null);
            b.setPadding(0, 0, 0, 0);
            b.setTextColor(TXT);
            b.setBackgroundColor(Color.TRANSPARENT);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { selectTab(idx, true); }
            });
            tabRow.addView(b, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            tabButtons.add(b);
            View mark = new View(ctx);
            // v1.6.9：指示条用圆角胶囊背景（初始透明），选中时填琥珀色
            GradientDrawable mg = new GradientDrawable();
            mg.setColor(Color.TRANSPARENT);
            mg.setCornerRadius(ctx.getResources().getDisplayMetrics().density * 2);
            mark.setBackground(mg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            // v1.18.0：胶囊指示条收窄留白，更精致
            lp.setMargins((int) (ctx.getResources().getDisplayMetrics().density * 16), 0,
                    (int) (ctx.getResources().getDisplayMetrics().density * 16), 0);
            tabIndicators.addView(mark, lp);
            tabMarks.add(mark);
        }
    }

    /** 选中一级页签；notify=true 时回调宿主重建二级菜单。 */
    public void selectTab(int idx, boolean notify) {
        if (idx < 0 || idx >= tabButtons.size()) return;
        selected = idx;
        for (int i = 0; i < tabButtons.size(); i++) {
            boolean on = i == idx;
            Button b = tabButtons.get(i);
            b.setTextColor(on ? TXT_ON : TXT);
            b.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
            ((android.graphics.drawable.GradientDrawable) tabMarks.get(i).getBackground())
                    .setColor(on ? ACCENT : Color.TRANSPARENT);
        }
        if (notify && listener != null) listener.onTab(idx);
    }

    public int getSelected() { return selected; }

    /** 重建二级菜单：按数量对半分配到左右竖栏。 */
    public void setItems(List<Item> items) {
        setItems(items, (items.size() + 1) / 2);
    }

    /** 重建二级菜单：显式指定左栏条数（其余进右栏），用于按语义分组。 */
    public void setItems(List<Item> items, int leftCount) {
        leftBar.removeAllViews();
        rightBar.removeAllViews();
        int n = items.size();
        if (leftCount < 0) leftCount = 0;
        if (leftCount > n) leftCount = n;
        // v1.17.0：按钮间距 4→6dp，减少误触
        int gap = (int) (ctx.getResources().getDisplayMetrics().density * 6);
        for (int i = 0; i < n; i++) {
            Item it = items.get(i);
            Button b = sideButton(it.label, it.active);
            if (it.action != null) {
                final Runnable act = it.action;
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { act.run(); }
                });
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, btnH);
            lp.topMargin = gap;
            LinearLayout target = i < leftCount ? leftBar : rightBar;
            target.addView(b, lp);
        }
    }

    private Button sideButton(String label, boolean active) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setIncludeFontPadding(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        // v1.18.0 干净整洁：常驻无描边纯色块，去掉琥珀描边噪音；
        // 选中态用琥珀底 + 亮字 + 加粗单一强调，圆角加大更柔和
        Ui.cardButton(b, ctx, active ? CARD_ON : CARD, CARD_PR,
                active ? TXT_ON : TXT, 12, 0);
        b.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        return b;
    }

    /** 全屏沉浸时整组隐藏（一级 + 二级）。 */
    public void setBarsVisible(boolean on) {
        int v = on ? View.VISIBLE : View.GONE;
        leftBar.setVisibility(v);
        rightBar.setVisibility(v);
        tabBar.setVisibility(v);
    }
}
