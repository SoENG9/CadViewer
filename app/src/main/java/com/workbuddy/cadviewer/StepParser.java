package com.workbuddy.cadviewer;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;

/**
 * STEP (STP) / IGES 支持入口：通过 JNI 调用 Open CASCADE (OCCT 7.8.1, LGPL 开源)
 * 在设备上把 B-Rep 实体三角化，返回顶点+法线数组供 OpenGL 渲染。
 * 原生库 libstep.so 仅编译了 arm64-v8a，且已静态链接 C++ 运行时，无外部依赖。
 */
public class StepParser {

    private static boolean loaded;
    private static String loadError;
    static {
        try {
            System.loadLibrary("step");
            loaded = true;
        } catch (Throwable t) {
            loaded = false;
            loadError = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    /** 原生方法：STEP/IGES -> float[]，每顶点 6 个 float（x,y,z,nx,ny,nz）。失败返回 null。 */
    public static native float[] nativeToMesh(String path, String ext);

    /**
     * v1.9.0：XCAF 彩色路径，每顶点 9 个 float（x,y,z,nx,ny,nz,r,g,b）。
     * 无颜色的面输出白色 (1,1,1)；CAF 读取失败返回 null，Java 侧回退到 nativeToMesh。
     */
    public static native float[] nativeToMeshColored(String path, String ext);

    public static boolean available() { return loaded; }

    public static MeshParser.Mesh parse(Context ctx, InputStream in, String ext) throws Exception {
        if (!loaded) {
            // 输出真实的 dlopen 错误，不再笼统归为“CPU 架构不支持”
            throw new Exception("原生库 libstep.so 加载失败：" + (loadError != null ? loadError : "未知原因")
                    + "；设备 ABI=" + Arrays.toString(Build.SUPPORTED_ABIS));
        }
        File src = null;
        try {
            src = File.createTempFile("step_", "." + ext, ctx.getCacheDir());
            FileOutputStream out = new FileOutputStream(src);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();

            // v1.9.0：优先走 XCAF 彩色路径（stride=9）；设备上是旧版 .so 或 CAF 读取失败时
            // 自动回退到原 stride=6 路径，保证 STEP/IGES 始终能显示几何。
            float[] data = null;
            boolean colored = false;
            try {
                data = nativeToMeshColored(src.getAbsolutePath(), ext);
                colored = data != null && data.length >= 27 && data.length % 9 == 0;
            } catch (UnsatisfiedLinkError ignored) {
                // 旧版 libstep.so 没有彩色方法
            }
            if (!colored) {
                data = nativeToMesh(src.getAbsolutePath(), ext);
            }
            final int stride = colored ? 9 : 6;
            if (data == null || data.length < stride * 3 || data.length % stride != 0) {
                throw new Exception("STEP/IGES 解析失败（未找到可显示的实体，文件可能损坏或不包含 3D 实体）");
            }

            int vtx = data.length / stride;
            float[] pos = new float[vtx * 3];
            float[] nor = new float[vtx * 3];
            float[] col = colored ? new float[vtx * 3] : null;
            boolean anyColor = false;
            for (int i = 0; i < vtx; i++) {
                int o = i * stride;
                pos[i * 3] = data[o];
                pos[i * 3 + 1] = data[o + 1];
                pos[i * 3 + 2] = data[o + 2];
                nor[i * 3] = data[o + 3];
                nor[i * 3 + 1] = data[o + 4];
                nor[i * 3 + 2] = data[o + 5];
                if (colored) {
                    float r = data[o + 6], g = data[o + 7], b = data[o + 8];
                    col[i * 3] = r; col[i * 3 + 1] = g; col[i * 3 + 2] = b;
                    // 全白说明该文件没有可用样式色，回退统一灰白（与 v1.7.0 行为一致）
                    if (r < 0.999f || g < 0.999f || b < 0.999f) anyColor = true;
                }
            }
            MeshParser.Mesh m = new MeshParser.Mesh();
            m.positions = pos;
            m.normals = nor;
            m.colors = anyColor ? col : null;
            m.zUp = true; // STEP/IGES 与 STL 一样为 Z 轴向上
            for (int i = 0; i < pos.length; i += 3) {
                float x = pos[i], y = pos[i + 1], z = pos[i + 2];
                if (x < m.minX) m.minX = x;
                if (y < m.minY) m.minY = y;
                if (z < m.minZ) m.minZ = z;
                if (x > m.maxX) m.maxX = x;
                if (y > m.maxY) m.maxY = y;
                if (z > m.maxZ) m.maxZ = z;
            }
            return m;
        } finally {
            if (src != null) src.delete();
        }
    }
}
