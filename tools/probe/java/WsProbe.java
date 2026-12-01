import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A0-3 探针：自写 RFC6455 实现（WsLite.java）与 gorilla/websocket 的双向互通与逐条比对。
 *
 * 对端就是 PC 版实际依赖的库本身（tools/probe/wsclient），三组用例：
 *   1. 互通：文本/二进制往返、双方分片、ping-pong 双向、close 回声、1013 自定义关闭码、
 *      16 KB 读上限、>64 KB 的 64 位长度帧。每个用例都跑两个方向。
 *   2. 握手比对：12 种非法/边界握手分别打 gorilla 与本实现，比状态行、响应头集合与实体；
 *      期望值同时按 chat.go 的 ServeWebSocket（no-store、仅 GET、同源判定）写死。
 *   3. 非法帧矩阵：同一串非法字节先后打两端，比观察到的关闭码与 reason 文本；
 *      两侧必须一模一样，理由文本也照抄 gorilla 的措辞，避免出现「PC 能忍、安卓断线」的不对称。
 *
 * 脚本 DSL 与 wsclient 的 -script 完全同名同义，两侧共用一套用例描述。
 */
final class WsProbe {

    private static final String HOST = "127.0.0.1";
    private static final int EVENT_WAIT_MS = 12_000;
    private static final int SILENCE_MS = 900;
    private static final int SINK_MS = 4_000;

    /** 客户端方向固定掩码 key，探针用它构造非法帧 */
    private static final byte[] MASK = {0x37, 0x7a, 0x11, 0x4d};

    private final Path work;
    private final String exe;
    private int pass;
    private final List<String> problems = new ArrayList<>();

    /** 服务端脚本由 handler 线程回填；用例严格串行，单例字段足够 */
    private volatile CountDownLatch serverDone = new CountDownLatch(1);
    private volatile List<String> serverLog = new ArrayList<>();

    private WsProbe(Path work, String exe) {
        this.work = work;
        this.exe = exe;
    }

    static boolean run(Path work, String exe) throws Exception {
        if (exe == null) {
            System.out.println("  跳过：未提供 wsclient 对端");
            return true;
        }
        if (!Files.exists(Path.of(exe))) {
            System.out.println("  失败：wsclient 不存在，无法验证 RFC6455 互通");
            return false;
        }
        return new WsProbe(work, exe).go();
    }

    boolean go() throws Exception {
        Files.createDirectories(work);
        long begin = System.nanoTime();
        try (HttpLite server = new HttpLite(0, this::serveChat);
             Go sink = new Go(List.of(exe, "-serve", HOST + ":0", "-script", ""))) {
            int jvmPort = server.port();
            int goPort = sink.listenPort();
            interop(jvmPort);
            handshakeParity(jvmPort, goPort);
            abuseMatrix(jvmPort, sink);
        }
        long ms = (System.nanoTime() - begin) / 1_000_000;
        System.out.println("  WS 比对: " + pass + " 项通过 / " + problems.size() + " 项不一致（" + ms + " ms）");
        for (String p : problems) {
            System.out.println("    ! " + p);
        }
        return problems.isEmpty();
    }

    // ---- 用例 1：双向互通 ----

    private static final String[][] INTEROP = {
            {"文本往返",
                    "expect-text:100;send-text:100;expect-close:1000:再会",
                    "send-text:100;expect-text:100;send-close:1000:再会;expect-close:1000:"},
            {"客户端分片三帧",
                    "expect-text:3000;expect-close:1000:",
                    "send-frag:3000;send-close:1000:"},
            {"服务端分片三帧",
                    "expect-text:50;send-frag:4000;expect-close:1000:",
                    "send-text:50;expect-text:4000;send-close:1000:"},
            {"ping-pong 双向",
                    "expect-ping;expect-text:10;send-text:10;send-ping:8;expect-pong;expect-close:1000:",
                    "send-ping:8;send-text:10;expect-pong;expect-text:10;expect-ping;send-close:1000:"},
            {"服务端主动 1013",
                    "send-close:1013:聊天室暂不可用;expect-close:1013:",
                    "expect-close:1013:聊天室暂不可用;expect-silence:300"},
            {"二进制帧往返",
                    "expect-bin:64;send-bin:64;expect-close:1000:",
                    "send-bin:64;expect-bin:64;send-close:1000:"},
            {"超读上限发 1009",
                    "expect-readerr",
                    "send-text:17000;expect-close:1009:",
                    // 方向二只要求「看到 1009」或「连接被 RST」：gorilla 发出 1009 后立刻关闭，
                    // 留在接收缓冲里的载荷会让内核回 RST，把刚写出的关闭帧一起吞掉（K-21）。
                    "send-text:17000;expect-close-or-readerr:1009;"},
            {"64KB 以上大帧",
                    "limit:200000;expect-text:70000;send-text:70000;expect-close:1000:",
                    "limit:200000;send-text:70000;expect-text:70000;send-close:1000:"},
    };

