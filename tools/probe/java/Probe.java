import java.nio.file.Paths;

/**
 * Phase 0 探针入口（A0-1 / A0-2 / A0-3）。
 *
 * 纯 JVM，不需要 Android SDK；用 JDK 17 的 javac/java 直接跑，完整命令见 tools/probe/run.ps1。
 *
 * 退出码 0 表示已接入的探针全部通过；非 0 表示存在硬性差异，按输出定位。
 */
public final class Probe {

    public static void main(String[] args) throws Exception {
        String manifest = null, ref = null, out = null, gohttp = null, gorun = null;
        for (int i = 0; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "--manifest" -> manifest = args[i + 1];
                case "--ref" -> ref = args[i + 1];
                case "--out" -> out = args[i + 1];
                case "--gohttp" -> gohttp = args[i + 1];
                case "--wsclient" -> gorun = args[i + 1];
                default -> { }
            }
        }
        if (manifest == null || ref == null || out == null) {
            System.err.println("用法: Probe --manifest <tsv> --ref <go.zip> --out <java.zip>"
                    + " [--gohttp <gohttp 可执行文件>] [--wsclient <wsclient 可执行文件>]");
            System.exit(2);
        }
        var work = Paths.get(manifest).getParent().getParent();

        boolean ok = true;
        System.out.println("[A0-1] zip store 帧布局与长度对齐");
        ok &= new ZipProbe(Paths.get(manifest), Paths.get(ref), Paths.get(out)).run();

        if (gohttp != null) {
            System.out.println("[A0-2] 自写 HTTP 层与 net/http 行为对齐");
            ok &= new HttpProbe(work.resolve("a2"), gohttp).run();
        } else {
            System.out.println("[A0-2] 跳过：未提供 --gohttp");
        }
        if (gorun != null) {
            System.out.println("[A0-3] RFC6455 与 gorilla/websocket 双向互通");
            ok &= WsProbe.run(work.resolve("a3"), gorun);
        } else {
            System.out.println("[A0-3] 跳过：未提供 --wsclient");
        }

        System.out.println(ok ? "PHASE 0: 已接入探针全部通过" : "PHASE 0: 存在失败项");
        System.exit(ok ? 0 : 1);
    }
}
