package com.workbuddy.cadviewer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.ScrollView;
import android.widget.TextView;

/** 专有 CAD 格式的提示弹窗（UI 层，与纯 Java 的 FormatGuide 数据层分离，便于 JVM 回归）。 */
public final class FormatGuideDialog {

    private FormatGuideDialog() {}

    private static void show(Activity a, String title, String body) {
        if (a == null || a.isFinishing()) return;
        TextView tv = new TextView(a);
        tv.setText(body);
        tv.setTextSize(14f);
        tv.setTextColor(0xFFE0E0E0);
        tv.setLineSpacing(5f, 1f);
        int p = (int) (18 * a.getResources().getDisplayMetrics().density);
        tv.setPadding(p, p / 2, p, p / 2);

        ScrollView sv = new ScrollView(a);
        sv.addView(tv);

        new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("知道了", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { d.dismiss(); }
                })
                .show();
    }

    /** 遇到专有格式时的引导。 */
    public static void showForExt(Activity a, String ext) {
        String e = (ext == null || ext.isEmpty()) ? "未知" : ext.toLowerCase();
        FormatGuide.Info i = FormatGuide.find(e);
        String body = (i != null ? i.detail() : FormatGuide.hint(e))
                + "\n\n────────────────────\n\n" + FormatGuide.whyText();
        show(a, "无法直接打开 ." + e, body);
    }

    /** 解析失败时附带导出建议。v1.25.0：PDF/图片等「本已支持」的格式给针对性提示，不再误导用户导出为 PDF。 */
    public static void showFailure(Activity a, String title, String ext, String message) {
        String e = (ext == null) ? "" : ext.toLowerCase();
        String advice;
        if ("pdf".equals(e)) {
            advice = "\n\nPDF 打开说明：本 App 支持标准 PDF 图纸的测量。若打不开，通常是——\n"
                    + "① 文件加密 / 受密码保护（暂不支持，请先在电脑上解除密码）；\n"
                    + "② 文件已损坏或是不标准的生成器导出（请用 Adobe Reader 打开后「另存为」标准 PDF）；\n"
                    + "③ 文件过大导致内存不足（可先拆分页面或降低分辨率）。";
        } else if (FileTypes.isPage(e)) {
            advice = "\n\n图片打开说明：支持 PNG / JPG / BMP / WEBP / GIF 等位图。若打不开，"
                    + "请确认文件未损坏，或转换为 PNG / JPG 后重试。";
        } else if ("dwg".equals(e)) {
            // v1.27.0：DWG 是本 App 支持的格式（设备端 LibreDWG 转换），且新增了
            // 「带私有外壳 DWG」的自动探测剥离。不再走 hint() 的「未识别 / 导出 STEP」矛盾兜底。
            advice = "\n\nDWG 打开说明：本 App 在设备端解析标准 DWG（R13~R2018），"
                    + "并会自动识别、剥离部分软件加在 DWG 外面的私有文件头。若仍打不开，通常是——\n"
                    + "① 图纸被企业加密软件整体加密（数据已非标准 DWG，任何第三方看图 App 都无法解码），"
                    + "需在原电脑 CAD 里另存为 DXF R2000 或 PDF；\n"
                    + "② 文件传输中损坏，请重新发送原文件；\n"
                    + "③ 含暂不支持的代理对象/外部参照，或使用了全新私有格式。\n"
                    + "最稳妥的办法：在 CAD 里另存为 DXF（R2000 格式）或导出 PDF，两者本 App 均完整支持。";
        } else {
            advice = "\n\n" + FormatGuide.hint(e);
        }
        show(a, title, message + advice);
    }

    /** 首页「格式与转换指引」全文。 */
    public static void showFullGuide(Activity a) {
        show(a, "格式兼容与转换指引", FormatGuide.homeText());
    }
}