    private void interop(int jvmPort) throws Exception {
        for (String[] c : INTEROP) {
            // 方向一：gorilla 作客户端，连自写服务端
            serverLog = new ArrayList<>();
            serverDone = new CountDownLatch(1);
            Go client = new Go(List.of(exe, "-dial",
                    "ws://" + HOST + ":" + jvmPort + "/ws/chat?script=" + encode(c[1]),
                    "-script", c[2]));
            List<String> out = client.await();
            String goFail = firstFail(out);
            String jvmFail = firstFail(awaitServer());
            check("互通 " + c[0] + "（gorilla 客户端 → 本实现服务端）", goFail == null && jvmFail == null,
                    "go=" + orOk(goFail) + " java=" + orOk(jvmFail));

            // 方向二：自写客户端，连 gorilla 服务端
            try (Go peer = new Go(List.of(exe, "-serve", HOST + ":0", "-script", c[1]))) {
                int port = peer.listenPort();
                List<String> log = new ArrayList<>();
                WsLite.Conn conn = WsLite.dial(HOST, port, "/ws/chat");
                startPump(conn);
                try {
                    runScript(conn, c.length > 3 ? c[3] : c[2], log);
                } finally {
                    conn.close();
                }
                String javaFail = firstFail(log);
                String peerFail = firstFail(peer.await());
                check("互通 " + c[0] + "（本实现客户端 → gorilla 服务端）", javaFail == null && peerFail == null,
                        "java=" + orOk(javaFail) + " go=" + orOk(peerFail));
            }
        }

        // 只在自写作客户端时能构造：分片中间插入控制帧（RFC 明确要求允许）
        try (Go peer = new Go(List.of(exe, "-serve", HOST + ":0",
                "-script", "expect-ping;expect-text:900;expect-close:1000:"))) {
            int port = peer.listenPort();
            List<String> log = new ArrayList<>();
            WsLite.Conn conn = WsLite.dial(HOST, port, "/ws/chat");
            startPump(conn);
            try {
                runScript(conn, "send-frag-ping:900;expect-pong;send-close:1000:", log);
            } finally {
                conn.close();
            }
            String javaFail = firstFail(log);
            String peerFail = firstFail(peer.await());
            check("互通 分片之间插入 ping（本实现客户端 → gorilla 服务端）",
                    javaFail == null && peerFail == null,
                    "java=" + orOk(javaFail) + " go=" + orOk(peerFail));
        }
    }

    // ---- 用例 2：非法握手 ----

    private static final class Resp {
        int status;
        String statusLine;
        final TreeMap<String, String> headers = new TreeMap<>();
        String body = "";

        /** 归一化：状态行 + 排序后的响应头（去掉 Date 这种必然不同的）+ 实体 */
        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder(statusLine).append('\n');
            for (var e : headers.entrySet()) {
                if (e.getKey().equals("date")) {
                    continue;
                }
                sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            }
            return sb.append('\n').append(body).toString();
        }

