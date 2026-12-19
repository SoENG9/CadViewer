package com.workbuddy.cadviewer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;

/**
 * 智能拾取核心：把候选特征投影到屏幕，结合屏幕距离、优先级、深度容差与可见性选出最佳特征。
 *
 * 流程（每次长按拖动/松手调用一次，目标 < 100ms）：
 *  1. 指尖射线（2D 用仿射逆变换，3D 用逆 MVP 反投影 + invModel 转到局部系）；
 *  2. 用 PickIndex 的空间分块查询射线命中点附近的候选，避免全表扫描；
 *     射线擦过顶点/边导致求交失败时自动扰动重试，仍无候选则退化为全量分块查询，保证不漏吸；
 *  3. 逐个投影到屏幕，按吸附阈值粗筛；
 *  4. 可见性剔除：
 *     - 3D：以相机局部位置为起点向候选投射射线，PickBVH 求最近交点。若存在明显更近的面，
 *           说明候选在背面或模型内部，剔除；带外法线的面中心/圆心再做背面判断。
 *     - 2D：候选落在填充面内部（且不在边界上）视为被覆盖的内部特征，剔除。
 *  5. 评分 = 归一化屏幕距离 + 类型优先级权重 + 轻微深度项，取最小者。
 *
 * 纯 Java，无 Android 依赖，可在桌面 JVM 上做回归与性能基准。
 */
public final class PickEngine {

    private PickEngine() {}

    /** 透视视场角 45°，2*tan(fov/2) ≈ 0.8284，用于把屏幕像素换算成世界尺度。 */
    private static final float FOV_FACTOR = 0.8284f;

    /** 同分排序器：分数小的在前；分数相同按类型优先级权重、再按屏幕距离。 */
    private static final Comparator<PickFeature> BY_SCORE = new Comparator<PickFeature>() {
        @Override public int compare(PickFeature a, PickFeature b) {
            int c = Float.compare(a.score, b.score);
            if (c != 0) return c;
            c = Float.compare(PickFeature.PRIORITY_WEIGHT[a.type],
                    PickFeature.PRIORITY_WEIGHT[b.type]);
            if (c != 0) return c;
            return Float.compare(a.screenDist, b.screenDist);
        }
    };

    // ================================================================
    // 2D
    // ================================================================
    /**
     * @param sx, sy   指尖屏幕坐标
     * @param affine   Android Matrix.getValues() 的前 6 项，真实顺序为
     *                 [MSCALE_X, MSKEW_X, MTRANS_X, MSKEW_Y, MSCALE_Y, MTRANS_Y]，
     *                 即 x' = m0*x + m1*y + m2, y' = m3*x + m4*y + m5。
     *                 注意不是 [scaleX, skewY, skewX, scaleY, tx, ty]（那是 java.awt
     *                 AffineTransform.getMatrix() 的顺序）；用错会让 det 恒为 0、反投影失效。
     */
    public static PickFeature.Result pick2D(float sx, float sy, float[] affine,
                                            PickIndex index, PickConfig cfg) {
        long t0 = System.nanoTime();
        PickFeature.Result res = new PickFeature.Result();
        if (affine == null || affine.length < 6) {
            res.costNanos = System.nanoTime() - t0;
            return res;
        }
        // 内部沿用 x'=a*x+c*y+e, y'=b*x+d*y+f 的符号，按 Android 真实顺序取值
        float a = affine[0], c = affine[1], e = affine[2];
        float b = affine[3], d = affine[4], f = affine[5];
        float det = a * d - b * c;
        float scale = Math.max(Math.abs(a), Math.abs(d));

        // 屏幕 -> 图纸（仿射逆变换）。与特征索引解耦：索引尚未构建、或图纸无特征时，
        // 仍能得到回退点，保证「测量尺寸」始终可用（轻点取点也复用这条路径）。
        float[] fallback = null;
        if (Math.abs(det) > 1e-12f) {
            float px = sx - e, py = sy - f;
            fallback = new float[]{(d * px - c * py) / det, (-b * px + a * py) / det};
        }
        res.fallback = fallback;
        if (fallback == null || scale < 1e-9f || index == null || index.size() == 0) {
            res.costNanos = System.nanoTime() - t0;
            return res;
        }

        float worldRadius = Math.max(cfg.snapPx / scale * 1.6f, index.eps * 8f);
        ArrayList<PickFeature> ok = evaluate2D(
                index.query(fallback[0], fallback[1], 0f, worldRadius),
                sx, sy, a, b, c, d, e, f, cfg.snapPx, index, res);
        if (ok.isEmpty()) {
            // 兜底：非等比/带错切变换时按全图查询，避免漏吸
            res.tested = 0;
            ok = evaluate2D(index.query(fallback[0], fallback[1], 0f, index.radius * 2.5f),
                    sx, sy, a, b, c, d, e, f, cfg.snapPx, index, res);
        }
        finish(res, ok, t0);
        return res;
    }

