package com.workbuddy.cadviewer;

import android.app.ActivityManager;
import android.content.Context;

/** 设备内存探测（v1.11.0）：把 Runtime / ActivityManager 的读数交给 {@link Perf} 判定水位。 */
final class DeviceMemory {

    private DeviceMemory() {}

    /** 进程可用堆上限。 */
    static long heapMax() {
        return Runtime.getRuntime().maxMemory();
    }

    /** 当前已用堆（已分配 - 空闲）。 */
    static long heapUsed() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    /** 系统剩余物理内存（供 PDF 页缓存这类「大块位图」做参考）。 */
    static long systemAvail(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return 0;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.availMem;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 按网格估算内存判定性能水位。 */
    static int levelForMesh(int posFloats) {
        return Perf.level(heapMax(), heapUsed(), Perf.estimateMeshBytes(posFloats));
    }

    /** 通用水位（PDF / 大位图用，meshBytes 传 0）。 */
    static int level() {
        return Perf.level(heapMax(), heapUsed(), 0);
    }
}
