import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A0-2 探针：自写 HTTP 层能否对齐 Go net/http 的可观测行为。
 *
 * 参照物不是手写断言，而是 tools/probe/gohttp（http.FileServer + internal/share/upload.go 同序逻辑）
 * 真实吐出的字节：同一批原始报文体分别打两端，比对状态行、响应头集合与实体。
 * 结论可直接迁到 A2-1..A2-4。
 */
final class HttpProbe {

    private static final int MAX_UPLOAD = 4096;  // PC 版 2 GB 上限的探针替身
    private static final int MAX_MEMORY = 64;    // PC 版 32 MB 内存阈值的探针替身
    private static final long THROTTLE = 40_000; // 限速用例：字节/秒

    private static final Pattern GO_BOUNDARY = Pattern.compile("boundary=[0-9a-zA-Z_]{16,}");

    private final Path work;
    private final String oracleExe;
    private final List<String> failures = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    HttpProbe(Path work, String oracleExe) {
        this.work = work;
        this.oracleExe = oracleExe;
    }

    boolean run() throws Exception {
        Path serve = buildFixtures();
        // 上传目录必须每轮清空：去重产生的 name(N).ext 会计入 JSON，残留会把上一轮带进比对
        for (String name : new String[]{"go-upload", "java-upload", "java-upload2",
                "mp-temp", "mp-temp2", "mp-unit", "mp-unit2", "diff"}) {
            deleteTree(work.resolve(name));
        }
        Process oracle = startOracle(serve, dir("go-upload"));
        HttpLite plain = null;
        HttpLite throttled = null;
        try {
            int goPort = readListenPort(oracle);
            plain = new HttpLite(0, new ProbeServer(serve, dir("java-upload"), MAX_UPLOAD, MAX_MEMORY,
                    7, dir("mp-temp"), 0, 0)::handle);
            throttled = new HttpLite(0, new ProbeServer(serve, dir("java-upload2"), MAX_UPLOAD, MAX_MEMORY,
                    7, dir("mp-temp2"), THROTTLE, THROTTLE)::handle);
            System.out.printf("  参照 go=%d，被测 jvm=%d（不限速）/%d（限速）%n",
                    goPort, plain.port(), throttled.port());
            parity(serve, goPort, plain.port());
            multipartUnitTest();
            interop(plain.port());
            rateLimitCase(goPort, throttled.port());
            tempDirResidue();
        } finally {
            if (plain != null) {
                plain.close();
            }
            if (throttled != null) {
                throttled.close();
            }
            oracle.destroy();
        }
        System.out.println(failures.isEmpty()
                ? "  A0-2 结论: 自写 HTTP 层在 Range/前置条件/HEAD/keep-alive/chunked/multipart 上与 net/http 一致"
                : "  A0-2 结论: 仍有 " + failures.size() + " 处不一致");
        flush();
        return failures.isEmpty();
    }

    private int printedNotes, printedFailures;

    private void flush() {
        for (int i = printedNotes; i < notes.size(); i++) {
            System.out.println("  注: " + notes.get(i));
        }
        printedNotes = notes.size();
        for (int i = printedFailures; i < failures.size(); i++) {
            System.out.println("  失败: " + failures.get(i));
        }
        printedFailures = failures.size();
    }

    // ---- 夹具 ----

    private Path buildFixtures() throws IOException {
        Path root = dir("serve");
        deleteTree(root);
        Files.createDirectories(root.resolve("sub"));
        long base = 1_700_000_000L;
        write(root.resolve("a.txt"), ascii(213), base);
        write(root.resolve("empty.txt"), new byte[0], base + 10);
        write(root.resolve("big.bin"), binary(60_000, 7), base + 20);
        write(root.resolve("data.json"), "{\"k\":\"v\"}".repeat(12).getBytes(StandardCharsets.UTF_8), base + 30);
        write(root.resolve("page.html"), "<html><body>hi</body></html>".getBytes(StandardCharsets.UTF_8), base + 40);
        write(root.resolve("noext_bin"), binary(300, 11), base + 50);
        write(root.resolve("noext_txt"), ascii(300), base + 60);
        write(root.resolve("中文 名.txt"), "你好".getBytes(StandardCharsets.UTF_8), base + 70);
        write(root.resolve("sub/nested.txt"), ascii(50), base + 80);
        return root;
    }

