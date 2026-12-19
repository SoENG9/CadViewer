package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.HashMap;

/**
 * 2D 图元空间分块索引（v1.11.0）。
 *
 * <p>超大 DXF / SVG 动辄十几万图元，每帧全量遍历 + 逐条投影会让平移缩放明显掉帧。
 * 这里按图元包围盒把下标登记到均匀网格，绘制时只取「与屏幕视口相交的块」；
 * 跨越大量格子的长图元（图框、总装轮廓、跨图中心线）单独放进 huge 列表，始终参与绘制，
 * 保证不会因为分块而漏画。
 *
 * <p>纯 Java（不依赖 Android API），可在桌面 JVM 上回归与做基准。
 */
public final class EntityGrid {

    /** 每轴格数（28×28 ≈ 784 块）；格子太小会让普通图元跨几十格、全被塞进 huge。 */
    private static final int GRID_DIV = 28;
    /** 跨格数超过该值的图元进 huge 列表（图框、跨图中心线等少数长图元）。 */
    private static final int MAX_SPAN_CELLS = 36;

    /** 图元包围盒来源；index 为图元下标，返回 {minX,minY,maxX,maxY}，无几何返回 null。 */
    public interface Bounds {
        float[] of(int index);
    }

    private final int count;
    private final float minX, minY, cellSize;
    private final HashMap<Long, int[]> cells;
    private final int[] huge;
    /** 查询去重时间戳（按图元下标）。 */
    private final int[] stamp;
    private int stampGen = 1;
    /** 最近一次 query 的结果（复用数组，避免每帧分配）。 */
    private int[] outBuf = new int[256];
    private int outCount = 0;

    private EntityGrid(int count, float minX, float minY, float cellSize,
                       HashMap<Long, int[]> cells, int[] huge) {
        this.count = count;
        this.minX = minX;
        this.minY = minY;
        this.cellSize = Math.max(cellSize, 1e-6f);
        this.cells = cells;
        this.huge = huge;
        this.stamp = new int[Math.max(1, count)];
    }

    /**
     * 构建分块索引。
     *
     * @param count    图元总数
     * @param src      包围盒来源
     * @param minX/minY 网格原点（一般取图纸 fit 包围盒左上角）
     * @param spanX/spanY 图纸在 X/Y 方向的跨度
     */
    public static EntityGrid build(int count, Bounds src,
                                   float minX, float minY, float spanX, float spanY) {
        if (count <= 0 || src == null) return null;
        return buildInternal(count, minX, minY, spanX, spanY, src, null);
    }

    /**
     * 扁平包围盒数组重载：bbox4 长度 = count*4，元素依次为 minX/minY/maxX/maxY；
     * 含 NaN 表示该图元无几何（文字实体以外的空图元），构建时跳过。
     * 相比逐个回调，省掉 count 个小数组分配，几十万图元时更省内存与 GC。
     */
    public static EntityGrid build(int count, float[] bbox4,
                                   float minX, float minY, float spanX, float spanY) {
        if (count <= 0 || bbox4 == null || bbox4.length < count * 4) return null;
        return buildInternal(count, minX, minY, spanX, spanY, null, bbox4);
    }

    private static EntityGrid buildInternal(int count, float minX, float minY,
                                            float spanX, float spanY, Bounds src) {
        return buildInternal(count, minX, minY, spanX, spanY, src, null);
    }