    private static ArrayList<PickFeature> evaluate2D(int[] near, float sx, float sy,
                                                     float a, float b, float c, float d,
                                                     float e, float f, float threshold,
                                                     PickIndex index, PickFeature.Result res) {
        ArrayList<PickFeature> ok = new ArrayList<>();
        for (int k = 0; k < near.length; k++) {
            PickFeature ft = index.features.get(near[k]);
            float fx = a * ft.x + c * ft.y + e;
            float fy = b * ft.x + d * ft.y + f;
            float dx = fx - sx, dy = fy - sy;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            if (dist > threshold) continue;
            res.tested++;
            // 2D 可见性：被填充面覆盖的内部特征不参与吸附
            if (index.insideFill(ft.x, ft.y)) continue;
            ft.sx = fx; ft.sy = fy; ft.screenDist = dist; ft.depth = 0f;
            ft.visible = true;
            ft.score = dist / threshold + PickFeature.PRIORITY_WEIGHT[ft.type];
            ok.add(ft);
        }
        return ok;
    }

    // ================================================================
    // 3D
    // ================================================================
    /**
     * @param mvp     当前帧 proj*view*model（列主序 16）
     * @param model   当前帧 model（列主序 16），用于把世界射线转到局部系
     * @param camZ    相机在世界系的 Z（renderer 中的 z = camDist / zoom）
     * @param vw,vh   视口宽高（像素）
     */
    public static PickFeature.Result pick3D(float sx, float sy, float[] mvp, float[] model,
                                            float camZ, int vw, int vh,
                                            PickIndex index, PickConfig cfg) {
        long t0 = System.nanoTime();
        PickFeature.Result res = new PickFeature.Result();
        if (index == null || index.bvh == null || vw <= 0 || vh <= 0) {
            res.costNanos = System.nanoTime() - t0;
            return res;
        }
        float[] invMvp = MeasureMath.invert4(mvp);
        float[] invModel = MeasureMath.invert4(model);
        if (invMvp == null || invModel == null) {
            res.costNanos = System.nanoTime() - t0;
            return res;
        }

        // 相机局部坐标
        float[] cl = MeasureMath.xform(invModel, 0f, 0f, camZ, 1f);
        float[] cam = {cl[0], cl[1], cl[2]};

        // mvp = proj*view*model 直接作用于「居中后的模型局部坐标」aPos，
        // 因此 invMvp 反投影得到的射线已在局部系；invModel 只用于把世界相机 (0,0,camZ)
        // 换算到局部系（即上面的 cam），不可再对射线二次变换。
        float[][] ray = screenRay(sx, sy, invMvp, vw, vh);
        if (ray == null) {
            res.costNanos = System.nanoTime() - t0;
            return res;
        }
        float[] rd = ray[1];

        // 指尖射线命中点（回退测量点）。射线恰好擦过顶点/边时求交可能失败，做 1~2px 扰动重试。
        float tCam = index.bvh.nearest(cam, rd);
        if (tCam <= 0f) {
            float[] off = {
                    1.2f, 0f, -1.2f, 0f, 0f, 1.2f, 0f, -1.2f,
                    2f, 2f, -2f, -2f, -2f, 2f, 2f, -2f,
                    -3f, 3f, 3f, -3f, -3f, -3f, 3f, 3f,
                    -5f, 5f, 5f, -5f};
            for (int i = 0; i < off.length; i += 2) {
                float[][] r2 = screenRay(sx + off[i], sy + off[i + 1], invMvp, vw, vh);
                if (r2 == null) continue;
                float t2 = index.bvh.nearest(cam, r2[1]);
                if (t2 > 0f) { tCam = t2; rd = r2[1]; break; }
            }
        }
        if (tCam > 0f) {
            res.fallback = new float[]{cam[0] + rd[0] * tCam, cam[1] + rd[1] * tCam,
                    cam[2] + rd[2] * tCam};
        }

        // 空间查询中心：命中点优先；否则取视线在模型中心深度处的点
        float[] bmin = index.bvh.boundsMin(), bmax = index.bvh.boundsMax();
        float[] bc = {(bmin[0] + bmax[0]) / 2f, (bmin[1] + bmax[1]) / 2f,
                (bmin[2] + bmax[2]) / 2f};
        float tCenter;
        if (tCam > 0f) {
            tCenter = tCam;
        } else {
            float[] v = {bc[0] - cam[0], bc[1] - cam[1], bc[2] - cam[2]};
            tCenter = v[0] * rd[0] + v[1] * rd[1] + v[2] * rd[2];
            if (tCenter < index.radius * 0.1f) tCenter = index.radius * 0.1f;
        }
        float[] center = {cam[0] + rd[0] * tCenter, cam[1] + rd[1] * tCenter,
                cam[2] + rd[2] * tCenter};
        float worldPerPx = Math.max(tCenter * FOV_FACTOR / vh, index.eps);
        float worldRadius = Math.max(cfg.snapPx * worldPerPx * 3f, index.radius * 0.02f);

        ArrayList<PickFeature> ok = evaluate3D(
                index.query(center[0], center[1], center[2], worldRadius),
                sx, sy, mvp, cam, vw, vh, cfg.snapPx, index, res);
        if (ok.isEmpty()) {
            // 兜底：全量分块查询（query 半径覆盖整个模型），保证擦角/空白视线也不会漏吸
            res.tested = 0;
            ok = evaluate3D(index.query(center[0], center[1], center[2], index.radius * 2.5f),
                    sx, sy, mvp, cam, vw, vh, cfg.snapPx, index, res);
        }
        finish(res, ok, t0);
        return res;
    }

