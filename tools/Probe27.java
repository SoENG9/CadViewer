import com.workbuddy.cadviewer.ProfileSlice;

import java.util.ArrayList;

/**
 * v1.14.3 JVM 探针：粘圈胶条展开长度（ProfileSlice.ring）。
 *
 * <p>展开长度 = (外圈周长 + 内圈周长) / 2 = 沿圈中心线一周的下料长度。
 * 用例覆盖：O 形圆管圈、方条圈、椭圆异型圈、D 形圈（平面恰贴中面）、
 * 开口 C 形圈（单环按半周）、装配体中混有其他零件（连通分量隔离）、
 * 以及双圈（两个独立胶条圈共存，只量点到的那一个）。
 */
public class Probe27 {

    private static int passed = 0, failed = 0;

    public static void main(String[] args) throws Exception {
        probeTorus();
        probeSquareRing();
        probeOvalRing();
        probeDRing();
        probeCRing();
        probeAssembly();
        System.out.println("==== Probe27 完成：" + passed + " 通过，" + failed + " 失败");
        if (failed > 0) System.exit(1);
    }

    // ---------------- 1) O 形圈：R=15, r=2.5 → 展开长度 2π×15 = 94.248 ----------------

    private static void probeTorus() {
        float[] m = torus(15, 2.5f, 64, 16);
        ProfileSlice.Result r = ProfileSlice.ring(m, 17.5f, 0, 0, 30f);
        ok("O 形圈 → 切出双环", r != null && r.ok() && r.closedCount >= 2,
                r == null ? "null" : r.reason + " / " + r.closedCount + " 环");
        ok("O 形圈展开长度 ≈ 2π×15", r != null && Math.abs(r.perimeter - 2 * Math.PI * 15) < 0.5,
                r == null ? "-" : "" + r.perimeter);
        // 换个位置点（顶面）也一样
        ProfileSlice.Result top = ProfileSlice.ring(m, 0, 0, 2.5f, 30f);
        ok("O 形圈顶面点 → 同样读数", top != null && top.ok()
                        && Math.abs(top.perimeter - 2 * Math.PI * 15) < 0.5,
                top == null ? "null" : "" + top.perimeter);
    }

    // ---------------- 2) 方条圈：中心线正方形边长 20（绕大圆角略去），条 4×3 ----------------
    // 中心线周长 = 4×20 = 80；外圈 = 4×(20+4) = 96，内圈 = 4×(20−4) = 64，平均 80

    private static void probeSquareRing() {
        float[] m = squareRing(20, 4, 3);
        ProfileSlice.Result r = ProfileSlice.ring(m, 12, 0, 1.5f, 40f);
        ok("方条圈 → 双环闭合", r != null && r.ok() && r.closedCount == 2,
                r == null ? "null" : r.reason + " / " + r.closedCount + " 环");
        ok("方条圈展开长度 = 80（外96+内64)/2", r != null && Math.abs(r.perimeter - 80) < 0.05,
                r == null ? "-" : "" + r.perimeter);
    }

    // ---------------- 3) 椭圆异型圈：椭圆长半轴 25 短半轴 15，条截面圆 r=2 ----------------
    // 期望值直接按采样路径折线累加（网格本身就是折线近似）

    private static void probeOvalRing() {
        int seg = 96;
        float a = 25, b = 15, tr = 2;
        float[] m = sweptRing(seg, tr, new PathFn() {
            @Override public float[] at(double t) {
                return new float[]{(float) (a * Math.cos(t)), (float) (b * Math.sin(t)), 0f};
            }
        });
        // 折线路径长
        double path = 0;
        float[] prev = null;
        for (int i = 0; i <= seg; i++) {
            float[] q = new float[]{(float) (a * Math.cos(2 * Math.PI * i / seg)),
                    (float) (b * Math.sin(2 * Math.PI * i / seg)), 0f};
            if (prev != null) path += dist(prev, q);
            prev = q;
        }
        ProfileSlice.Result r = ProfileSlice.ring(m, a + tr, 0, tr, 60f);
        ok("椭圆异型圈 → 双环闭合", r != null && r.ok() && r.closedCount == 2,
                r == null ? "null" : r.reason + " / " + r.closedCount + " 环");
        ok("椭圆圈展开长度 ≈ 折线路径长 " + String.format("%.2f", path),
                r != null && Math.abs(r.perimeter - path) < path * 0.02,
                r == null ? "-" : "" + r.perimeter);
    }