        String header(String name) {
            return headers.get(name);
        }
    }

    private static final class Variant {
        final String name;
        final String method;
        final String path;
        final String connection;
        final String upgrade;
        final String version;
        final String key;
        final String origin;
        final int expectStatus;
        final String expectBody;
        final boolean gorillaReject;
        /** 本实现专有的分支（gorilla 对端没有对应实现）只做单边断言，不参与两端报文比对 */
        final boolean parity;

        Variant(String name, String method, String path, String connection, String upgrade,
                String version, String key, String origin, int expectStatus, String expectBody,
                boolean gorillaReject) {
            this(name, method, path, connection, upgrade, version, key, origin, expectStatus, expectBody,
                    gorillaReject, true);
        }

        Variant(String name, String method, String path, String connection, String upgrade,
                String version, String key, String origin, int expectStatus, String expectBody,
                boolean gorillaReject, boolean parity) {
            this.name = name;
            this.method = method;
            this.path = path;
            this.connection = connection;
            this.upgrade = upgrade;
            this.version = version;
            this.key = key;
            this.origin = origin;
            this.expectStatus = expectStatus;
            this.expectBody = expectBody;
            this.gorillaReject = gorillaReject;
            this.parity = parity;
        }
    }

    /** 合法 key：16 个零字节的 base64，24 字符，便于把 101 的 accept 值也写成确定值 */
    private static final String FIXED_KEY = "AAAAAAAAAAAAAAAAAAAAAA==";

    private void handshakeParity(int jvmPort, int goPort) throws IOException {
        String host = "127.0.0.1:%d";
        Variant[] cases = {
                new Variant("缺 Connection", "GET", "/ws/chat", null, "websocket", "13", FIXED_KEY,
                        "http://" + String.format(host, jvmPort), 400, "Bad Request", true),
                new Variant("Connection 无 upgrade token", "GET", "/ws/chat", "keep-alive", "websocket", "13",
                        FIXED_KEY, null, 400, "Bad Request", true),
                new Variant("Upgrade 不是 websocket", "GET", "/ws/chat", "Upgrade", "websockets", "13", FIXED_KEY,
                        null, 400, "Bad Request", true),
                new Variant("方法不是 GET", "POST", "/ws/chat", "Upgrade", "websocket", "13", FIXED_KEY,
                        null, 405, "消息连接仅支持 GET", false),
                new Variant("版本不是 13", "GET", "/ws/chat", "Upgrade", "websocket", "8", FIXED_KEY,
                        null, 400, "Bad Request", true),
                new Variant("Origin 指向别处", "GET", "/ws/chat", "Upgrade", "websocket", "13", FIXED_KEY,
                        "http://example.invalid", 403, "Forbidden", true),
                new Variant("Origin 带路径", "GET", "/ws/chat", "Upgrade", "websocket", "13", FIXED_KEY,
                        "http://PATH/", 403, "Forbidden", true),
                new Variant("Origin 缺失", "GET", "/ws/chat", "Upgrade", "websocket", "13", FIXED_KEY,
                        null, 403, "Forbidden", true),
                new Variant("缺 Sec-WebSocket-Key", "GET", "/ws/chat", "Upgrade", "websocket", "13", null,
                        "http://PATH", 400, "Bad Request", true),
                new Variant("Key 解码后不是 16 字节", "GET", "/ws/chat", "Upgrade", "websocket", "13", "abc",
                        "http://PATH", 400, "Bad Request", true),
                // gorilla 的 Upgrader 只看 Origin 的 scheme/host，没有「房间未打开」这个前置条件，
                // 同一报文在它那里会直接 101，因此这里只断言本实现符合 chat.go，不比对报文
                new Variant("房间未打开", "GET", "/ws/chat?closed=1", "Upgrade", "websocket", "13", FIXED_KEY,
                        "http://PATH", 403, "主程序尚未打开消息", false, false),
                new Variant("Connection 多值含 upgrade", "GET", "/ws/chat", "keep-alive, Upgrade", "websocket",
                        "13", FIXED_KEY, "http://PATH", 101, "", true),
                new Variant("版本多值含 13", "GET", "/ws/chat", "Upgrade", "websocket", "8, 13", FIXED_KEY,
                        "http://PATH", 101, "", true),
        };
        for (Variant v : cases) {
            int status = v.expectStatus;
            String body = status == 101 ? "" : v.expectBody + "\n";
            Resp jvm = request(jvmPort, render(v, jvmPort));
            if (v.parity) {
                Resp go = request(goPort, render(v, goPort));
                check("握手 " + v.name + " 两端报文一致", go.toString().equals(jvm.toString()),
                        "go=[" + go + "] java=[" + jvm + "]");
            }
            check("握手 " + v.name + " 状态码符合 PC 语义", jvm.status == status,
                    "期望 " + status + "，实际 " + jvm.status);
            check("握手 " + v.name + " 实体符合 PC 语义", jvm.body.equals(body),
                    "期望 [" + body + "]，实际 [" + jvm.body + "]");
            if (status != 101 && v.gorillaReject) {
                check("握手 " + v.name + " 带 Sec-Websocket-Version: 13",
                        "13".equals(jvm.header("sec-websocket-version")),
                        "实际 " + jvm.header("sec-websocket-version"));
            }
            if (status != 101 && !v.gorillaReject) {
                check("握手 " + v.name + " 由 chat.go 提前拦下、不带版本头",
                        jvm.header("sec-websocket-version") == null, "实际带上了版本头");
            }
            if (status == 101) {
                check("握手 " + v.name + " 的 accept 值正确",
                        WsLite.acceptKey(FIXED_KEY).equals(jvm.header("sec-websocket-accept")),
                        "实际 " + jvm.header("sec-websocket-accept"));
                check("握手 " + v.name + " 的 101 只有四行（与 gorilla 裸写一致）",
                        jvm.header("date") == null && jvm.header("cache-control") == null,
                        "多了头部: " + jvm.headers);
            }
        }
    }

    private static String render(Variant v, int port) {
        StringBuilder sb = new StringBuilder();
        sb.append(v.method).append(' ').append(v.path).append(" HTTP/1.1\r\n");
        sb.append("Host: 127.0.0.1:").append(port).append("\r\n");
        if (v.connection != null) {
            sb.append("Connection: ").append(v.connection).append("\r\n");
        }
        if (v.upgrade != null) {
            sb.append("Upgrade: ").append(v.upgrade).append("\r\n");
        }
        if (v.version != null) {
            sb.append("Sec-WebSocket-Version: ").append(v.version).append("\r\n");
        }
        if (v.key != null) {
            sb.append("Sec-WebSocket-Key: ").append(v.key).append("\r\n");
        }
        if (v.origin != null) {
            sb.append("Origin: ").append(v.origin.replace("PATH", "127.0.0.1:" + port)).append("\r\n");
        }
        sb.append("\r\n");
        return sb.toString();
    }

    private static Resp request(int port, String request) throws IOException {
        Resp resp = new Resp();
        try (Socket s = new Socket(HOST, port)) {
            s.setSoTimeout(15_000);
            OutputStream out = s.getOutputStream();
            out.write(request.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            resp.statusLine = HttpLite.readLine(in);
            if (resp.statusLine == null) {
                resp.statusLine = "";
            }
            String[] parts = resp.statusLine.split(" ", 3);
            if (parts.length >= 2) {
                resp.status = Integer.parseInt(parts[1]);
            }
            String line;
            while ((line = HttpLite.readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    resp.headers.put(line.substring(0, colon).trim().toLowerCase(java.util.Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }
            String cl = resp.headers.get("content-length");
            if (cl != null) {
                byte[] body = new byte[Integer.parseInt(cl)];
                int got = 0;
                while (got < body.length) {
                    int r = in.read(body, got, body.length - got);
                    if (r < 0) {
                        break;
                    }
                    got += r;
                }
                resp.body = new String(body, 0, got, StandardCharsets.UTF_8);
            } else if (resp.status != 101) {
                // 没有 Content-Length 又没断连的用例（比如对端把连接保持住）：读到静默为止，
                // 不把整个探针卡死，差异交给比对环节报出来
                s.setSoTimeout(1_500);
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                try {
                    int v;
                    while ((v = in.read()) >= 0) {
                        buf.write(v);
                    }
                } catch (java.net.SocketTimeoutException ignored) {
                    // 对端不再发东西，keep-alive 空闲
                }
                resp.body = buf.toString(StandardCharsets.UTF_8);
            }
        }
        return resp;
    }

    // ---- 用例 3：非法帧矩阵 ----

    private static final class Abuse {
        final String name;
        final byte[] frames;
        final String expect;

        Abuse(String name, byte[] frames, String expect) {
            this.name = name;
            this.frames = frames;
            this.expect = expect;
        }
    }

    private void abuseMatrix(int jvmPort, Go sink) throws Exception {
        List<Abuse> cases = new ArrayList<>();
        cases.add(new Abuse("客户端帧未掩码",
                concat(craft(0x81, 0, 5, null, ascii("hello"))), "close:1002:bad MASK"));
        cases.add(new Abuse("RSV1 置位",
                concat(craft(0xC1, 0, 5, MASK, ascii("hello"))), "close:1002:RSV1 set"));
        cases.add(new Abuse("RSV2 与 RSV3 置位",
                concat(craft(0x31, 0, 5, MASK, ascii("hello"))), "close:1002:RSV2 set, RSV3 set"));
        cases.add(new Abuse("未知 opcode 3",
                concat(craft(0x83, 0, 5, MASK, ascii("hello"))), "close:1002:bad opcode 3"));
        cases.add(new Abuse("控制帧 FIN 未置",
                concat(craft(0x09, 0, 0, MASK, new byte[0])), "close:1002:FIN not set on control"));
        cases.add(new Abuse("控制帧长度超过 125",
                concat(craft(0x89, 1, 200, MASK, payload(200))), "close:1002:len > 125 for control"));
        cases.add(new Abuse("没有起始帧的 continuation",
                concat(craft(0x80, 0, 5, MASK, ascii("hello"))), "close:1002:continuation after FIN"));
        cases.add(new Abuse("分片未完又来数据帧",
                concat(craft(0x01, 0, 2, MASK, ascii("ab")), craft(0x81, 0, 2, MASK, ascii("cd"))),
                "close:1002:data before FIN"));
        cases.add(new Abuse("长度用 16 位形式但可短编码",
                concat(craft(0x81, 1, 5, MASK, ascii("hello"))), "silent"));
        cases.add(new Abuse("close 载荷只有 1 字节",
                concat(craft(0x88, 0, 1, MASK, new byte[] {0x03})), "close:1005:"));
        cases.add(new Abuse("close 载荷为空",
                concat(craft(0x88, 0, 0, MASK, new byte[0])), "close:1005:"));
        cases.add(new Abuse("close 状态码 1004 非法",
                concat(craft(0x88, 0, 2, MASK, WsLite.formatClose(1004, ""))), "close:1002:bad close code 1004"));
        cases.add(new Abuse("close 状态码 999 非法",
                concat(craft(0x88, 0, 2, MASK, WsLite.formatClose(999, ""))), "close:1002:bad close code 999"));
        cases.add(new Abuse("close reason 非 UTF-8",
                concat(craft(0x88, 0, 3, MASK, new byte[] {0x03, (byte) 0xE8, (byte) 0xFF})),
                "close:1002:invalid utf8 payload in close frame"));
        cases.add(new Abuse("64 位长度最高位为 1",
                concat(craft(0x81, 2, Long.MIN_VALUE, MASK, new byte[0])), "readerr"));
        cases.add(new Abuse("声明 17000 字节超过读上限",
                // 只发帧头声明 17000 字节（>16 KB 读上限），载荷一个字节都不发：两端都会在读完帧头后
                // 立即发 1009 并断连。若把载荷一并发出，服务端关连接时接收缓冲里还有未读数据，
                // Windows 的 TCP 会回 RST 把刚发出的 1009 帧吞掉（在 gorilla 那一侧实测就是 readerr）
                concat(craft(0x81, 1, 17000, MASK, new byte[0])), "close:1009:"));

        for (Abuse a : cases) {
            String viaGo = observeGo(sink.port, a.frames);
            String viaJvm = observeJvm(jvmPort, a.frames);
            check("非法帧 " + a.name + " 两端表现一致", viaGo.equals(viaJvm),
                    "go=" + viaGo + " java=" + viaJvm);
            check("非法帧 " + a.name + " 符合 gorilla 语义", viaJvm.equals(a.expect),
                    "期望 " + a.expect + "，实际 " + viaJvm);
        }
    }

    /** 打 gorilla 服务端：握手成功后原样发出非法字节，看它回声什么 */
    private String observeGo(int port, byte[] frames) throws Exception {
        WsLite.Conn conn = WsLite.dial(HOST, port, "/ws/chat");
        startPump(conn);
        try {
            conn.writeRaw(frames);
            return observe(conn, SILENCE_MS);
        } finally {
            conn.close();
        }
    }

    /** 打本实现服务端：同样的字节，看同样的观察结果 */
    private String observeJvm(int port, byte[] frames) throws Exception {
        serverLog = new ArrayList<>();
        serverDone = new CountDownLatch(1);
        WsLite.Conn conn = WsLite.dial(HOST, port, "/ws/chat?script=" + encode("sink:" + SINK_MS));
        startPump(conn);
        try {
            conn.writeRaw(frames);
            return observe(conn, SILENCE_MS);
        } finally {
            conn.close();
            awaitServer();
        }
    }

    // ---- 服务端（本实现一侧）----

    private void serveChat(HttpLite.Request request, HttpLite.Response response) throws IOException {
        if (!"/ws/chat".equals(request.path())) {
            response.status(404);
            response.header("Content-Type", "text/plain; charset=utf-8");
            response.header("X-Content-Type-Options", "nosniff");
            plainBody(response, "404 page not found");
            return;
        }
        // 以下四段照 internal/chat/chat.go 的 ServeWebSocket 顺序
        response.header("Cache-Control", "no-store");
        if (!"GET".equals(request.method)) {
            plainText(response, 405, "消息连接仅支持 GET");
            return;
        }
        if ("1".equals(request.queryParam("closed"))) {
            plainText(response, 403, "主程序尚未打开消息");
            return;
        }
        Integer reject = WsLite.handshakeStatus(request, WsLite.chatSameOrigin(request));
        if (reject != null) {
            // gorilla returnError：先置 Sec-Websocket-Version，再由 http.Error 写 StatusText
            response.header("Sec-Websocket-Version", "13");
            plainText(response, reject, HttpProto.reason(reject));
            return;
        }
        WsLite.Conn conn = WsLite.accept(response.hijack(), WsLite.challengeKey(request));
        conn.readLimit = 16 * 1024; // chat.go: c.conn.SetReadLimit(16 * 1024)
        startPump(conn);
        List<String> log = serverLog;
        CountDownLatch done = serverDone;
        String script = encodeDecode(request.queryParam("script"));
        Thread worker = new Thread(() -> {
            try {
                runScript(conn, script, log);
            } catch (RuntimeException e) {
                log.add("FAIL 服务端脚本异常 -> " + e);
            } finally {
                conn.close();
                done.countDown();
            }
        }, "wsprobe-server-script");
        worker.setDaemon(true);
        worker.start();
    }

    private static void plainText(HttpLite.Response response, int status, String body) throws IOException {
        response.status(status);
        response.header("Content-Type", "text/plain; charset=utf-8");
        response.header("X-Content-Type-Options", "nosniff");
        plainBody(response, body);
    }

    /** net/http 的 http.Error 会把实体长度直接声称为 Content-Length（小实体不需要 chunked） */
    private static void plainBody(HttpLite.Response response, String body) throws IOException {
        byte[] bytes = (body + "\n").getBytes(StandardCharsets.UTF_8);
        response.header("Content-Length", String.valueOf(bytes.length));
        response.write(bytes);
    }

    // ---- 脚本引擎（与 wsclient 的 -script 同名同义）----

    private void runScript(WsLite.Conn c, String script, List<String> log) {
        if (script == null || script.isEmpty()) {
            script = "sink:" + SINK_MS;
        }
        for (String step : script.split(";")) {
            String s = step.trim();
            if (s.isEmpty()) {
                continue;
            }
            try {
                exec(c, s);
                log.add("OK " + s);
            } catch (Exception e) {
                log.add("FAIL " + s + " -> " + reason(e));
                return;
            }
        }
    }

    private static String reason(Exception e) {
        if (e instanceof WsLite.CloseSignal) {
            return "close " + ((WsLite.CloseSignal) e).code;
        }
        String m = e.getMessage();
        return (m == null || m.isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    private void exec(WsLite.Conn c, String step) throws Exception {
        String[] p = step.split(":", -1);
        String verb = p[0].trim();
        String a1 = p.length > 1 ? p[1].trim() : "";
        String rest = p.length > 2 ? String.join(":", Arrays.copyOfRange(p, 2, p.length)) : null;
        switch (verb) {
            case "send-text" -> c.sendText(new String(payload(Integer.parseInt(a1)), StandardCharsets.US_ASCII));
            case "send-bin" -> c.sendBinary(payload(Integer.parseInt(a1)));
            case "send-frag" -> {
                byte[][] parts = thirds(Integer.parseInt(a1));
                c.sendFragmented(WsLite.OP_TEXT, parts);
            }
            case "send-frag-ping" -> {
                byte[][] parts = thirds(Integer.parseInt(a1));
                c.writeFrame(WsLite.OP_TEXT, parts[0], false);
                c.sendPing(ascii("mid"));
                c.writeFrame(WsLite.OP_CONT, parts[1], false);
                c.writeFrame(WsLite.OP_CONT, parts[2], true);
            }
            case "send-ping" -> c.sendPing(payload(Integer.parseInt(a1)));
            case "send-pong" -> c.sendPong(payload(Integer.parseInt(a1)));
            case "send-close" -> c.sendClose(Integer.parseInt(a1), rest == null ? "" : rest);
            case "rawsend" -> c.writeRaw(hex(a1));
            case "limit" -> c.readLimit = Long.parseLong(a1);
            case "expect-text" -> expectData(c, "text", Integer.parseInt(a1));
            case "expect-bin" -> expectData(c, "binary", Integer.parseInt(a1));
            case "expect-frag" -> expectData(c, "text", Integer.parseInt(a1));
            case "expect-ping" -> expectData(c, "ping", -1);
            case "expect-pong" -> expectData(c, "pong", -1);
            case "expect-readerr" -> expectKind(c, "readerr");
            case "expect-close-or-readerr" -> {
                // K-21：对端发完关闭帧立刻断开时，RST 可能把关闭帧吞掉；两种结果都算「守住了读上限」。
                Object[] ev = poll(c, EVENT_WAIT_MS);
                if (!"readerr".equals(ev[0])) {
                    int code = Integer.parseInt(a1);
                    if (!"close".equals(ev[0])) {
                        throw new IOException("期望 close " + code + " 或 readerr，实际收到 " + describeEvent(ev));
                    }
                    if ((Integer) ev[1] != code) {
                        throw new IOException("关闭码期望 " + code + "，实际 " + ev[1] + "（reason=" + ev[2] + "）");
                    }
                }
            }
            case "expect-close" -> {
                Object[] ev = poll(c, EVENT_WAIT_MS);
                int code = Integer.parseInt(a1);
                if (!"close".equals(ev[0])) {
                    throw new IOException("期望 close " + code + "，实际收到 " + describeEvent(ev));
                }
                if ((Integer) ev[1] != code) {
                    throw new IOException("关闭码期望 " + code + "，实际 " + ev[1] + "（reason=" + ev[2] + "）");
                }
                if (rest != null && !rest.equals(ev[2])) {
                    throw new IOException("关闭原因期望 [" + rest + "]，实际 [" + ev[2] + "]");
                }
            }
            case "expect-silence" -> {
                long ms = Long.parseLong(a1);
                Object[] ev = c.events.poll(ms, TimeUnit.MILLISECONDS);
                if (ev != null) {
                    throw new IOException("期望 " + ms + " ms 静默，却收到 " + describeEvent(ev));
                }
            }
            case "sleep" -> Thread.sleep(Long.parseLong(a1));
            case "sink" -> {
                // 连接上的读循环一旦停摆（收到关闭帧或读错误），再等下去也不会有什么可观察的东西
                long end = System.currentTimeMillis() + Long.parseLong(a1);
                boolean alive = true;
                while (alive && System.currentTimeMillis() < end) {
                    Object[] ev = c.events.poll(200, TimeUnit.MILLISECONDS);
                    alive = ev == null || (!"close".equals(ev[0]) && !"readerr".equals(ev[0]));
                }
            }
            default -> throw new IOException("未知动作 " + verb);
        }
    }

    private void expectData(WsLite.Conn c, String kind, int n) throws Exception {
        Object[] ev = poll(c, EVENT_WAIT_MS);
        if (!kind.equals(ev[0])) {
            throw new IOException("期望 " + kind + "，实际收到 " + describeEvent(ev));
        }
        byte[] got = (byte[]) ev[1];
        if (n >= 0 && !Arrays.equals(got, payload(n))) {
            throw new IOException(kind + " 内容不符：长度 " + got.length + "，期望 " + n);
        }
    }

    private void expectKind(WsLite.Conn c, String kind) throws Exception {
        Object[] ev = poll(c, EVENT_WAIT_MS);
        if (!kind.equals(ev[0])) {
            throw new IOException("期望 " + kind + "，实际收到 " + describeEvent(ev));
        }
    }

    private Object[] poll(WsLite.Conn c, long ms) throws IOException {
        try {
            Object[] ev = c.events.poll(ms, TimeUnit.MILLISECONDS);
            if (ev == null) {
                throw new IOException("等待事件超时 " + ms + " ms");
            }
            return ev;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("等待被中断", e);
        }
    }

    private String observe(WsLite.Conn c, long ms) throws InterruptedException {
        Object[] ev = c.events.poll(ms, TimeUnit.MILLISECONDS);
        if (ev == null) {
            return "silent";
        }
        return describeEvent(ev);
    }

    private static String describeEvent(Object[] ev) {
        switch ((String) ev[0]) {
            case "close":
                return "close:" + ev[1] + ":" + ev[2];
            case "text":
                return "text:" + ((byte[]) ev[1]).length;
            case "binary":
                return "binary:" + ((byte[]) ev[1]).length;
            case "ping":
                return "ping:" + ((byte[]) ev[1]).length;
            case "pong":
                return "pong:" + ((byte[]) ev[1]).length;
            default:
                return String.valueOf(ev[0]);
        }
    }

    private static void startPump(WsLite.Conn conn) {
        Thread t = new Thread(conn::pump, "wsprobe-pump");
        t.setDaemon(true);
        t.start();
    }

    // ---- 工具 ----

    private void check(String what, boolean ok, String detail) {
        if (ok) {
            pass++;
        } else {
            problems.add(what + "：" + detail);
        }
    }

    private List<String> awaitServer() throws InterruptedException {
        serverDone.await(20, TimeUnit.SECONDS);
        return serverLog;
    }

    private static String firstFail(List<String> lines) {
        for (String l : lines) {
            if (l.startsWith("FAIL")) {
                return l;
            }
        }
        return null;
    }

    private static String orOk(String fail) {
        return fail == null ? "全部通过" : fail;
    }

    private static String encode(String script) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(script.getBytes(StandardCharsets.UTF_8));
    }

    private static String encodeDecode(String value) {
        if (value == null || value.isEmpty()) {
            return "sink:" + SINK_MS;
        }
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static byte[] payload(int n) {
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) {
            b[i] = (byte) ('a' + i % 26);
        }
        return b;
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[][] thirds(int n) {
        int a = n / 3;
        int b = n / 3;
        int c = n - a - b;
        byte[] all = payload(n);
        return new byte[][] {
                Arrays.copyOfRange(all, 0, a),
                Arrays.copyOfRange(all, a, a + b),
                Arrays.copyOfRange(all, a + b, n)
        };
    }

    private static byte[] craft(int b0, int lenForm, long declared, byte[] mask, byte[] body)
            throws IOException {
        return WsLite.craftFrame(b0, lenForm, declared, mask, body);
    }

    private static byte[] concat(byte[]... chunks) {
        int total = 0;
        for (byte[] c : chunks) {
            total += c.length;
        }
        byte[] out = new byte[total];
        int at = 0;
        for (byte[] c : chunks) {
            System.arraycopy(c, 0, out, at, c.length);
            at += c.length;
        }
        return out;
    }

    private static byte[] hex(String s) {
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    /** 一个 wsclient 子进程 */
    private final class Go implements AutoCloseable {
        private final Process process;
        private final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
        private final Thread reader;
        private int port = -1;

        Go(List<String> argv) throws IOException {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(true);
            pb.directory(work.toFile());
            process = pb.start();
            reader = new Thread(() -> {
                // 逐行读：-serve 模式要先拿到 LISTEN 行才能开连，等进程退出再读全部输出会死锁
                try (java.io.BufferedReader in = new java.io.BufferedReader(
                        new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (!line.isEmpty()) {
                            lines.add(line);
                        }
                    }
                } catch (IOException ignored) {
                    // 进程被销毁时读流报错属正常
                }
            }, "wsprobe-go-out");
            reader.setDaemon(true);
            reader.start();
        }

        int listenPort() throws IOException {
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline) {
                String line;
                try {
                    line = lines.poll(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("等待监听端口被中断", e);
                }
                if (line == null) {
                    continue;
                }
                if (line.startsWith("LISTEN ")) {
                    String addr = line.substring(7).trim();
                    port = Integer.parseInt(addr.substring(addr.lastIndexOf(':') + 1));
                    return port;
                }
                if (line.startsWith("FAIL")) {
                    throw new IOException("wsclient 启动失败: " + line);
                }
            }
            throw new IOException("wsclient 没有报出监听端口");
        }

        /** 等进程结束并返回全部输出（Go 侧的断言结果） */
        List<String> await() throws Exception {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroy();
            }
            reader.join(2_000);
            List<String> all = new ArrayList<>();
            lines.drainTo(all);
            return all;
        }

        @Override
        public void close() {
            process.destroy();
        }
    }
}
