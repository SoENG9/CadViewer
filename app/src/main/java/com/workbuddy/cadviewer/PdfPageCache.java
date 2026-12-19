package com.workbuddy.cadviewer;

import android.graphics.Bitmap;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PDF 页位图 LRU 缓存（v1.11.0）。
 *
 * <p>原来每次翻页都重新 openPage + render，一页 A4 图约 100~300ms，来回翻页体验很差。
 * 这里保留「当前页 + 相邻页」的渲染结果，翻页直接命中；容量按水位与位图实际占用双重限制，
 * 超限时从最久未访问的页开始回收。
 *
 * <p>注意：正在显示的位图由视图持有，回收时跳过它（否则会把屏幕上的图 recycle 掉）。
 */
final class PdfPageCache {

    private final LinkedHashMap<Integer, Bitmap> map =
            new LinkedHashMap<>(8, 0.75f, true);
    private int cap;
    private long bytes;
    private long maxBytes;

    PdfPageCache(int capPages, long maxBytes) {
        this.cap = Math.max(1, capPages);
        this.maxBytes = Math.max(8L * 1024 * 1024, maxBytes);
    }

    void setLimits(int capPages, long maxBytes) {
        this.cap = Math.max(1, capPages);
        this.maxBytes = Math.max(8L * 1024 * 1024, maxBytes);
    }

    synchronized Bitmap get(int page) {
        Bitmap b = map.get(Integer.valueOf(page));
        if (b != null && b.isRecycled()) {
            map.remove(Integer.valueOf(page));
            return null;
        }
        return b;
    }

    synchronized boolean has(int page) {
        return get(page) != null;
    }

    /** 放入缓存；keep 为当前正在显示的页（不会被回收）。 */
    synchronized void put(int page, Bitmap b, Bitmap keep) {
        if (b == null) return;
        Bitmap old = map.put(Integer.valueOf(page), b);
        if (old != null && old != b) {
            bytes -= old.getByteCount();
            if (old != keep && old != b && !old.isRecycled()) old.recycle();
        }
        bytes += b.getByteCount();
        // v1.26.4：trim 绝不能回收刚放入、即将上屏的这张 b，也不能回收当前显示的 keep。
        // 大幅面图纸位图很大，一放入就可能 bytes>maxBytes 触发 trim；若 keep 传的是
        // 「视图里尚未切换的旧图」，新图 b 就不是 keep，会被当场 recycle → 黑屏 / 崩溃。
        trim(keep, b);
    }

    private void trim(Bitmap keep, Bitmap justPut) {
        Iterator<Map.Entry<Integer, Bitmap>> it = map.entrySet().iterator();
        while (it.hasNext() && (map.size() > cap || bytes > maxBytes)) {
            Map.Entry<Integer, Bitmap> e = it.next();
            Bitmap b = e.getValue();
            // 正在显示的页 + 刚渲染即将上屏的页都保留；宁可多占一张也不回收它们。
            if (b == keep || b == justPut) continue;
            it.remove();
            bytes -= b.getByteCount();
            if (!b.isRecycled()) b.recycle();
            if (map.size() <= 2) break;       // 只剩两张受保护页，别再死循环
        }
    }

    /** 全部清掉（退出页面 / 换 PDF 时），keep 保留（由视图继续持有）。 */
    synchronized void clear(Bitmap keep) {
        for (Map.Entry<Integer, Bitmap> e : map.entrySet()) {
            Bitmap b = e.getValue();
            if (b != keep && !b.isRecycled()) b.recycle();
        }
        map.clear();
        bytes = 0;
    }

    synchronized int size() { return map.size(); }
    synchronized long bytes() { return bytes; }
}