    // ---------------- 4) D 形圈：平面底面恰在 z=0 中面上（贴面退化） ----------------
    // 底面环带（z=0，内外半径 15/11）+ 半圆鼓顶。底面整体落在中面 → 0 偏移切不出，
    // 阶梯偏移沿 +z 挪一点切鼓顶得双环；中心线在 R=13 → 展开 2π×13 = 81.68

    private static void probeDRing() {
        float[] m = dRing(13, 2, 48, 8);
        ProfileSlice.Result r = ProfileSlice.ring(m, 15, 0, 0, 40f);
        ok("D 形圈（底面贴中面）→ 阶梯偏移切出双环", r != null && r.ok() && r.closedCount >= 2,
                r == null ? "null" : r.reason + " / " + r.closedCount + " 环");
        ok("D 形圈展开长度 ≈ 2π×13", r != null && Math.abs(r.perimeter - 2 * Math.PI * 13) < 1.0,
                r == null ? "-" : "" + r.perimeter);
    }

    // ---------------- 5) 开口 C 形圈：torus 挖掉 40° 缺口 → 单环按半周 ----------------

    private static void probeCRing() {
        float[] m = torus(15, 2.5f, 64, 16, 40);   // 缺口 40°
        ProfileSlice.Result r = ProfileSlice.ring(m, 17.5f, 0, 0, 30f);
        ok("开口 C 形圈 → 单环", r != null && r.ok(),
                r == null ? "null" : r.reason + " / " + r.closedCount + " 环");
        ok("C 形圈展开长度 ≈ (320/360)×2π×15", r != null
                        && Math.abs(r.perimeter - (320.0 / 360) * 2 * Math.PI * 15) < 1.5,
                r == null ? "-" : "" + r.perimeter);
    }

    // ---------------- 6) 装配体：胶条圈 + 一个不相干的方块，点方块不应误读 ----------------

    private static void probeAssembly() {
        float[] ring = torus(15, 2.5f, 64, 16);
        // 方块放在圈外侧，与圈不接触
        float[] box = box(40, -5, -5, 10, 10, 10);
        float[] all = concat(ring, box);
        ProfileSlice.Result r = ProfileSlice.ring(all, 17.5f, 0, 0, 60f);
        ok("装配体：点胶条圈只量胶条圈", r != null && r.ok()
                        && Math.abs(r.perimeter - 2 * Math.PI * 15) < 0.5,
                r == null ? "null" : "" + r.perimeter + " · " + r.reason);
        // 点方块：分量里切中面得一个矩形环（单环按半周），不出崩、且明显不是圈长
        ProfileSlice.Result b = ProfileSlice.ring(all, 45, 0, 0, 60f);
        ok("装配体：点方块不崩", b != null,
                b == null ? "null" : String.format("%.2f · %s", b.perimeter, b.reason));
        if (b != null && b.ok()) {
            ok("装配体：方块读数 ≠ 圈长（连通分量隔离生效）",
                    Math.abs(b.perimeter - 2 * Math.PI * 15) > 1,
                    "" + b.perimeter);
        }
        // 两只圈共存（不同心径），点小的量小的
        float[] ring2 = torus(8, 2, 48, 12);
        float[] two = concat(ring, ring2);
        ProfileSlice.Result s = ProfileSlice.ring(two, 9.9f, 0, 0, 60f);
        ok("双圈共存：点小的量小的 ≈ 2π×8", s != null && s.ok()
                        && Math.abs(s.perimeter - 2 * Math.PI * 8) < 0.6,
                s == null ? "null" : "" + s.perimeter + " · " + s.reason);
    }

    // ======================= 网格夹具 =======================

    private interface PathFn { float[] at(double t); }

    /** 圆环管（圆截面）：主半径 R、管半径 r，沿 θ 段数、管截面段数。 */
    private static float[] torus(double R, double r, int seg, int ringSeg) {
        return sweptRing(seg, (float) r, new PathFn() {
            @Override public float[] at(double t) {
                return new float[]{(float) (R * Math.cos(t)), (float) (R * Math.sin(t)), 0f};
            }
        }, ringSeg);
    }

