package com.workbuddy.cadviewer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * v1.22.0：zip 压缩包直接打开（纯 Java，可 JVM 单测，无 Android 依赖）。
 *
 * <p>微信 / 邮件传来的整包图纸常是 zip，逐个解压再打开太麻烦。本类流式扫描包内
 * 所有可打开的图纸 / 模型 / 位图页，界面列出后选中条目解到 cache，再按类型进入对应查看页。
 * 不递归嵌套（zip 里的 zip 不再展开），不把整包读进内存。
 */
public final class ZipOpen {

    private ZipOpen() {}

    /** 包内一个可打开的条目。kind：0=2D 图纸，1=3D 模型，2=位图页（pdf / 图片）。 */
    public static final class Entry {
        public final String name;     // 展示名（去目录、消重后的安全名）
        public final String rawName;  // 包内原始路径（解压定位用）
        public final int kind;        // 0=2D / 1=3D / 2=位图页
        public final String ext;      // 小写扩展名
        public final long size;       // 未压缩字节数；未知为 -1

        Entry(String name, String rawName, int kind, String ext, long size) {
            this.name = name;
            this.rawName = rawName;
            this.kind = kind;
            this.ext = ext;
            this.size = size;
        }

        public String kindText() { return kind == 0 ? "2D" : kind == 1 ? "3D" : "页"; }
    }

    /** 该扩展名是否按 zip 处理。 */
    public static boolean isZip(String ext) { return "zip".equalsIgnoreCase(ext); }

    /**
     * 流式扫描包内条目，返回可打开的图纸 / 模型 / 位图页（按包内顺序，消重）。
     * 超过 maxCount 停止（防海量条目撑爆列表）。
     */
    public static ArrayList<Entry> listDrawings(InputStream in, int maxCount) throws IOException {
        ArrayList<Entry> out = new ArrayList<Entry>();
        ArrayList<String> used = new ArrayList<String>();
        ZipInputStream zis = new ZipInputStream(in);
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) { zis.closeEntry(); continue; }
                String raw = e.getName();
                String base = safeName(raw);
                String ext = FileTypes.extOf(base);
                int kind;
                // 位图页（pdf / 图片）优先归为「页」——它们虽也在 EXT_2D 里（可位图测量），
                // 但在 zip 浏览里显示「页」徽标更贴切；进入 DxfActivity 后仍走 loadPageFromStream。
                if (FileTypes.isPage(ext)) kind = 2;
                else if (FileTypes.is2d(ext)) kind = 0;
                else if (FileTypes.is3d(ext)) kind = 1;
                else { zis.closeEntry(); continue; }
                String show = dedupe(base, used);
                used.add(show);
                out.add(new Entry(show, raw, kind, ext, e.getSize()));
                zis.closeEntry();
                if (out.size() >= maxCount) break;
            }
        } finally {
            try { zis.close(); } catch (IOException ignored) { }
        }
        return out;
    }

    /**
     * 把选中条目解到内存，带字节上限防 zip bomb。
     *
     * @param maxBytes 单条解压上限；超出抛 IOException；<=0 表示不限制
     */
    public static byte[] extract(InputStream in, String rawName, long maxBytes) throws IOException {
        ZipInputStream zis = new ZipInputStream(in);
        try {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.getName().equals(rawName)) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536];
                    int n;
                    long total = 0;
                    while ((n = zis.read(buf)) > 0) {
                        total += n;
                        if (maxBytes > 0 && total > maxBytes)
                            throw new IOException("文件解压缩后超过 " + (maxBytes / 1048576) + "MB 上限");
                        bos.write(buf, 0, n);
                    }
                    return bos.toByteArray();
                }
                zis.closeEntry();
            }
            return null;
        } finally {
            try { zis.close(); } catch (IOException ignored) { }
        }
    }

    /** 兼容旧签名的 extract（不限制大小）。 */
    public static byte[] extract(InputStream in, String rawName) throws IOException {
        return extract(in, rawName, 0L);
    }

    /** 去目录、去非法字符；空名兜底。 */
    public static String safeName(String raw) {
        if (raw == null) return "";
        int slash = Math.max(raw.lastIndexOf('/'), raw.lastIndexOf('\\'));
        String base = slash >= 0 ? raw.substring(slash + 1) : raw;
        base = base.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        return base.isEmpty() ? "_" : base;
    }

    /** 同名消重：加 (2) (3)…。 */
    static String dedupe(String base, ArrayList<String> used) {
        if (!used.contains(base)) return base;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        for (int i = 2; ; i++) {
            String cand = stem + " (" + i + ")" + ext;
            if (!used.contains(cand)) return cand;
        }
    }
}
