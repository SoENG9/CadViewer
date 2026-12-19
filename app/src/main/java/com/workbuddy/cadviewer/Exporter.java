package com.workbuddy.cadviewer;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 把当前画面（含测量标注与批注）导出为图片、把测量记录导出为 CSV。 */
public final class Exporter {

    private Exporter() {}

    public static void share(Activity act, Bitmap bmp, String name) {
        if (bmp == null || bmp.isRecycled()) {
            Toast.makeText(act, "画面尚未就绪，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            String title = "CadViewer_" + (name == null ? "snapshot" : name.replaceAll("[\\\\/:*?\"<>|]", "_"));
            String url = MediaStore.Images.Media.insertImage(
                    act.getContentResolver(), bmp, title, "CadViewer 图纸快照（含测量与批注）");
            if (url == null) throw new IllegalStateException("系统图库未返回图片地址");
            Uri uri = Uri.parse(url);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(Intent.createChooser(send, "分享图纸快照"));
        } catch (Exception ex) {
            Toast.makeText(act, "导出失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * v1.13.0：批量导出用——静默存一张 PNG 到系统图库（不弹分享面板）。
     * 供「文件 → 导图」逐框出图；失败返回 false，调用方汇总提示。
     */
    public static boolean savePngToGallery(Activity act, Bitmap bmp, String name) {
        if (bmp == null || bmp.isRecycled()) return false;
        try {
            String title = "CadViewer_" + (name == null ? "image" : name.replaceAll("[\\\\/:*?\"<>|]", "_"));
            String url = MediaStore.Images.Media.insertImage(
                    act.getContentResolver(), bmp, title, "CadViewer 图纸导出");
            return url != null;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * 导出 CSV 测量记录：API 29+ 存入系统「下载/CadViewer」；
     * 旧版本回退到应用外部目录。成功后 Toast 提示路径。
     */
    public static void saveCsv(Activity act, String csv, String name) {
        String base = "CadViewer_测量记录_"
                + (name == null ? "export" : name.replaceAll("[\\\\/:*?\"<>|]", "_"))
                + ".csv";
        writeCsv(act, csv, base);
    }

    /** v1.8.0：统计 / 文字 / 差异表导出，允许自定义文件名。 */
    public static void saveCsvAs(Activity act, String csv, String fileName) {
        String base = (fileName == null ? "CadViewer_导出" : fileName)
                .replaceAll("[\\\\/:*?\"<>|]", "_");
        if (!base.endsWith(".csv")) base += ".csv";
        writeCsv(act, csv, base);
    }

    /**
     * v1.10.0：按屏幕像素矩形裁剪画面（框选局部截图）。
     * 越界自动收敛到图片范围；区域无效返回 null。
     */
    public static Bitmap cropRegion(Bitmap src, int x, int y, int w, int h) {
        if (src == null || src.isRecycled() || w <= 0 || h <= 0) return null;
        int left = Math.max(0, Math.min(x, src.getWidth() - 1));
        int top = Math.max(0, Math.min(y, src.getHeight() - 1));
        int right = Math.min(src.getWidth(), x + w);
        int bottom = Math.min(src.getHeight(), y + h);
        if (right - left < 8 || bottom - top < 8) return null;
        try {
            return Bitmap.createBitmap(src, left, top, right - left, bottom - top);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------- v1.10.0：标注包 .cvproj ----------------




    // ---------------- v1.10.0：系统打印 ----------------

    /**
     * 走 Android 打印框架输出 A4 横向图纸（可打印，也可在系统面板里「另存为 PDF」）。
     * 拿不到打印服务时退回「分享图片」。
     */
    public static void printBitmap(Activity act, Bitmap bmp, String name) {
        if (bmp == null || bmp.isRecycled()) {
            Toast.makeText(act, "画面尚未就绪，稍后再试", Toast.LENGTH_SHORT).show();
            return;
        }
        android.print.PrintManager pm =
                (android.print.PrintManager) act.getSystemService(Activity.PRINT_SERVICE);
        if (pm == null) {
            share(act, bmp, name);
            return;
        }
        String job = "CadViewer_" + (name == null || name.isEmpty() ? "drawing"
                : name.replaceAll("[\\\\/:*?\"<>|]", "_"));
        try {
            android.print.PrintDocumentAdapter adapter = new SheetPrintAdapter(act, bmp, job);
            android.print.PrintAttributes attrs = new android.print.PrintAttributes.Builder()
                    .setMediaSize(android.print.PrintAttributes.MediaSize.ISO_A4
                            .asLandscape())
                    .setMinMargins(android.print.PrintAttributes.Margins.NO_MARGINS)
                    .build();
            pm.print(job, adapter, attrs);
        } catch (Exception e) {
            Toast.makeText(act, "调用打印服务失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 单页位图 -> A4 横向 PDF 的打印适配器：等比缩放居中，四周留 8mm。 */
    private static final class SheetPrintAdapter extends android.print.PrintDocumentAdapter {
        private final Activity act;
        private final Bitmap bmp;
        private final String job;
        private android.graphics.pdf.PdfDocument doc;
        /** 由 onLayout 按系统给的纸张换算成 point（1/72 英寸），默认 A4 横向。 */
        private volatile int pageW = 842, pageH = 595;

        SheetPrintAdapter(Activity act, Bitmap bmp, String job) {
            this.act = act;
            this.bmp = bmp;
            this.job = job;
        }

        @Override public void onLayout(android.print.PrintAttributes old,
                                       android.print.PrintAttributes now,
                                       android.os.CancellationSignal cancel,
                                       android.print.PrintDocumentAdapter.LayoutResultCallback cb,
                                       android.os.Bundle extras) {
            // MediaSize 单位是 1/1000 英寸（mils），换算成 PDF 的 point（1/72 英寸）
            android.print.PrintAttributes.MediaSize media = now.getMediaSize();
            if (media != null && media.getWidthMils() > 0 && media.getHeightMils() > 0) {
                pageW = Math.round(media.getWidthMils() * 72f / 1000f);
                pageH = Math.round(media.getHeightMils() * 72f / 1000f);
            }
            android.print.PrintDocumentInfo info =
                    new android.print.PrintDocumentInfo.Builder(job + ".pdf")
                            .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                            .setPageCount(1)
                            .build();
            cb.onLayoutFinished(info, true);
        }

        @Override public void onWrite(android.print.PageRange[] pages,
                                      android.os.ParcelFileDescriptor out,
                                      android.os.CancellationSignal cancel,
                                      android.print.PrintDocumentAdapter.WriteResultCallback cb) {
            doc = new android.graphics.pdf.PdfDocument();
            try {
                int pw = pageW, ph = pageH;
                android.graphics.pdf.PdfDocument.PageInfo pi =
                        new android.graphics.pdf.PdfDocument.PageInfo.Builder(pw, ph, 1).create();
                android.graphics.pdf.PdfDocument.Page p = doc.startPage(pi);
                android.graphics.Canvas cv = p.getCanvas();
                cv.drawColor(android.graphics.Color.WHITE);
                float margin = 23f;   // 约 8mm
                float availW = pw - margin * 2, availH = ph - margin * 2;
                float k = Math.min(availW / bmp.getWidth(), availH / bmp.getHeight());
                float w = bmp.getWidth() * k, h = bmp.getHeight() * k;
                android.graphics.RectF dst = new android.graphics.RectF(
                        (pw - w) / 2f, (ph - h) / 2f, (pw + w) / 2f, (ph + h) / 2f);
                cv.drawBitmap(bmp, null, dst, new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG));
                // 页脚：文件名 + 日期，便于打印件归档
                android.graphics.Paint txt = new android.graphics.Paint();
                txt.setAntiAlias(true);
                txt.setColor(0xFF666666);
                txt.setTextSize(9f);
                String foot = job + "    " + new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm", java.util.Locale.US)
                        .format(new java.util.Date());
                cv.drawText(foot, margin, ph - 8f, txt);
                doc.finishPage(p);
                doc.writeTo(new java.io.FileOutputStream(out.getFileDescriptor()));
                cb.onWriteFinished(new android.print.PageRange[]{android.print.PageRange.ALL_PAGES});
            } catch (Exception e) {
                cb.onWriteFailed("打印失败：" + e.getMessage());
            } finally {
                try { doc.close(); } catch (Exception ignored) { }
                try { out.close(); } catch (Exception ignored) { }
            }
        }
    }

    /**
     * v1.12.0 批量打印：把已经生成好的多页 PDF 交给系统打印框架。
     * 逐页渲染 + 逐页写入 PDF，内存峰值只有一张位图，几十张图框也不会 OOM。
     */
    public static void printPdfFile(Activity act, java.io.File pdf, String name, int pages) {
        if (pdf == null || !pdf.exists() || pdf.length() == 0) {
            Toast.makeText(act, "打印文件生成失败", Toast.LENGTH_LONG).show();
            return;
        }
        android.print.PrintManager pm =
                (android.print.PrintManager) act.getSystemService(Activity.PRINT_SERVICE);
        if (pm == null) {
            Toast.makeText(act, "系统打印服务不可用", Toast.LENGTH_LONG).show();
            return;
        }
        String job = "CadViewer_" + (name == null || name.isEmpty() ? "drawing"
                : name.replaceAll("[\\\\/:*?\"<>|]", "_"));
        try {
            android.print.PrintDocumentAdapter adapter = new PdfFilePrintAdapter(pdf, job, pages);
            android.print.PrintAttributes attrs = new android.print.PrintAttributes.Builder()
                    .setMediaSize(android.print.PrintAttributes.MediaSize.ISO_A4.asLandscape())
                    .setMinMargins(android.print.PrintAttributes.Margins.NO_MARGINS)
                    .build();
            pm.print(job, adapter, attrs);
        } catch (Exception e) {
            Toast.makeText(act, "调用打印服务失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** 直接把现成 PDF 字节流交给打印框架（页数已知，不再重排）。 */
    private static final class PdfFilePrintAdapter extends android.print.PrintDocumentAdapter {
        private final java.io.File pdf;
        private final String job;
        private final int pages;

        PdfFilePrintAdapter(java.io.File pdf, String job, int pages) {
            this.pdf = pdf;
            this.job = job;
            this.pages = Math.max(1, pages);
        }

        @Override public void onLayout(android.print.PrintAttributes old,
                                       android.print.PrintAttributes now,
                                       android.os.CancellationSignal cancel,
                                       android.print.PrintDocumentAdapter.LayoutResultCallback cb,
                                       android.os.Bundle extras) {
            android.print.PrintDocumentInfo info =
                    new android.print.PrintDocumentInfo.Builder(job + ".pdf")
                            .setContentType(android.print.PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                            .setPageCount(pages)
                            .build();
            cb.onLayoutFinished(info, true);
        }

        @Override public void onWrite(android.print.PageRange[] ranges,
                                      android.os.ParcelFileDescriptor out,
                                      android.os.CancellationSignal cancel,
                                      android.print.PrintDocumentAdapter.WriteResultCallback cb) {
            java.io.InputStream in = null;
            java.io.OutputStream os = null;
            try {
                in = new java.io.FileInputStream(pdf);
                os = new java.io.FileOutputStream(out.getFileDescriptor());
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
                cb.onWriteFinished(new android.print.PageRange[]{android.print.PageRange.ALL_PAGES});
            } catch (Exception e) {
                cb.onWriteFailed("打印失败：" + e.getMessage());
            } finally {
                try { if (in != null) in.close(); } catch (Exception ignored) { }
                try { if (os != null) os.close(); } catch (Exception ignored) { }
                try { out.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static void writeCsv(Activity act, String csv, String base) {
        try {
            byte[] data = csv.getBytes(StandardCharsets.UTF_8);
            byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};   // Excel 兼容
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, base);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/csv");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/CadViewer");
                Uri uri = act.getContentResolver()
                        .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new IllegalStateException("系统未返回下载地址");
                OutputStream os = act.getContentResolver().openOutputStream(uri);
                os.write(bom); os.write(data); os.close();
                Toast.makeText(act, "已导出：下载/CadViewer/" + base, Toast.LENGTH_LONG).show();
            } else {
                File dir = act.getExternalFilesDir(null);
                File f = new File(dir, base);
                FileOutputStream os = new FileOutputStream(f);
                os.write(bom); os.write(data); os.close();
                Toast.makeText(act, "已导出：" + f.getAbsolutePath(), Toast.LENGTH_LONG).show();
            }
        } catch (Exception ex) {
            Toast.makeText(act, "导出失败：" + ex.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
}