    private static ArrayList<PickFeature> evaluate3D(int[] near, float sx, float sy,
                                                     float[] mvp, float[] cam, int vw, int vh,
                                                     float threshold, PickIndex index,
                                                     PickFeature.Result res) {
        ArrayList<PickFeature> ok = new ArrayList<>();
        for (int k = 0; k < near.length; k++) {
            PickFeature ft = index.features.get(near[k]);
            // 投影到屏幕
            float[] cp = MeasureMath.xform(mvp, ft.x, ft.y, ft.z, 1f);
            if (cp[3] <= 1e-9f) continue;              // 相机后方
            float fx = (cp[0] / cp[3] + 1f) * vw / 2f;
            float fy = (1f - cp[1] / cp[3]) * vh / 2f;
            float dx = fx - sx, dy = fy - sy;
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            if (dist > threshold) continue;
            res.tested++;

            // 相机 -> 候选 的局部射线
            float[] vf = {ft.x - cam[0], ft.y - cam[1], ft.z - cam[2]};
            float tFeat = (float) Math.sqrt(vf[0] * vf[0] + vf[1] * vf[1] + vf[2] * vf[2]);
            if (tFeat < 1e-9f) continue;
            float[] dir = {vf[0] / tFeat, vf[1] / tFeat, vf[2] / tFeat};

            // 背面剔除：带外法线的面中心/圆心若法线背对相机，直接丢弃
            if ((ft.nx != 0f || ft.ny != 0f || ft.nz != 0f)
                    && (ft.nx * vf[0] + ft.ny * vf[1] + ft.nz * vf[2]) > 0f) continue;

            // 遮挡剔除（深度容差）：只关心是否存在「明显更近」的表面
            float tol = Math.max(index.radius * 0.003f, tFeat * 0.004f);
            float limit = tFeat - tol;
            if (limit > 1e-6f && index.bvh.nearest(cam, dir, limit) > 0f) continue;

            ft.sx = fx; ft.sy = fy; ft.screenDist = dist; ft.depth = tFeat;
            ft.visible = true;
            ft.score = dist / threshold
                    + PickFeature.PRIORITY_WEIGHT[ft.type]
                    + 0.02f * Math.min(1f, tFeat / Math.max(index.radius * 3f, 1e-6f));
            ok.add(ft);
        }
        return ok;
    }

    /** 屏幕点 -> 模型局部系射线 {近平面点, 归一化方向}（mvp 已含 model，无需再乘 invModel）。 */
    private static float[][] screenRay(float sx, float sy, float[] invMvp, int vw, int vh) {
        float nx = 2f * sx / vw - 1f, ny = 1f - 2f * sy / vh;
        float[] wa = MeasureMath.xform(invMvp, nx, ny, -1f, 1f);
        float[] wb = MeasureMath.xform(invMvp, nx, ny, 1f, 1f);
        if (Math.abs(wa[3]) < 1e-9f || Math.abs(wb[3]) < 1e-9f) return null;
        float[] o = {wa[0] / wa[3], wa[1] / wa[3], wa[2] / wa[3]};
        float[] q = {wb[0] / wb[3], wb[1] / wb[3], wb[2] / wb[3]};
        float[] rd = {q[0] - o[0], q[1] - o[1], q[2] - o[2]};
        MeasureMath.normalize(rd);
        return new float[][]{o, rd};
    }

    private static void finish(PickFeature.Result res, ArrayList<PickFeature> ok, long t0) {
        PickFeature[] arr = ok.toArray(new PickFeature[ok.size()]);
        Arrays.sort(arr, BY_SCORE);
        res.candidates = arr;
        if (arr.length > 0) res.best = arr[0];
        res.costNanos = System.nanoTime() - t0;
    }
}