    /** 圆环管挖掉缺口（缺口角度 gapDeg，居中于 t=0）。 */
    private static float[] torus(double R, double r, int seg, int ringSeg, double gapDeg) {
        double t0 = Math.toRadians(gapDeg / 2), t1 = 2 * Math.PI - Math.toRadians(gapDeg / 2);
        ArrayList<float[]> tris = new ArrayList<>();
        for (int i = 0; i < seg; i++) {
            double ta = t0 + (t1 - t0) * i / seg, tb = t0 + (t1 - t0) * (i + 1) / seg;
            for (int j = 0; j < ringSeg; j++) {
                double pa = 2 * Math.PI * j / ringSeg, pb = 2 * Math.PI * (j + 1) / ringSeg;
                float[] A = tubePt(R, r, ta, pa), B = tubePt(R, r, tb, pa);
                float[] C = tubePt(R, r, tb, pb), D = tubePt(R, r, ta, pb);
                quad(tris, A, B, C, D);
            }
        }
        return flatten(tris);
    }

    private static float[] tubePt(double R, double r, double t, double p) {
        return new float[]{
                (float) ((R + r * Math.cos(p)) * Math.cos(t)),
                (float) ((R + r * Math.cos(p)) * Math.sin(t)),
                (float) (r * Math.sin(p))};
    }

    /** 沿闭合路径扫圆截面管：节点截面环共享（帧由中心差分切向定），网格水密。 */
    private static float[] sweptRing(int seg, float r, PathFn path) {
        return sweptRing(seg, r, path, 12);
    }

    private static float[] sweptRing(int seg, float r, PathFn path, int ringSeg) {
        // 1) 先算每个节点的截面环（相邻两段共享同一节点环 → 顶点焊接得上）
        float[][][] node = new float[seg][ringSeg][3];
        for (int i = 0; i < seg; i++) {
            double t = 2 * Math.PI * i / seg;
            float[] c = path.at(t);
            float[] prev = path.at(t - 1e-4), next = path.at(t + 1e-4);
            float tx = next[0] - prev[0], ty = next[1] - prev[1], tz = next[2] - prev[2];
            float tl = (float) Math.sqrt(tx * tx + ty * ty + tz * tz);
            tx /= tl; ty /= tl; tz /= tl;
            // U = T × (0,0,1)（水平圈路径下为径向；退化时取 X）
            float ux = ty, uy = -tx, uz = 0;
            float ul = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
            if (ul < 1e-9) { ux = 1; uy = 0; uz = 0; } else { ux /= ul; uy /= ul; uz /= ul; }
            // F = T × U
            float fx = ty * uz - tz * uy, fy = tz * ux - tx * uz, fz = tx * uy - ty * ux;
            for (int j = 0; j < ringSeg; j++) {
                double p = 2 * Math.PI * j / ringSeg;
                float cu = (float) (Math.cos(p) * r), cv = (float) (Math.sin(p) * r);
                node[i][j][0] = c[0] + ux * cu + fx * cv;
                node[i][j][1] = c[1] + uy * cu + fy * cv;
                node[i][j][2] = c[2] + uz * cu + fz * cv;
            }
        }
        // 2) 相邻节点环之间连四边形
        ArrayList<float[]> tris = new ArrayList<>();
        for (int i = 0; i < seg; i++) {
            int k = (i + 1) % seg;
            for (int j = 0; j < ringSeg; j++) {
                int jn = (j + 1) % ringSeg;
                quad(tris, node[i][j], node[k][j], node[k][jn], node[i][jn]);
            }
        }
        return flatten(tris);
    }

