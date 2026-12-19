package com.workbuddy.cadviewer;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃日志：捕获未处理异常，把「时间 / 版本 / 机型 / 线程 / 堆栈」写到应用私有目录，
 * 下次启动时可在首页查看并一键分享。
 *
 * <p>设计要点：
 * <ul>
 *   <li>只保留最近 {@link #MAX_BYTES} 字节，防止反复崩溃把存储写满；</li>
 *   <li>先落盘再交给系统默认处理器，崩溃行为不变（该弹「已停止」还是弹）；</li>
 *   <li>不申请任何权限，也不上传——文件留在本机，由用户主动分享。</li>
 * </ul>
 */
public final class CrashLog {

    private static final String HEADER = "===== CadViewer 崩溃记录 =====\n";
    private static final long MAX_BYTES = 256 * 1024;
    private static volatile boolean installed = false;

    private CrashLog() {}

    /** 在 Application.onCreate 里调用一次。 */
    public static void install(final Context app) {
        if (installed) return;
        installed = true;
        final Context ctx = app.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try {
                    write(ctx, t, e);
                } catch (Throwable ignored) {
                    // 记录失败不能影响系统默认的崩溃处理
                }
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "crash");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File file(Context c) { return new File(dir(c), "last_crash.txt"); }

    /** 追加一条崩溃记录（同一次启动内多次崩溃会累加，超过上限从头部截断）。 */
    public static void write(Context c, Thread thread, Throwable e) {
        StringBuilder sb = new StringBuilder();
        sb.append(HEADER);
        sb.append("时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date())).append('\n');
        sb.append("版本：").append(versionName(c)).append('\n');
        sb.append("机型：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" · Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ABI：").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?").append('\n');
        sb.append("线程：").append(thread == null ? "?" : thread.getName()).append('\n');
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        sb.append(sw.toString()).append('\n');

        byte[] add = sb.toString().getBytes(Charset.forName("UTF-8"));
        byte[] old = readBytes(c);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try {
            bos.write(old);
            bos.write(add);
        } catch (Exception ignored) { }
        byte[] all = bos.toByteArray();
        int start = 0;
        if (all.length > MAX_BYTES) {
            // 从最新内容开头往前留足预算，避免把最后一条崩溃截掉
            start = all.length - (int) MAX_BYTES;
            if (start > 0 && start < add.length) start = all.length - add.length;
        }
        FileOutputStream os = null;
        try {
            os = new FileOutputStream(file(c), false);
            os.write(all, Math.max(0, start), all.length - Math.max(0, start));
            os.flush();
        } catch (Exception ignored) {
        } finally {
            if (os != null) try { os.close(); } catch (Exception ignored) { }
        }
    }

    private static byte[] readBytes(Context c) {
        File f = file(c);
        if (!f.exists()) return new byte[0];
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
    }

    public static boolean exists(Context c) {
        File f = file(c);
        return f.exists() && f.length() > 0;
    }

    /** 完整日志文本；无记录返回空串。 */
    public static String read(Context c) {
        byte[] b = readBytes(c);
        return b.length == 0 ? "" : new String(b, Charset.forName("UTF-8"));
    }

    /** 首行摘要（首页提示用）。 */
    public static String summary(Context c) {
        String all = read(c);
        if (all.isEmpty()) return "";
        // 取最后一条记录的「时间 + 第一行异常」
        int at = all.lastIndexOf("时间：");
        String tail = at >= 0 ? all.substring(at) : all;
        String[] lines = tail.split("\n");
        String time = "";
        for (String l : lines) {
            if (l.startsWith("时间：")) { time = l.substring(3).trim(); break; }
        }
        String ex = "";
        for (String l : lines) {
            String t = l.trim();
            if (t.contains("Exception") || t.contains("Error")) { ex = t; break; }
        }
        if (ex.length() > 120) ex = ex.substring(0, 120) + "…";
        return (time.isEmpty() ? "" : time + "  ") + ex;
    }

    public static void clear(Context c) {
        File f = file(c);
        if (f.exists()) f.delete();
    }

    /** 打开系统分享，把日志文本发出去。 */
    public static void share(Context c) {
        String txt = read(c);
        if (txt.isEmpty()) {
            android.widget.Toast.makeText(c, "没有崩溃记录", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "CadViewer 崩溃日志");
        i.putExtra(Intent.EXTRA_TEXT, txt);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(Intent.createChooser(i, "分享崩溃日志")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            android.widget.Toast.makeText(c, "无法分享日志：" + e.getMessage(),
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private static String versionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Exception e) {
            return "?";
        }
    }
}
