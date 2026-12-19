package com.workbuddy.cadviewer;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.util.Arrays;

/**
 * DWG 支持入口：通过 JNI 调用 LibreDWG（GPL 开源库）在设备上把 DWG 转成 DXF，
 * 再用 DxfParser 解析渲染。原生库 libdwg.so 仅编译了 arm64-v8a。
 *
 * v1.27.0：新增「带壳 DWG」自动探测——很多国产 CAD / 协作 / 加密系统会把标准
 * DWG 包一层私有头（如 %TSD-H），真正的数据在文件若干偏移之后。这里扫描文件
 * 内嵌的标准 DWG 签名（AC10xx / MC0.0 / AC1.x / AC2.x），逐个偏移剥离后交给
 * LibreDWG 转换并校验图元，成功即显示。整份流程流式处理，不把文件整份读入堆。
 */
public class DwgParser {

    private static boolean loaded;
    private static String loadError;
    static {
        try {
            System.loadLibrary("dwg");
            loaded = true;
        } catch (Throwable t) {
            loaded = false;
            loadError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    /** 原生方法：DWG -> DXF 文件。返回 0 表示成功。 */
    public static native int nativeToDxf(String srcPath, String dstPath);

    public static boolean available() { return loaded; }

    public static DxfParser.Result parse(Context ctx, InputStream in) throws Exception {
        if (!loaded) {
            throw new Exception("原生库 libdwg.so 加载失败：" + (loadError != null ? loadError : "未知原因")
                    + "；设备 ABI=" + Arrays.toString(Build.SUPPORTED_ABIS));
        }
        File src = null, dst = null;
        try {
            src = File.createTempFile("dwg_", ".dwg", ctx.getCacheDir());
            // 输出路径刻意指向一个「不存在」的文件：dwg2dxf 内部对已存在的输出文件
            // 会走 stat/overwrite/unlink/access 分支，在部分 Android 设备上会因 -y 解析或
            // access() 行为差异累积 IO 错误并返回非 0。指向新文件可直接 fopen("wb") 创建。
            dst = new File(ctx.getCacheDir(), "dwg_out_" + System.nanoTime() + ".dxf");

            // 复制输入到临时文件，同时读取头 16 字节：前 6 字节识别 DWG 版本，
            // 完整 16 字节用于识别 %TSD-Header-###% 企业加密头（流式，16KB 缓冲）
            FileOutputStream out = new FileOutputStream(src);
            byte[] buf = new byte[16384];
            byte[] head = new byte[16];
            int headLen = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (headLen < head.length) {
                    int take = Math.min(head.length - headLen, n);
                    System.arraycopy(buf, 0, head, headLen, take);
                    headLen += take;
                }
                out.write(buf, 0, n);
            }
            out.close();
            in.close();
            final String version = versionName(head, headLen);

            // v1.27.0：扫描文件内嵌的标准 DWG 签名，支持带私有外壳的文件。
            // 标准头（偏移 0）会作为第一候选，因此正常 DWG 行为完全不变。
            int[] offsets = findDwgOffsets(src, head);

            StringBuilder err = new StringBuilder();
            DxfParser.Result r = null;
            if (offsets.length > 0) {
                r = convertOffsets(src, offsets, dst, ctx, err);
            }
            // v1.27.1：明文壳未命中时，尝试压缩壳——协作/云系统下载的图纸常被
            // zlib/gzip 打包后保存（如浩辰 MC 云图下载）。解包后再扫内嵌签名。
            if (r == null) {
                File up = tryUnpackShell(src, ctx);
                if (up != null) {
                    try {
                        byte[] uh = headOf(up);
                        int[] uo = findDwgOffsets(up, uh);
                        if (uo.length > 0) {
                            r = convertOffsets(up, uo, dst, ctx, err);
                        }
                    } finally {
                        up.delete();
                    }
                }
            }
            if (r != null) return r;

            if (offsets.length == 0) {
                // 整份文件都找不到标准签名：可能是真加密 / 全新私有格式，给诚实诊断。
                throw new Exception(diagnose(head, headLen, version));
            }
            throw new Exception("DWG 解析失败（" + version + "，"
                    + (err.length() > 0 ? err.toString().trim() : "多偏移均失败")
                    + "）。已尝试自动剥离外壳与压缩包；若仍失败，多为文件已整体加密"
                    + "或含暂不支持的新对象，建议在 CAD 中另存为 DXF R2000 或 PDF 后重试。");
        } finally {
            if (src != null) src.delete();
            if (dst != null) dst.delete();
        }
    }

    /**
     * 扫描文件内嵌的标准 DWG 签名，返回候选偏移（含 0）。最多 8 个、优先 0。
     * 只扫描前 32MB、64KB 分块 + 跨块 5 字节重叠，避免整文件入堆与漏匹配。
     */
    private static int[] findDwgOffsets(File f, byte[] head) {
        java.util.ArrayList<Integer> list = new java.util.ArrayList<Integer>();
        if (isStandardDwgHead(head, head.length)) list.add(0);
        final long LIMIT = 32L * 1024 * 1024;
        long size = Math.min(f.length(), LIMIT);
        final int CH = 64 * 1024;
        byte[] prev = new byte[5];
        int prevLen = 0;
        long base = 0;
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            byte[] b = new byte[CH + 5];
            while (base < size) {
                int want = (int) Math.min(CH, size - base);
                int got = 0;
                while (got < want) {
                    int rr = fis.read(b, prevLen + got, want - got);
                    if (rr <= 0) break;
                    got += rr;
                }
                if (got <= 0) break;
                int total = prevLen + got;
                for (int i = 0; i + 6 <= total; i++) {
                    long off = base - prevLen + i;
                    if (off >= 0 && isDwgSignature(b, i)) {
                        Integer o = Integer.valueOf((int) off);
                        if (!list.contains(o)) {
                            list.add(o);
                            if (list.size() >= 8) break;
                        }
                    }
                }
                if (list.size() >= 8) break;
                prevLen = Math.min(5, total);
                for (int i = 0; i < prevLen; i++) prev[i] = b[total - prevLen + i];
                for (int i = 0; i < prevLen; i++) b[i] = prev[i];
                base += got;
            }
        } catch (Throwable ignored) {
            // 扫描失败时退回「仅头部」候选（若头部标准，list 已含 0）
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) { }
        }
        int[] r = new int[list.size()];
        for (int i = 0; i < r.length; i++) r[i] = list.get(i).intValue();
        return r;
    }

    /** 判断 b[i..] 是否为已知 DWG 版本签名。 */
    private static boolean isDwgSignature(byte[] b, int i) {
        if (i + 6 > b.length) return false;
        char c0 = (char) (b[i] & 0xFF), c1 = (char) (b[i + 1] & 0xFF);
        char c2 = (char) (b[i + 2] & 0xFF), c3 = (char) (b[i + 3] & 0xFF);
        // AC10xx：AC1002 ~ AC1032
        if (c0 == 'A' && c1 == 'C' && c2 == '1' && c3 == '0') {
            char c4 = (char) (b[i + 4] & 0xFF), c5 = (char) (b[i + 5] & 0xFF);
            return c4 >= '0' && c4 <= '9' && c5 >= '0' && c5 <= '9';
        }
        // 早期版本：AC1.50 / AC2.10 / MC0.0
        if (c0 == 'A' && c1 == 'C' && c2 == '1' && c3 == '.') return true;
        if (c0 == 'A' && c1 == 'C' && c2 == '2' && c3 == '.') return true;
        if (c0 == 'M' && c1 == 'C' && c2 == '0' && c3 == '.' && (char) (b[i + 4] & 0xFF) == '0') return true;
        return false;
    }

    /** 从 src 的 off 偏移截取到文件末尾，写成独立临时 DWG（流式）。 */
    private static File sliceFrom(File src, long off, Context ctx) throws Exception {
        File f = File.createTempFile("dwgslice_", ".dwg", ctx.getCacheDir());
        FileInputStream fis = new FileInputStream(src);
        FileOutputStream fos = new FileOutputStream(f);
        try {
            long skipped = 0;
            while (skipped < off) {
                long s = fis.skip(off - skipped);
                if (s <= 0) {
                    if (fis.read() < 0) break;
                    skipped++;
                } else {
                    skipped += s;
                }
            }
            byte[] b = new byte[16384];
            int n;
            while ((n = fis.read(b)) > 0) fos.write(b, 0, n);
        } finally {
            fos.close();
            fis.close();
        }
        return f;
    }

    /** 对一组候选偏移逐个剥离并转换，首个产出有效图元的 Result 直接返回；err 累积各偏移的失败原因。 */
    private static DxfParser.Result convertOffsets(File src, int[] offsets, File dst, Context ctx,
                                                   StringBuilder err) {
        for (int off : offsets) {
            File input = src;
            File slice = null;
            try {
                if (off > 0) {
                    slice = sliceFrom(src, off, ctx);
                    input = slice;
                }
                if (dst.exists()) dst.delete();
                int rc = nativeToDxf(input.getAbsolutePath(), dst.getAbsolutePath());
                long dxfLen = dst.exists() ? dst.length() : 0L;
                if (dxfLen < 64L) {
                    err.append("偏移 ").append(off).append(" 未生成有效DXF(rc=").append(rc).append(")；");
                    continue;
                }
                FileInputStream fin = new FileInputStream(dst);
                DxfParser.Result r;
                try {
                    r = new DxfParser().parse(fin);
                } finally {
                    fin.close();
                }
                if (r != null && r.hasGeom && !r.entities.isEmpty()) {
                    return r;
                }
                err.append("偏移 ").append(off).append(" 解析后无有效图元；");
            } catch (Throwable t) {
                err.append("偏移 ").append(off).append(" 异常：")
                        .append(t.getMessage() == null ? t.toString() : t.getMessage()).append("；");
            } finally {
                if (slice != null) slice.delete();
            }
        }
        return null;
    }

    /**
     * v1.27.1：尝试从常见壳偏移处解开 zlib / gzip 压缩流。
     * 解包成功（≥4KB）返回解包临时文件，否则 null（含全部失败）。上限 64MB 防压缩炸弹。
     */
    private static File tryUnpackShell(File src, Context ctx) {
        long[] starts = {6L, 8L, 16L, 32L, 64L, 128L, 256L, 512L, 1024L, 2048L};
        final long CAP = 64L * 1024 * 1024;
        for (long p : starts) {
            if (p + 2 >= src.length()) break;
            FileInputStream probe = null;
            try {
                probe = new FileInputStream(src);
                long skipped = 0;
                while (skipped < p) {
                    long s = probe.skip(p - skipped);
                    if (s <= 0) { if (probe.read() < 0) break; skipped++; }
                    else skipped += s;
                }
                byte[] h2 = new byte[2];
                int got = 0;
                while (got < 2) {
                    int rr = probe.read(h2, got, 2 - got);
                    if (rr <= 0) break;
                    got += rr;
                }
                if (got < 2) break;
                boolean gzip = (h2[0] & 0xFF) == 0x1F && (h2[1] & 0xFF) == 0x8B;
                int u16 = ((h2[0] & 0xFF) << 8) | (h2[1] & 0xFF);
                boolean zlib = (h2[0] & 0xFF) == 0x78 && (u16 % 31) == 0;
                if (!gzip && !zlib) continue;

                File out = File.createTempFile("dwgunpack_", ".bin", ctx.getCacheDir());
                InputStream is = new FileInputStream(src);
                skipped = 0;
                while (skipped < p) {
                    long s = is.skip(p - skipped);
                    if (s <= 0) { if (is.read() < 0) break; skipped++; }
                    else skipped += s;
                }
                InputStream dec = gzip
                        ? new java.util.zip.GZIPInputStream(is, 8192)
                        : new java.util.zip.InflaterInputStream(is, new java.util.zip.Inflater(), 8192);
                FileOutputStream fo = new FileOutputStream(out);
                long total = 0;
                try {
                    byte[] b = new byte[16384];
                    int n;
                    while ((n = dec.read(b)) > 0) {
                        fo.write(b, 0, n);
                        total += n;
                        if (total > CAP) break;
                    }
                } finally {
                    fo.close();
                    dec.close();
                }
                if (total >= 4096) return out;
                out.delete();
            } catch (Throwable ignored) {
                // 该偏移解包失败，试下一个
            } finally {
                if (probe != null) try { probe.close(); } catch (Exception ignored) { }
            }
        }
        return null;
    }

    /** 读取文件前 6 字节。 */
    private static byte[] headOf(File f) {
        byte[] h = new byte[6];
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            int got = 0;
            while (got < 6) {
                int rr = fis.read(h, got, 6 - got);
                if (rr <= 0) break;
                got += rr;
            }
        } catch (Throwable ignored) {
        } finally {
            if (fis != null) try { fis.close(); } catch (Exception ignored) { }
        }
        return h;
    }

    /** 整份文件找不到标准签名时的诚实诊断。 */
    private static String diagnose(byte[] h, int len, String version) {
        String sig = headSignature(h, len);
        String real = guessRealFormat(h, len);
        if ("pdf".equals(real)) {
            return "这个文件实际是 PDF（文件头 " + sig + "），只是扩展名写成了 .dwg。\n\n"
                    + "请把它改回 .pdf 后用「打开 2D 图纸」选择，或在「最近打开 / 文件管理器」里直接点它。";
        }
        if ("png".equals(real) || "jpeg".equals(real) || "gif".equals(real)) {
            return "这个文件实际是图片（文件头 " + sig + "），只是扩展名写成了 .dwg。\n\n"
                    + "请把它改回 .png / .jpg 后用「打开 2D 图纸」选择，即可按像素查看与测量。";
        }
        if ("zip".equals(real)) {
            return "这个文件实际是 ZIP 压缩包（文件头 " + sig + "），只是扩展名写成了 .dwg。\n\n"
                    + "请改回 .zip 后用主界面的「打开压缩包」打开，可逐张查看里面的图纸。";
        }
        // v1.28.3：识别 ip-guard / 绿盾（TSD）企业透明加密文件。这类文件头固定为
        // "%TSD-Header-###%"，文件大小被膨胀到 4096 的整数倍，正文为密文。密钥保存在
        // 企业的加密服务器，只有装了加密客户端且被列入白名单的进程（如公司电脑上的 CAD、
        // 看图王）读到的是明文。任何第三方 App（含本 App）在非白名单环境读到的都是密文，
        // 技术上无法在手机端解密——这不是本 App 的缺陷，也不是文件损坏。
        if (isTsdEncrypted(h, len)) {
            return "这是企业透明加密文件（文件头 " + sig + "，ip-guard / 绿盾 / TSD 一类）。\n\n"
                    + "图纸数据在公司电脑上被加密软件保护，密钥在企业加密服务器；只有装了"
                    + "加密客户端、且在白名单内的程序（如公司电脑上的 CAD、看图王）才能读到明文。"
                    + "本 App 未接入该加密系统，在手机上读到的始终是密文，无法解码——"
                    + "这不是文件损坏，也不是本 App 支持不足。\n\n"
                    + "可行办法（需在有加密客户端的公司电脑上操作）：\n"
                    + "① 用 CAD 打开后「另存为 DXF R2000」或「导出 PDF」，再把导出文件发到手机，"
                    + "两者本 App 均完整支持；\n"
                    + "② 或用公司授权的看图王/加密客户端把图纸「解密外发 / 导出为普通 DWG」后再传入本 App。\n"
                    + "直接把公司内网导出的加密 DWG 传到手机，任何未授权看图软件都打不开。（" + version + "）";
        }
        return "文件头是 " + sig + "，且整份文件未找到内嵌的标准 DWG 标识（AC10xx）。\n\n"
                + "本 App 已支持自动剥离常见私有外壳，但仍无法识别此文件，通常是——\n"
                + "① 图纸被企业加密软件整体加密（数据已非标准 DWG，任何第三方看图 App 都无法解码）；\n"
                + "② 扩展名与实际格式不符，或文件在传输中损坏；\n"
                + "③ 使用了全新的私有格式。\n\n"
                + "可落地办法：在原电脑 CAD 里另存为 DXF R2000 或导出 PDF，两者本 App 均完整支持。"
                + "（" + version + "）";
    }

    /**
     * 标准 DWG 文件头以 "AC" 开头（AC1009 R12 ~ AC1032 R2018）或早期 "MC" 系列。
     */
    private static boolean isStandardDwgHead(byte[] h, int len) {
        if (len < 2) return false;
        char c0 = (char) (h[0] & 0xFF);
        char c1 = (char) (h[1] & 0xFF);
        return (c0 == 'A' && c1 == 'C') || (c0 == 'M' && c1 == 'C');
    }

    /** 把文件头若干字节转成可读的十六进制 + ASCII 摘要，便于用户辨认。 */
    private static String headSignature(byte[] h, int len) {
        int n = Math.min(len, 8);
        if (n <= 0) return "(空文件)";
        StringBuilder hex = new StringBuilder();
        StringBuilder txt = new StringBuilder();
        for (int i = 0; i < n; i++) {
            int b = h[i] & 0xFF;
            hex.append(String.format("%02X ", b));
            txt.append(b >= 0x20 && b < 0x7F ? (char) b : '.');
        }
        return txt.toString() + " [" + hex.toString().trim() + "]";
    }

    /** 嗅探前 8 字节，识别被伪装成 .dwg 的其他常见格式。 */
    private static String guessRealFormat(byte[] h, int len) {
        if (len < 4) return null;
        // %PDF-
        if (h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F') return "pdf";
        // PNG: 89 50 4E 47
        if ((h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return "png";
        // JPEG: FF D8 FF
        if ((h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) return "jpeg";
        // GIF87a / GIF89a
        if (len >= 6 && h[0] == 'G' && h[1] == 'I' && h[2] == 'F') return "gif";
        // ZIP: PK
        if (h[0] == 'P' && h[1] == 'K') return "zip";
        return null;
    }

    /**
     * v1.28.3：识别 ip-guard / 绿盾（TSD）企业透明加密文件头 "%TSD-Header-###%"（16 字节）。
     * 这类文件由终端透明加密驱动生成，正文为密文、大小膨胀到 4096 整数倍。
     */
    private static boolean isTsdEncrypted(byte[] h, int len) {
        byte[] magic = "%TSD-Header-###%".getBytes(java.nio.charset.Charset.forName("US-ASCII"));
        if (len < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if (h[i] != magic[i]) return false;
        }
        return true;
    }

    /** DWG 文件头的 6 字节版本标识 -> 可读版本名。 */
    private static String versionName(byte[] h, int len) {
        if (len < 6) return "未知版本";
        String s = new String(h, 0, 6, java.nio.charset.Charset.forName("US-ASCII"));
        String v;
        if (s.equals("AC1012")) v = "R13";
        else if (s.equals("AC1014")) v = "R14";
        else if (s.equals("AC1015")) v = "R2000";
        else if (s.equals("AC1018")) v = "R2004";
        else if (s.equals("AC1021")) v = "R2007";
        else if (s.equals("AC1024")) v = "R2010";
        else if (s.equals("AC1027")) v = "R2013";
        else if (s.equals("AC1032")) v = "R2018";
        else v = "标识 " + s;
        return v + " / " + s;
    }
}