    private static EntityGrid buildInternal(int count, float minX, float minY,
                                            float spanX, float spanY,
                                            Bounds src, float[] bbox4) {
        float span = Math.max(Math.max(spanX, spanY), 1e-6f);
        float cs = span / GRID_DIV;
        if (!Float.isFinite(cs) || cs <= 0) cs = 1f;
        HashMap<Long, ArrayList<Integer>> tmp = new HashMap<>();
        ArrayList<Integer> huge = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            float bx0, by0, bx1, by1;
            if (bbox4 != null) {
                int o = i * 4;
                bx0 = bbox4[o]; by0 = bbox4[o + 1]; bx1 = bbox4[o + 2]; by1 = bbox4[o + 3];
                if (Float.isNaN(bx0) || Float.isNaN(by0) || Float.isNaN(bx1) || Float.isNaN(by1))
                    continue;
            } else {
                float[] b = src.of(i);
                if (b == null) continue;
                bx0 = b[0]; by0 = b[1]; bx1 = b[2]; by1 = b[3];
            }
            int x0 = cellOf(bx0, minX, cs), x1 = cellOf(bx1, minX, cs);
            int y0 = cellOf(by0, minY, cs), y1 = cellOf(by1, minY, cs);
            long spanCells = (long) (x1 - x0 + 1) * (y1 - y0 + 1);
            if (spanCells > MAX_SPAN_CELLS) {
                huge.add(Integer.valueOf(i));
                continue;
            }
            for (int cx = x0; cx <= x1; cx++) {
                for (int cy = y0; cy <= y1; cy++) {
                    long key = packKey(cx, cy);
                    ArrayList<Integer> l = tmp.get(Long.valueOf(key));
                    if (l == null) { l = new ArrayList<>(); tmp.put(Long.valueOf(key), l); }
                    l.add(Integer.valueOf(i));
                }
            }
        }
        HashMap<Long, int[]> cells = new HashMap<>(tmp.size() * 2);
        for (java.util.Map.Entry<Long, ArrayList<Integer>> e : tmp.entrySet()) {
            ArrayList<Integer> l = e.getValue();
            int[] a = new int[l.size()];
            for (int i = 0; i < a.length; i++) a[i] = l.get(i).intValue();
            cells.put(e.getKey(), a);
        }
        int[] hg = new int[huge.size()];
        for (int i = 0; i < hg.length; i++) hg[i] = huge.get(i).intValue();
        return new EntityGrid(count, minX, minY, cs, cells, hg);
    }

    /**
     * 取与矩形相交的图元下标。
     * 返回值是内部复用数组，只保证前 {@link #lastCount()} 个有效；下次查询会覆盖。
     */
    public int[] query(float x0, float y0, float x1, float y1) {
        outCount = 0;
        if (count <= 0) return outBuf;
        if (x1 < x0) { float t = x0; x0 = x1; x1 = t; }
        if (y1 < y0) { float t = y0; y0 = y1; y1 = t; }
        int cx0 = cellOf(x0, minX, cellSize), cx1 = cellOf(x1, minX, cellSize);
        int cy0 = cellOf(y0, minY, cellSize), cy1 = cellOf(y1, minY, cellSize);
        // 缩得极小时视口覆盖全图，直接返回全部下标（比遍历几万个格子更快）
        long cellsToVisit = (long) (cx1 - cx0 + 1) * (cy1 - cy0 + 1);
        if (cellsToVisit > 8192) {
            ensure(count);
            for (int i = 0; i < count; i++) outBuf[outCount++] = i;
            return outBuf;
        }
        int gen = ++stampGen;
        for (int cx = cx0; cx <= cx1; cx++) {
            for (int cy = cy0; cy <= cy1; cy++) {
                int[] a = cells.get(Long.valueOf(packKey(cx, cy)));
                if (a == null) continue;
                for (int k = 0; k < a.length; k++) {
                    int id = a[k];
                    if (stamp[id] == gen) continue;
                    stamp[id] = gen;
                    add(id);
                }
            }
        }
        for (int k = 0; k < huge.length; k++) add(huge[k]);
        // 保持图元原始先后顺序：DXF 的填充面 / 后画实体依赖绘制顺序叠压
        if (outCount > 1) java.util.Arrays.sort(outBuf, 0, outCount);
        return outBuf;
    }

    private void add(int id) {
        ensure(outCount + 1);
        outBuf[outCount++] = id;
    }

    private void ensure(int n) {
        if (outBuf.length >= n) return;
        int cap = outBuf.length;
        while (cap < n) cap *= 2;
        int[] nb = new int[cap];
        System.arraycopy(outBuf, 0, nb, 0, outCount);
        outBuf = nb;
    }

    /** 上次 query 的有效长度。 */
    public int lastCount() { return outCount; }

    public int cellCount() { return cells.size(); }
    public int hugeCount() { return huge.length; }
    public int total() { return count; }

    private static int cellOf(float v, float origin, float size) {
        double d = Math.floor((v - origin) / (double) size);
        if (d > 1e6) d = 1e6;
        if (d < -1e6) d = -1e6;
        return (int) d;
    }

    private static long packKey(int cx, int cy) {
        return ((long) (cx & 0xFFFFFFFFL) << 32) | (cy & 0xFFFFFFFFL);
    }
}