    private void write(Path file, byte[] content, long epochSeconds) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content);
        // 整秒：Last-Modified 只有秒精度，亚秒会引入无意义差异
        Files.setLastModifiedTime(file, FileTime.from(epochSeconds, java.util.concurrent.TimeUnit.SECONDS));
    }

    private static byte[] ascii(int size) {
        byte[] b = new byte[size];
        for (int i = 0; i < size; i++) {
            b[i] = (byte) ('a' + (i % 26));
        }
        return b;
    }

    private static byte[] binary(int size, int seed) {
        byte[] b = new byte[size];
        long state = seed * 6364136223846793005L + 1442695040888963407L;
        for (int i = 0; i < size; i++) {
            state = state * 6364136223846793005L + 1442695040888963407L;
            b[i] = (byte) (state >> 33);
        }
        b[0] = 0;
        return b;
    }

    private Path dir(String name) throws IOException {
        Path p = work.resolve(name);
        Files.createDirectories(p);
        return p;
    }

    private static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        try (var walk = Files.walk(p)) {
            walk.sorted(Comparator.reverseOrder()).forEach(f -> {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException ignored) {
                    // 只为重建夹具，删不掉就留着
                }
            });
        }
    }

    private Process startOracle(Path serve, Path upload) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(oracleExe, "-root", serve.toString(),
                "-upload", upload.toString(), "-maxUpload", Integer.toString(MAX_UPLOAD),
                "-maxMemory", Integer.toString(MAX_MEMORY), "-listen", "127.0.0.1:0");
        pb.redirectError(ProcessBuilder.Redirect.to(work.resolve("oracle-stderr.txt").toFile()));
        return pb.start();
    }

    private static int readListenPort(Process oracle) throws IOException {
        try (InputStream in = oracle.getInputStream()) {
            StringBuilder line = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') {
                    break;
                }
                line.append((char) c);
            }
            String addr = line.toString().trim();
            if (!addr.startsWith("LISTEN ")) {
                throw new IOException("参照服务未输出 LISTEN，实际: " + addr);
            }
            return Integer.parseInt(addr.substring(addr.lastIndexOf(':') + 1));
        }
    }

    // ---- 用例 ----

    record Case(String name, byte[] request, int responses) {
        Case(String name, byte[] request) {
            this(name, request, 1);
        }
    }

    private static byte[] req(String method, String target, String... headers) {
        StringBuilder sb = new StringBuilder();
        sb.append(method).append(' ').append(target).append(" HTTP/1.1\r\n");
        for (String h : headers) {
            sb.append(h).append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] raw(String... lines) {
        // 末尾补上空行，否则请求头没结束标，两端都会读到超时
        return (String.join("\r\n", lines) + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
    }

    private List<Case> cases() throws IOException {
        List<Case> out = new ArrayList<>();
        String future = HttpProto.httpDate(4_102_444_800_000L);
        String past = HttpProto.httpDate(1_000_000_000_000L);
        String fileTime = HttpProto.httpDate(1_700_000_020_000L);
        String staleTime = HttpProto.httpDate(1_600_000_000_000L);

        out.add(new Case("GET 全量", req("GET", "/files/a.txt", "Host: x")));
        out.add(new Case("HEAD", req("HEAD", "/files/a.txt", "Host: x")));
        out.add(new Case("GET 空文件", req("GET", "/files/empty.txt", "Host: x")));
        out.add(new Case("单区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=100-199")));
        out.add(new Case("后缀区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=-50")));
        out.add(new Case("开区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=59990-")));
        out.add(new Case("开区间起点越界", req("GET", "/files/big.bin", "Host: x", "Range: bytes=70000-")));
        out.add(new Case("终点越界", req("GET", "/files/big.bin", "Host: x", "Range: bytes=59990-70000")));
        out.add(new Case("多区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=0-9, 100-109")));
        out.add(new Case("重叠多区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=0-9,5-14")));
        out.add(new Case("畸形区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=abc")));
        out.add(new Case("反序区间", req("GET", "/files/big.bin", "Host: x", "Range: bytes=200-100")));
        out.add(new Case("非 bytes 单位", req("GET", "/files/big.bin", "Host: x", "Range: items=0-9")));
        out.add(new Case("空区间头", req("GET", "/files/big.bin", "Host: x", "Range: bytes=")));
        out.add(new Case("空文件带区间", req("GET", "/files/empty.txt", "Host: x", "Range: bytes=0-10")));
        out.add(new Case("If-Range 日期符", req("GET", "/files/big.bin", "Host: x",
                "Range: bytes=0-9", "If-Range: " + fileTime)));
        out.add(new Case("If-Range 日期不符", req("GET", "/files/big.bin", "Host: x",
                "Range: bytes=0-9", "If-Range: " + staleTime)));
        out.add(new Case("If-Range 假 ETag", req("GET", "/files/big.bin", "Host: x",
                "Range: bytes=0-9", "If-Range: \"deadbeef\"")));
        out.add(new Case("If-None-Match 具体值", req("GET", "/files/a.txt", "Host: x", "If-None-Match: \"deadbeef\"")));
        out.add(new Case("If-None-Match 星号", req("GET", "/files/a.txt", "Host: x", "If-None-Match: *")));
        out.add(new Case("If-None-Match 短路 IMS", req("GET", "/files/a.txt", "Host: x",
                "If-None-Match: \"deadbeef\"", "If-Modified-Since: " + future)));
        out.add(new Case("If-Modified-Since 未来", req("GET", "/files/a.txt", "Host: x",
                "If-Modified-Since: " + future)));
        out.add(new Case("If-Modified-Since 过去", req("GET", "/files/a.txt", "Host: x",
                "If-Modified-Since: " + past)));
        out.add(new Case("If-Match 不符", req("GET", "/files/a.txt", "Host: x", "If-Match: \"deadbeef\"")));
        out.add(new Case("MIME json", req("GET", "/files/data.json", "Host: x")));
        out.add(new Case("MIME html", req("GET", "/files/page.html", "Host: x")));
        out.add(new Case("无扩展名 二进制", req("GET", "/files/noext_bin", "Host: x")));
        out.add(new Case("无扩展名 文本", req("GET", "/files/noext_txt", "Host: x")));
        out.add(new Case("中文名", req("GET", "/files/%E4%B8%AD%E6%96%87%20%E5%90%8D.txt", "Host: x")));
        out.add(new Case("嵌套路径", req("GET", "/files/sub/nested.txt", "Host: x")));
        out.add(new Case("目录重定向", req("GET", "/files/sub", "Host: x")));
        out.add(new Case("目录列表", req("GET", "/files/sub/", "Host: x")));
        out.add(new Case("不存在", req("GET", "/files/nope.txt", "Host: x")));
        out.add(new Case("穿越", req("GET", "/files/../secret.txt", "Host: x")));
        out.add(new Case("编码穿越", req("GET", "/files/%2e%2e/secret.txt", "Host: x")));
        out.add(new Case("双斜杠", req("GET", "/files//big.bin", "Host: x")));
        out.add(new Case("chunked 响应", req("GET", "/chunked", "Host: x")));
        out.add(new Case("HTTP/1.0", raw("GET /files/a.txt HTTP/1.0", "Host: x", "")));
        out.add(new Case("无 Host 的 1.0", raw("GET /files/a.txt HTTP/1.0", "")));
        out.add(new Case("非法方法名", req("GET", "/files/a.txt", "Host: x", "X Odd: 1")));
        out.add(new Case("不支持的方法", req("TRACE", "/files/a.txt", "Host: x")));

        // keep-alive：一条连接上连发三个请求
        String one = "GET /files/a.txt HTTP/1.1\r\nHost: x\r\n\r\n";
        out.add(new Case("keep-alive 三连发",
                (one + one + one).getBytes(StandardCharsets.ISO_8859_1), 3));

        // 回显：定长体与 chunked 请求体
        out.add(new Case("定长请求体", join(req("POST", "/echo", "Host: x", "Content-Length: 5"),
                "hello".getBytes(StandardCharsets.UTF_8))));
        byte[] chunkedBody = ("5\r\nhello\r\n7\r\n, world\r\n0\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1);
        out.add(new Case("chunked 请求体", join(req("POST", "/echo", "Host: x",
                "Content-Length: " + chunkedBody.length), chunkedBody)));

        // 上传：覆盖去重、HTML 转义、路径型文件名、空文件名、超限
        String b = "----CyProbeBoundary";
        out.add(new Case("上传 同名去重", upload(b,
                part(b, "file", "dup.txt", ascii(30)),
                part(b, "file", "dup.txt", ascii(31)))));
        out.add(new Case("上传 尖括号与与号", upload(b,
                part(b, "file", "a<b>&c.txt", ascii(10)))));
        out.add(new Case("上传 反斜杠路径名", upload(b,
                part(b, "file", "C:\\dir\\sub\\name.txt", ascii(11)))));
        out.add(new Case("上传 斜杠路径名", upload(b,
                part(b, "file", "a/b/c/name.txt", ascii(12)))));
        out.add(new Case("上传 空文件名", upload(b,
                part(b, "file", "", ascii(13)))));
        out.add(new Case("上传 只有普通字段", upload(b,
                part(b, "note", null, "hello".getBytes(StandardCharsets.UTF_8)))));
        out.add(new Case("上传 字段名不是 file", upload(b,
                part(b, "upload", "x.txt", ascii(14)))));
        out.add(new Case("上传 rfc5987 名", rawUpload(b,
                "Content-Disposition: form-data; name=\"file\"; filename=\"fallback.txt\""
                        + "; filename*=utf-8''%E4%B8%AD%E6%96%87.txt",
                ascii(15))));
        out.add(new Case("上传 超上限", oversized(b, 5000)));
        out.add(new Case("上传 非 multipart", join(req("POST", "/upload", "Host: x",
                "Content-Type: application/octet-stream", "Content-Length: 4"), "junk".getBytes("UTF-8"))));
        return out;
    }

    private static byte[] part(String boundary, String name, String filename, byte[] content)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MultipartStream.appendPart(out, boundary, name, filename, null, content);
        return out.toByteArray();
    }

    private static byte[] upload(String boundary, byte[]... pieces) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        for (byte[] p : pieces) {
            body.write(p);
        }
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.ISO_8859_1));
        byte[] bytes = body.toByteArray();
        return join(req("POST", "/upload", "Host: x",
                "Content-Type: multipart/form-data; boundary=" + boundary,
                "Content-Length: " + bytes.length), bytes);
    }

    private static byte[] rawUpload(String boundary, String disposition, byte[] content) throws IOException {
        String head = "--" + boundary + "\r\n" + disposition + "\r\n\r\n";
        return upload(boundary, (head + new String(content, StandardCharsets.ISO_8859_1) + "\r\n")
                .getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] oversized(String boundary, int size) throws IOException {
        byte[] body = upload(boundary, bytesPart(boundary, "file", "big.bin", size)).clone();
        return join(req("POST", "/upload", "Host: x",
                "Content-Type: multipart/form-data; boundary=" + boundary,
                "Content-Length: " + body.length), body);
    }

    private static byte[] bytesPart(String boundary, String name, String filename, int size)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MultipartStream.appendPart(out, boundary, name, filename, null, binary(size, 5));
        return out.toByteArray();
    }

    private static byte[] join(byte[] a, byte[] b) {
        return concat(a, b);
    }

    // ---- 比对 ----

    private void parity(Path serve, int goPort, int javaPort) {
        int pass = 0;
        for (Case c : casesList()) {
            Object go = attempt(goPort, c.request(), c.responses());
            Object java = attempt(javaPort, c.request(), c.responses());
            if (go instanceof Exception || java instanceof Exception) {
                // 超限上传这类用例会因服务端提前断连而报错；两端同一异常即同一可观测行为
                if (go instanceof Exception && java instanceof Exception
                        && brief((Exception) go).equals(brief((Exception) java))) {
                    pass++;
                    notes.add(c.name() + " 两端同为 " + brief((Exception) go) + "（归为一致）");
                    System.out.printf("  %-22s 一致 (%s)%n", c.name(), brief((Exception) go));
                    continue;
                }
                failures.add(c.name() + " 收发失败 go=" + brief(go) + " java=" + brief(java));
                continue;
            }
            List<byte[]> goRes = cast(go);
            List<byte[]> javaRes = cast(java);
            if (goRes.size() != javaRes.size()) {
                failures.add(c.name() + " 响应数不同 go=" + goRes.size() + " java=" + javaRes.size());
                continue;
            }
            boolean same = true;
            for (int i = 0; i < goRes.size(); i++) {
                same &= compare(c.name() + (goRes.size() > 1 ? "#" + (i + 1) : ""), goRes.get(i), javaRes.get(i));
            }
            if (same) {
                pass++;
            }
        }
        System.out.printf("  报文比对: %d/%d 用例完全一致%n", pass, casesList().size());
        flush();
    }

    @SuppressWarnings("unchecked")
    private static List<byte[]> cast(Object o) {
        return (List<byte[]>) o;
    }

    /** 异常归类：只看类型与摘要，不带栈，便于判定两端是否以同一种方式结束交互 */
    private static String brief(Object o) {
        if (o instanceof Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        return "ok";
    }

    private static Object attempt(int port, byte[] request, int expect) {
        try {
            return exchange(port, request, expect);
        } catch (Exception e) {
            return e;
        }
    }

    private List<Case> cachedCases;

    private List<Case> casesList() {
        if (cachedCases == null) {
            try {
                cachedCases = cases();
            } catch (IOException e) {
                cachedCases = List.of();
                failures.add("构造用例失败: " + e);
            }
        }
        return cachedCases;
    }

    private boolean compare(String name, byte[] goRaw, byte[] javaRaw) {
        Parsed go = parse(goRaw);
        Parsed java = parse(javaRaw);
        boolean goChunked = go.header("transfer-encoding") != null;
        boolean javaChunked = java.header("transfer-encoding") != null;
        byte[] goRawBody = goChunked ? decode(go.body) : go.body;
        byte[] javaRawBody = javaChunked ? decode(java.body) : java.body;
        byte[] goBody = normalizeOsError(normalizeBoundary(goRawBody, boundaryOf(go.header("content-type"))));
        byte[] javaBody = normalizeOsError(normalizeBoundary(javaRawBody, boundaryOf(java.header("content-type"))));
        // 实体只有 boundary 字面值 / 操作系统错误文本这类不可钉死的部分不同时，
        // Content-Length 不能跳两端比数值，只能各自比「声明长度 == 实际下发字节」
        boolean onlyUnpinnable = !Arrays.equals(goRawBody, javaRawBody) && Arrays.equals(goBody, javaBody);

        List<String> diffs = new ArrayList<>();
        if (onlyUnpinnable) {
            // 实体只差不可钉死的部分时，长度就只能要每端「声明值 == 自身实际下发字节」，
            // 这一条同时守住 store 打包模式的那条硬约束
            declaredMatchesDelivered(go, goRawBody, "go", diffs);
            declaredMatchesDelivered(java, javaRawBody, "java", diffs);
        }
        if (!go.status.equals(java.status)) {
            diffs.add("状态行 go=[" + go.status + "] java=[" + java.status + "]");
        }
        if (goChunked != javaChunked) {
            diffs.add("成帧方式不同 go-chunked=" + goChunked + " java-chunked=" + javaChunked);
        }
        Map<String, String> gh = go.flat();
        Map<String, String> jh = java.flat();
        for (Map.Entry<String, String> e : gh.entrySet()) {
            String key = e.getKey();
            if (skipHeader(key) || (onlyUnpinnable && key.equals("content-length"))) {
                continue;
            }
            String other = jh.get(key);
            if (other == null) {
                diffs.add("缺少响应头 " + key + "=" + e.getValue());
            } else if (!norm(key, other).equals(norm(key, e.getValue()))) {
                diffs.add("响应头 " + key + " go=[" + e.getValue() + "] java=[" + other + "]");
            }
        }
        for (Map.Entry<String, String> e : jh.entrySet()) {
            if (!skipHeader(e.getKey()) && !(onlyUnpinnable && e.getKey().equals("content-length"))
                    && !gh.containsKey(e.getKey())) {
                diffs.add("多出响应头 " + e.getKey() + "=" + e.getValue());
            }
        }
        if (!Arrays.equals(goBody, javaBody)) {
            diffs.add("实体不一致 go=" + goBody.length + " java=" + javaBody.length
                    + " 首个差异 @" + firstDiff(goBody, javaBody) + " go=" + peek(goBody)
                    + " java=" + peek(javaBody));
        }
        if (diffs.isEmpty()) {
            System.out.printf("  %-22s 一致 (%d 字节)%n", name, goBody.length);
            return true;
        }
        dump(name, goRaw, javaRaw);
        failures.add(name + " -> " + String.join("; ", diffs));
        return false;
    }

    private static void declaredMatchesDelivered(Parsed p, byte[] delivered, String side, List<String> diffs) {
        String cl = p.header("content-length");
        if (cl == null || !cl.trim().equals(Integer.toString(delivered.length))) {
            diffs.add(side + " 声明 Content-Length=[" + cl + "] 实得 " + delivered.length + " 字节");
        }
    }

    /** 失败时把两端原始报文落盘，便于把「猜 Go 的行为」变成「看 Go 发了什么」 */
    private void dump(String name, byte[] go, byte[] java) {
        try {
            Path dir = work.resolve("diff");
            Files.createDirectories(dir);
            // 只洗掉 Windows 非法字符：用例名里的中文是定位线索，不能替成下划线
            String safe = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            Files.write(dir.resolve(safe + ".go.bin"), go);
            Files.write(dir.resolve(safe + ".java.bin"), java);
        } catch (IOException ignored) {
            // 只是排障辅助，写不下就算了
        }
    }

    /** 从 Content-Type 里取 boundary 参数 */
    private static String boundaryOf(String contentType) {
        if (contentType == null) {
            return null;
        }
        int at = contentType.toLowerCase(Locale.ROOT).indexOf("boundary=");
        if (at < 0) {
            return null;
        }
        String v = contentType.substring(at + "boundary=".length()).trim();
        int end = v.indexOf(';');
        return end < 0 ? v : v.substring(0, end).trim();
    }

    /** 多区间实体的 boundary 在 Go 侧是随机的，只能比结构不能比字面值 */
    private static byte[] normalizeBoundary(byte[] body, String boundary) {
        if (boundary == null || boundary.isEmpty()) {
            return body;
        }
        String text = new String(body, StandardCharsets.ISO_8859_1);
        String[] pieces = text.split(java.util.regex.Pattern.quote(boundary), -1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pieces.length; i++) {
            if (i > 0) {
                sb.append("<<BOUNDARY>>");
            }
            sb.append(pieces[i]);
        }
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /**
     * 上传失败项里的「（操作系统错误文本）」归一：PC 版直接 fmt.Sprintf("%s（%v）", base, err)，
     * Go 的 err 带绝对路径，JVM 的 WindowsException 带另一套描述，逐字节对齐既不可能也不必要；
     * 契约只钉「哪个文件名失败」。（另记：PC 版会把服务端绝对路径泄进 HTTP 响应，见 K-18。）
     * 实体是按 ISO-8859-1 逐字节展开的，所以全角括号要按其 UTF-8 字节序列写，不能直写括号字符。
     */
    private static final String FULL_LP = "\u00ef\u00bc\u0088";
    private static final String FULL_RP = "\u00ef\u00bc\u0089";
    private static final Pattern OS_ERROR = Pattern.compile(FULL_LP + "[^\"]*?" + FULL_RP);

    private static byte[] normalizeOsError(byte[] body) {
        String text = new String(body, StandardCharsets.ISO_8859_1);
        if (!OS_ERROR.matcher(text).find()) {
            return body;
        }
        return OS_ERROR.matcher(text).replaceAll(FULL_LP + "OS-ERROR" + FULL_RP)
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String peek(byte[] body) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(12, body.length); i++) {
            sb.append(String.format("%02x", body[i]));
        }
        return sb.toString();
    }

    private static boolean skipHeader(String name) {
        // Date 恒不同；Connection 是 keep-alive 策略而非语义；Server 与 Go 版本绑定
        return name.equals("date") || name.equals("connection") || name.equals("server");
    }

    private static String norm(String name, String value) {
        return GO_BOUNDARY.matcher(value).replaceAll("boundary=BOUNDARY");
    }

    record Parsed(String status, List<String[]> headers, byte[] body) {
        String header(String name) {
            for (String[] h : headers) {
                if (h[0].equals(name)) {
                    return h[1];
                }
            }
            return null;
        }

        Map<String, String> flat() {
            Map<String, String> m = new LinkedHashMap<>();
            for (String[] h : headers) {
                m.merge(h[0], h[1], (a, b) -> a + "," + b);
            }
            return m;
        }
    }

    static Parsed parse(byte[] raw) {
        int sep = indexOf(raw, new byte[]{'\r', '\n', '\r', '\n'}, 0);
        int headEnd = sep >= 0 ? sep : raw.length;
        String head = new String(raw, 0, headEnd, StandardCharsets.ISO_8859_1);
        String[] lines = head.split("\r\n");
        List<String[]> headers = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) {
                headers.add(new String[]{lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim()});
            }
        }
        byte[] body = sep >= 0 ? Arrays.copyOfRange(raw, sep + 4, raw.length) : new byte[0];
        return new Parsed(lines.length == 0 ? "" : lines[0], headers, body);
    }

    static int indexOf(byte[] data, byte[] needle, int from) {
        outer:
        for (int i = from; i + needle.length <= data.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    static byte[] decode(byte[] chunkedBody) {
        try {
            return ChunkDecoder.decode(new java.io.ByteArrayInputStream(chunkedBody));
        } catch (IOException e) {
            return new byte[0];
        }
    }

    static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    static int firstDiff(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            if (a[i] != b[i]) {
                return i;
            }
        }
        return n;
    }

    // ---- 原始收发：保留完整成帧字节 ----

    static List<byte[]> exchange(int port, byte[] request, int expect) throws IOException {
        List<byte[]> out = new ArrayList<>();
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(20_000);
            s.getOutputStream().write(request);
            s.getOutputStream().flush();
            Tee in = new Tee(s.getInputStream());
            while (out.size() < expect) {
                byte[] resp = readResponse(in);
                if (resp == null) {
                    break;
                }
                out.add(resp);
            }
        }
        if (out.isEmpty()) {
            throw new IOException("未收到响应");
        }
        return out;
    }

    /** 把每次实际读到的字节同时记进总账，便于按响应边界切片 */
    private static final class Tee extends InputStream {
        private final InputStream in;
        private final ByteArrayOutputStream all = new ByteArrayOutputStream();

        Tee(InputStream in) {
            this.in = in;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0) {
                all.write(b);
            }
            return b;
        }

        int mark() {
            return all.size();
        }

        byte[] since(int mark) {
            byte[] buf = all.toByteArray();
            return Arrays.copyOfRange(buf, mark, buf.length);
        }
    }

    private static byte[] readResponse(Tee in) throws IOException {
        int start = in.mark();
        List<String> lines = new ArrayList<>();
        while (true) {
            String line = readLine(in);
            if (line == null) {
                return lines.isEmpty() ? null : in.since(start);
            }
            if (line.isEmpty()) {
                break;
            }
            lines.add(line);
        }
        if (lines.size() < 2) {
            return in.since(start);
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.size(); i++) {
            int colon = lines.get(i).indexOf(':');
            if (colon > 0) {
                headers.put(lines.get(i).substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines.get(i).substring(colon + 1).trim());
            }
        }
        int status = Integer.parseInt(lines.get(0).split(" ")[1]);
        String te = headers.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.ROOT).contains("chunked")) {
            ChunkDecoder.drain(in);
            return in.since(start);
        }
        String cl = headers.get("content-length");
        if (cl != null) {
            in.readNBytes(Integer.parseInt(cl.trim()));
            return in.since(start);
        }
        if (status == 304 || status == 204 || status < 200) {
            return in.since(start);
        }
        // 无 Content-Length 且非 chunked：以断连为界
        byte[] buf = new byte[8192];
        while (in.read(buf) > 0) {
            // 读到 EOF
        }
        return in.since(start);
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                String s = line.toString(StandardCharsets.ISO_8859_1);
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
            if (c != '\r') {
                line.write(c);
            }
        }
        return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
    }

    static final class ChunkDecoder {
        static void drain(InputStream in) throws IOException {
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) {
                    return;
                }
                int semi = sizeLine.indexOf(';');
                long size = Long.parseUnsignedLong((semi < 0 ? sizeLine : sizeLine.substring(0, semi)).trim(), 16);
                if (size == 0) {
                    String trailer;
                    while ((trailer = readLine(in)) != null && !trailer.isEmpty()) {
                        // 跳过 trailer
                    }
                    return;
                }
                in.readNBytes((int) size);
                readLine(in); // 吃掉块尾 CRLF
            }
        }

        static byte[] decode(InputStream in) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) {
                    return out.toByteArray();
                }
                int semi = sizeLine.indexOf(';');
                long size = Long.parseUnsignedLong((semi < 0 ? sizeLine : sizeLine.substring(0, semi)).trim(), 16);
                if (size == 0) {
                    String trailer;
                    while ((trailer = readLine(in)) != null && !trailer.isEmpty()) {
                        // 跳过 trailer
                    }
                    return out.toByteArray();
                }
                out.write(in.readNBytes((int) size));
                readLine(in);
            }
        }
    }

    // ---- 第三方客户端互操作 ----

    /** 用 java.net.http 这个严格实现打一遍自写服务，确认成帧不是「只有自己的客户端能读」 */
    private void interop(int port) {
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        int ok = 0;
        String[] targets = {"/files/a.txt", "/files/big.bin", "/files/data.json", "/chunked", "/files/nope.txt"};
        for (String t : targets) {
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + t));
                if (t.equals("/files/big.bin")) {
                    b.header("Range", "bytes=0-99");
                }
                HttpResponse<byte[]> r = client.send(b.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                if (t.equals("/files/big.bin") && (r.statusCode() != 206 || r.body().length != 100)) {
                    failures.add("interop " + t + " 期望 206/100 字节，实得 " + r.statusCode()
                            + "/" + r.body().length);
                } else if (t.equals("/files/nope.txt") && r.statusCode() != 404) {
                    failures.add("interop " + t + " 期望 404，实得 " + r.statusCode());
                } else {
                    ok++;
                }
            } catch (Exception e) {
                failures.add("interop " + t + " 异常: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }
        System.out.println("  第三方客户端: java.net.http 完成 " + ok + "/" + targets.length + " 个请求");
    }

    // ---- 限速与 Range 共存 ----

    private void rateLimitCase(int goPort, int throttledPort) {
        byte[] range = req("GET", "/files/big.bin", "Host: x", "Range: bytes=0-59999");
        try {
            Parsed go = parse(exchange(goPort, range, 1).get(0));
            long start = System.nanoTime();
            Parsed java = parse(exchange(throttledPort, range, 1).get(0));
            long millis = (System.nanoTime() - start) / 1_000_000L;
            System.out.printf("  限速共存: 60000 字节 @%d B/s 用 %d ms，Content-Range=%s Accept-Ranges=%s%n",
                    THROTTLE, millis, java.header("content-range"), java.header("accept-ranges"));
            if (!Arrays.equals(go.body, java.body)) {
                failures.add("限速下的 Range 实体与参照不一致");
            }
            if (!"bytes 0-59999/60000".equals(java.header("content-range"))
                    || !"bytes".equals(java.header("accept-ranges"))) {
                failures.add("限速破坏了 Range 响应头");
            }
            if (millis < 500) {
                failures.add("限速未生效：" + millis + " ms 内下发 60000 字节（额度 " + THROTTLE + " B/s）");
            }
        } catch (Exception e) {
            failures.add("限速用例异常: " + e);
        }
    }

    // ---- multipart 单元自检：boundary 落在任意切分位置 ----

    private void multipartUnitTest() throws IOException {
        String boundary = "----CyProbeBoundary";
        byte[] big = binary(300, 3);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        MultipartStream.appendPart(body, boundary, "note", null, null,
                "hello".getBytes(StandardCharsets.UTF_8));
        MultipartStream.appendPart(body, boundary, "file", "中文 名.txt", null, big);
        MultipartStream.appendPart(body, boundary, "file", "a<b>&c.txt", null, ascii(70));
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.ISO_8859_1));
        byte[] bytes = body.toByteArray();

        List<MultipartStream.Part> reference = null;
        int splits = 0;
        for (int chunk : new int[]{1, 2, 3, 5, 7, 13, 64, 4096}) {
            List<MultipartStream.Part> parts =
                    MultipartStream.parseAll(bytes, boundary, chunk, MAX_MEMORY, 1L << 20, dir("mp-unit"));
            if (reference == null) {
                reference = parts;
                if (parts.size() != 3) {
                    failures.add("multipart 分片数 " + parts.size() + " != 3");
                    return;
                }
                if (!Arrays.equals(parts.get(1).bytes(), big)) {
                    failures.add("multipart 第 2 片内容与原字节不一致");
                }
                if (!"中文 名.txt".equals(parts.get(1).filename)) {
                    failures.add("multipart 文件名解码错误: " + parts.get(1).filename);
                }
                if (!"note".equals(parts.get(0).name) || !parts.get(0).filename.isEmpty()) {
                    failures.add("multipart 普通字段被误判为文件");
                }
                continue;
            }
            splits++;
            if (parts.size() != reference.size()) {
                failures.add("readChunk=" + chunk + " 分片数 " + parts.size() + " != " + reference.size());
                continue;
            }
            for (int i = 0; i < parts.size(); i++) {
                if (!Arrays.equals(parts.get(i).bytes(), reference.get(i).bytes())) {
                    failures.add("readChunk=" + chunk + " 第 " + i + " 片内容随切分位置变化");
                }
            }
        }
        if (reference != null && reference.stream().noneMatch(MultipartStream.Part::spilled)) {
            failures.add("maxMemory=" + MAX_MEMORY + " 时未触发临时文件分支");
        }
        // 缺少结束段必须报错，不能把残体当成内容
        try {
            MultipartStream.parseAll(Arrays.copyOf(bytes, bytes.length - 8), boundary, 3,
                    MAX_MEMORY, 1L << 20, dir("mp-unit2"));
            failures.add("缺少结束 boundary 却未报错");
        } catch (IOException expected) {
            System.out.printf("  multipart 单元: %d 种切分位置结果一致，临时文件分支已触发，缺结束段能报错%n",
                    splits + 1);
        }
    }

    /** 对齐 PC 版「上传后临时目录无残留」 */
    private void tempDirResidue() throws IOException {
        for (String name : new String[]{"mp-temp", "mp-temp2"}) {
            Path p = work.resolve(name);
            if (!Files.exists(p)) {
                continue;
            }
            try (var list = Files.list(p)) {
                long left = list.count();
                if (left > 0) {
                    failures.add(name + " 残留 " + left + " 个临时文件");
                }
            }
        }
        System.out.println("  临时目录: 检查完毕");
    }
}
