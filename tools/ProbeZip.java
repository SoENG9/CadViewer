import com.workbuddy.cadviewer.ZipOpen;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** v1.22.0 zip 支持 JVM 探针：ZipOpen 扫描 / 过滤 / 消重 / 安全名 / 解压 / 炸弹防护。 */
public class ProbeZip {
    static int pass = 0, fail = 0;

    static void ok(String name, boolean cond) {
        if (cond) { pass++; System.out.println("  PASS  " + name); }
        else { fail++; System.out.println("  FAIL  " + name); }
    }
    static void eq(String name, Object a, Object b) {
        ok(name + " (期望=" + b + " 实际=" + a + ")", a != null && a.equals(b));
    }

    static byte[] zip(String[] names, byte[][] contents) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream zos = new ZipOutputStream(bos);
        for (int i = 0; i < names.length; i++) {
            zos.putNextEntry(new ZipEntry(names[i]));
            if (contents != null && i < contents.length && contents[i] != null)
                zos.write(contents[i]);
            zos.closeEntry();
        }
        zos.close();
        return bos.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        System.out.println("========== ProbeZip (v1.22.0 zip 支持) ==========");

        // isZip
        ok("isZip(zip)", ZipOpen.isZip("zip"));
        ok("isZip(ZIP 大写)", ZipOpen.isZip("ZIP"));
        ok("isZip(dxf 否)", !ZipOpen.isZip("dxf"));

        // safeName
        eq("safeName 去目录", ZipOpen.safeName("docs/part1.dxf"), "part1.dxf");
        eq("safeName 反斜杠", ZipOpen.safeName("a\\b\\model.step"), "model.step");
        eq("safeName 去非法字符", ZipOpen.safeName("a:b*c?.dxf"), "a_b_c_.dxf");
        eq("safeName 空", ZipOpen.safeName(""), "_");
        eq("safeName null", ZipOpen.safeName(null), "");

        // listDrawings 过滤与分类
        byte[] blob = zip(new String[]{
                "docs/part1.dxf", "a/b/model.step", "pics/render.png",
                "readme.txt", "nested.zip", "empty_dir/", "sheet.PDF", "box.STL"
        }, null);
        ArrayList<ZipOpen.Entry> list = ZipOpen.listDrawings(new ByteArrayInputStream(blob), 200);
        eq("过滤后条目数=5", list.size(), 5);
        eq("第0项 2D", list.get(0).kindText(), "2D");
        eq("第0项去目录", list.get(0).name, "part1.dxf");
        eq("第1项 3D(step)", list.get(1).kindText(), "3D");
        eq("第2项 位图页(png)", list.get(2).kindText(), "页");
        eq("第3项 位图页(pdf 大写)", list.get(3).kindText(), "页");
        eq("第4项 3D(stl 大写)", list.get(4).kindText(), "3D");

        // 同名消重
        byte[] blob2 = zip(new String[]{"a/part.dxf", "b/part.dxf", "c/part.dxf"}, null);
        ArrayList<ZipOpen.Entry> dup = ZipOpen.listDrawings(new ByteArrayInputStream(blob2), 200);
        eq("消重后 3 项", dup.size(), 3);
        eq("第1项 (2)", dup.get(1).name, "part (2).dxf");
        eq("第2项 (3)", dup.get(2).name, "part (3).dxf");

        // maxCount 截断
        ArrayList<ZipOpen.Entry> limited = ZipOpen.listDrawings(new ByteArrayInputStream(blob), 2);
        eq("maxCount=2 截断", limited.size(), 2);

        // extract
        byte[] content = "0\nSECTION\n2\nHEADER\n0\nENDSEC\n0\nEOF\n".getBytes("UTF-8");
        byte[] blob3 = zip(new String[]{"plan.dxf"}, new byte[][]{content});
        byte[] got = ZipOpen.extract(new ByteArrayInputStream(blob3), "plan.dxf", 0L);
        ok("extract 内容一致", java.util.Arrays.equals(got, content));
        byte[] missing = ZipOpen.extract(new ByteArrayInputStream(blob3), "none.dxf", 0L);
        ok("extract 找不到返回 null", missing == null);

        // 炸弹防护
        boolean bombBlocked = false;
        try {
            ZipOpen.extract(new ByteArrayInputStream(blob3), "plan.dxf", 5L);
        } catch (IOException e) {
            bombBlocked = true;
        }
        ok("超过字节上限抛异常", bombBlocked);

        System.out.println("========== ProbeZip 完成：" + pass + " 通过，" + fail + " 失败 ==========");
        if (fail > 0) System.exit(1);
    }
}