    /** 方条圈：中心线为边长 side 的正方形（z=0 平面），条截面 w×h。 */
    private static float[] squareRing(float side, float w, float h) {
        float hw = side / 2, ew = w / 2, eh = h / 2;
        ArrayList<float[]> tris = new ArrayList<>();
        // 四条直段的外壁 / 内壁 / 顶 / 底，角上留直角对接（方条圈简化夹具）
        float[][] corners = {{-hw - ew, -hw - ew}, {hw + ew, -hw - ew},
                {hw + ew, hw + ew}, {-hw - ew, hw + ew}};
        float[][] inner = {{-hw + ew, -hw + ew}, {hw - ew, -hw + ew},
                {hw - ew, hw - ew}, {-hw + ew, hw - ew}};
        // 外壁 4 面
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            quad(tris,
                 new float[]{corners[i][0], corners[i][1], -eh},
                 new float[]{corners[j][0], corners[j][1], -eh},
                 new float[]{corners[j][0], corners[j][1], eh},
                 new float[]{corners[i][0], corners[i][1], eh});
            quad(tris,
                 new float[]{inner[i][0], inner[i][1], -eh},
                 new float[]{inner[j][0], inner[j][1], -eh},
                 new float[]{inner[j][0], inner[j][1], eh},
                 new float[]{inner[i][0], inner[i][1], eh});
            quad(tris,
                 new float[]{corners[i][0], corners[i][1], eh},
                 new float[]{corners[j][0], corners[j][1], eh},
                 new float[]{inner[j][0], inner[j][1], eh},
                 new float[]{inner[i][0], inner[i][1], eh});
            quad(tris,
                 new float[]{corners[i][0], corners[i][1], -eh},
                 new float[]{corners[j][0], corners[j][1], -eh},
                 new float[]{inner[j][0], inner[j][1], -eh},
                 new float[]{inner[i][0], inner[i][1], -eh});
        }
        return flatten(tris);
    }

    /** D 形圈：底面环带（z=0，R±r）+ 上半圆鼓顶（圆截面只取上半），中心线半径 R。 */
    private static float[] dRing(double R, double r, int seg, int arcSeg) {
        ArrayList<float[]> tris = new ArrayList<>();
        for (int i = 0; i < seg; i++) {
            double ta = 2 * Math.PI * i / seg, tb = 2 * Math.PI * (i + 1) / seg;
            for (int j = 0; j < arcSeg; j++) {
                double pa = Math.PI * j / arcSeg, pb = Math.PI * (j + 1) / arcSeg; // 0..π 上半
                float[] A = tubePt(R, r, ta, pa), B = tubePt(R, r, tb, pa);
                float[] C = tubePt(R, r, tb, pb), D = tubePt(R, r, ta, pb);
                quad(tris, A, B, C, D);
            }
            // 底面环带（z=0）：外沿 R+r、内沿 R−r
            quad(tris,
                 new float[]{(float) ((R + r) * Math.cos(ta)), (float) ((R + r) * Math.sin(ta)), 0},
                 new float[]{(float) ((R + r) * Math.cos(tb)), (float) ((R + r) * Math.sin(tb)), 0},
                 new float[]{(float) ((R - r) * Math.cos(tb)), (float) ((R - r) * Math.sin(tb)), 0},
                 new float[]{(float) ((R - r) * Math.cos(ta)), (float) ((R - r) * Math.sin(ta)), 0});
        }
        return flatten(tris);
    }

    /** 轴对齐盒（12 三角形），x0,y0 为底面角点，sx,sy,sz 为三向尺寸。 */
    private static float[] box(float x0, float y0, float z0, float sx, float sy, float sz) {
        float x1 = x0 + sx, y1 = y0 + sy, z1 = z0 + sz;
        float[][] c = {
                {x0, y0, z0}, {x1, y0, z0}, {x1, y1, z0}, {x0, y1, z0},
                {x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}};
        int[][] f = {{0, 1, 2, 3}, {4, 5, 6, 7}, {0, 1, 5, 4}, {2, 3, 7, 6}, {1, 2, 6, 5}, {3, 0, 4, 7}};
        ArrayList<float[]> tris = new ArrayList<>();
        for (int[] q : f) {
            quad(tris, c[q[0]], c[q[1]], c[q[2]], c[q[3]]);
        }
        return flatten(tris);
    }

    private static void quad(ArrayList<float[]> tris, float[] a, float[] b, float[] c, float[] d) {
        tris.add(new float[]{a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]});
        tris.add(new float[]{a[0], a[1], a[2], c[0], c[1], c[2], d[0], d[1], d[2]});
    }

    private static float[] flatten(ArrayList<float[]> tris) {
        float[] out = new float[tris.size() * 9];
        int o = 0;
        for (float[] t : tris) {
            System.arraycopy(t, 0, out, o, 9);
            o += 9;
        }
        return out;
    }

    private static float[] concat(float[] a, float[] b) {
        float[] out = new float[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static double dist(float[] a, float[] b) {
        double dx = a[0] - b[0], dy = a[1] - b[1], dz = a[2] - b[2];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    // ---------------- 断言 ----------------

    private static void ok(String name, boolean cond, String detail) {
        if (cond) {
            passed++;
            System.out.println("  ✓ " + name);
        } else {
            failed++;
            System.out.println("  ✗ " + name + " · " + detail);
        }
    }
}
