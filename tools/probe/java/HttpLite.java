import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 自写最小 HTTP/1.1 服务端（A0-2 探针的被测方，同时是 A2-1 Kotlin 版的形状参照）。
 *
 * 刻意不用 java.net.http / com.sun.net.httpserver：探针要证明的正是「自己守住 accept 循环、
 * 报文解析、成帧、keep-alive」这条路可行，用现成实现就等于没测。
 *
 * 必须自己守住的安全边界（Go 的 net/http 白捡的，这里一个都不能省）：
 *   - 请求行/头部长度与条数上限，防内存放大
 *   - 只接受 HTTP/1.x，版本异常降级为 1.0 语义（不发 chunked，改用断连收尾）
 *   - Content-Length 非数字/负数 → 400；Transfer-Encoding 未知编码 → 400 并断连
 *   - 响应体超长或不足 → 直接断连，不把不一致的成帧留给客户端猜
 */
final class HttpLite implements AutoCloseable {

    static final int MAX_HEADER_BYTES = 64 * 1024;
    static final int MAX_HEADER_LINES = 100;
    static final int SOCKET_TIMEOUT_MS = 20_000;

    interface Handler {
        void handle(Request request, Response response) throws Exception;
    }

    private final ServerSocket listener;
    private final ExecutorService pool;
    private final Thread acceptor;
    private final AtomicInteger connections = new AtomicInteger();

    HttpLite(int port, Handler handler) throws IOException {
        listener = new ServerSocket();
        listener.bind(new InetSocketAddress("127.0.0.1", port));
        pool = Executors.newFixedThreadPool(8, r -> {
            Thread t = new Thread(r, "httplite-worker");
            t.setDaemon(true);
            return t;
        });
        acceptor = new Thread(() -> acceptLoop(handler), "httplite-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    int port() {
        return listener.getLocalPort();
    }

    int connections() {
        return connections.get();
    }

    private void acceptLoop(Handler handler) {
        while (!listener.isClosed()) {
            try {
                Socket socket = listener.accept();
                connections.incrementAndGet();
                pool.execute(() -> serve(socket, handler));
            } catch (IOException e) {
                return; // listener 已关闭
            }
        }
    }

    @Override
    public void close() {
        try {
            listener.close();
        } catch (IOException ignored) {
            // 关闭即止
        }
        pool.shutdownNow();
    }

    /** 一条连接上顺序处理多个请求，直到 keep-alive 结束或出错 */
    private void serve(Socket socket, Handler handler) {
        // 接管（hijack）后的连接归处理器所有，与 net/http 一致：这里不能替它关
        boolean handedOff = false;
        Socket s = socket;
        try {
            s.setSoTimeout(SOCKET_TIMEOUT_MS);
            InputStream raw = new java.io.BufferedInputStream(s.getInputStream(), 16 * 1024);
            OutputStream out = new java.io.BufferedOutputStream(s.getOutputStream(), 16 * 1024);
            while (true) {
                Request request;
                try {
                    request = readRequest(raw);
                } catch (ProtocolException e) {
                    // net/http 在解析阶段失败的响应没有 Date、没有 Content-Length，
                    // 实体就是状态行文本本身，靠断连收尾
                    Response bad = new Response(out, new Request("GET", "/", "HTTP/1.1", Map.of()));
                    bad.status(400);
                    String reason = e.reason == null ? "Bad Request" : "Bad Request: " + e.reason;
                    bad.reason(reason);
                    bad.header("Content-Type", "text/plain; charset=utf-8");
                    bad.closeAfter = true;
                    bad.writeCloseDelimited(("400 " + reason).getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    return;
                }
                if (request == null) {
                    return;
                }
                Response response = new Response(out, request);
                response.raw = raw;
                response.rawOut = out;
                response.socket = s;
                boolean keepAlive = request.keepAlive();
                try {
                    handler.handle(request, response);
                } catch (ProtocolException e) {
                    // 处理器里才发现报文不合法，同样按 net/http 的裸 400 收尾
                    response.status(400);
                    String reason = e.reason == null ? "Bad Request" : "Bad Request: " + e.reason;
                    response.reason(reason);
                    response.header("Content-Type", "text/plain; charset=utf-8");
                    response.closeAfter = true;
                    response.writeCloseDelimited(("400 " + reason).getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) {
                    if (!response.committed()) {
                        response.status(500);
                        response.header("Content-Type", "text/plain; charset=utf-8");
                        response.write(("internal error: " + e.getMessage())
                                .getBytes(StandardCharsets.UTF_8));
                    }
                }
                response.finish();
                if (response.hijacked) {
                    // 已升级成别的协议（WebSocket），成帧与关闭都交给它自己
                    out.flush();
                    handedOff = true;
                    return;
                }
                if (response.abort) {
                    // 复刻 net/http：处理器提前返回且不读尽请求体时，内核接收缓冲里留着未读数据，
                    // close 会触发 RST，客户端可能连刚发出的响应都收不到（见 K-19）
                    out.flush();
                    s.setSoLinger(true, 0);
                    return;
                }
                drain(request);
                out.flush();
                if (!keepAlive || response.closeAfter) {
                    return;
                }
            }
        } catch (IOException ignored) {
            // 客户端断连、超时都属正常收尾
        } finally {
            if (!handedOff) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // 收尾关不掉就算了
                }
            }
        }
    }

    /** 请求体未被处理器读尽时必须排空，否则残字节会被当成下一个请求 */
    private static void drain(Request request) throws IOException {
        if (request.body instanceof LimitedStream limited) {
            limited.drain();
        } else if (request.body instanceof ChunkedStream chunked) {
            chunked.drain();
        }
    }

    // ---- 请求解析 ----

    static Request readRequest(InputStream in) throws IOException {
        String line = readLine(in);
        if (line == null || line.isEmpty()) {
            return null; // 连接空闲关闭
        }
        String[] parts = line.split(" ", 3);
        if (parts.length < 3 || parts[2].indexOf('/') < 0) {
            throw new ProtocolException("bad request line: " + line);
        }
        // 版本串整段保留为 "HTTP/1.1"，与 net/http 的 Request.Proto 一致
        String version = parts[2];
        if (!version.equals("HTTP/1.1") && !version.equals("HTTP/1.0")) {
            throw new ProtocolException("bad http version: " + parts[2]);
        }

        Map<String, List<String>> headers = new LinkedHashMap<>();
        int bytes = line.length() + 2;
        int lines = 0;
        while (true) {
            String h = readLine(in);
            if (h == null) {
                throw new EOFException("closed during headers");
            }
            bytes += h.length() + 2;
            if (bytes > MAX_HEADER_BYTES || ++lines > MAX_HEADER_LINES) {
                throw new ProtocolException("header too large");
            }
            if (h.isEmpty()) {
                break;
            }
            int colon = h.indexOf(':');
            if (colon <= 0) {
                throw new ProtocolException("bad header line: " + h);
            }
            String name = h.substring(0, colon);
            if (!isToken(name)) {
                // net/http 的 readRequest：头部名不是 token 直接 400 "invalid header name"
                ProtocolException e = new ProtocolException("invalid header name");
                e.reason = "invalid header name";
                throw e;
            }
            String value = trimSpace(h.substring(colon + 1));
            headers.computeIfAbsent(name.toLowerCase(java.util.Locale.ROOT), k -> new ArrayList<>()).add(value);
        }

        Request request = new Request(parts[0], parts[1], version, headers);
        request.keepAlive = version.equals("HTTP/1.1")
                ? !hasToken(headers.get("connection"), "close")
                : hasToken(headers.get("connection"), "keep-alive");

        String te = String.join(",", headers.getOrDefault("transfer-encoding", List.of()));
        if (!te.isEmpty()) {
            for (String token : te.split(",")) {
                String t = trimSpace(token).toLowerCase(java.util.Locale.ROOT);
                if (!t.equals("chunked")) {
                    throw new ProtocolException("unsupported transfer-encoding: " + t);
                }
            }
            te = "chunked";
        }
        request.transferEncoding = te;

        String cl = headers.containsKey("content-length") ? headers.get("content-length").get(0) : null;
        if (cl != null) {
            try {
                request.contentLength = Long.parseLong(trimSpace(cl));
            } catch (NumberFormatException e) {
                throw new ProtocolException("bad content-length: " + cl);
            }
            if (request.contentLength < 0) {
                throw new ProtocolException("negative content-length");
            }
        }
        if ("chunked".equals(te)) {
            request.body = new ChunkedStream(in);
        } else if (request.contentLength >= 0) {
            request.body = new LimitedStream(in, request.contentLength);
        } else {
            request.contentLength = -1;
            request.body = new LimitedStream(in, 0);
        }
        return request;
    }

    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
        int c, seen = 0;
        while ((c = in.read()) >= 0) {
            seen++;
            if (seen > MAX_HEADER_BYTES) {
                throw new ProtocolException("line too long");
            }
            if (c == '\n') {
                // 允许裸 LF（宽松），但 CRLF 是标准
                return buf.toString(StandardCharsets.ISO_8859_1);
            }
            if (c == '\r') {
                in.mark(1);
                if (in.read() != '\n') {
                    in.reset();
                }
                return buf.toString(StandardCharsets.ISO_8859_1);
            }
            buf.write(c);
        }
        return seen == 0 ? null : buf.toString(StandardCharsets.ISO_8859_1);
    }

    static boolean hasToken(List<String> values, String token) {
        if (values == null) {
            return false;
        }
        for (String v : values) {
            for (String part : v.split(",")) {
                if (trimSpace(part).equalsIgnoreCase(token)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** RFC 7230 token：Go 的 httpguts.ValidHeaderFieldName 同判据 */
    static boolean isToken(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c >= 0x7F || ")(<@,;:\\\"/[]?={}".indexOf(c) >= 0) {
                return false;
            }
        }
        return true;
    }

    static String trimSpace(String s) {
        int i = 0, j = s.length();
        while (i < j && (s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        while (j > i && (s.charAt(j - 1) == ' ' || s.charAt(j - 1) == '\t')) {
            j--;
        }
        return s.substring(i, j);
    }

    // ---- 请求 ----

    static final class Request {
        final String method;
        final String target;
        final String version;
        final Map<String, List<String>> headers;
        InputStream body = InputStream.nullInputStream();
        String transferEncoding = "";
        long contentLength = -1;
        boolean keepAlive;

        Request(String method, String target, String version, Map<String, List<String>> headers) {
            this.method = method;
            this.target = target;
            this.version = version;
            this.headers = headers;
        }

        String header(String name) {
            List<String> v = headers.get(name);
            return v == null || v.isEmpty() ? null : v.get(0);
        }

        /** 同名多值原样取出，gorilla 的 tokenListContainsValue 要遍历整个列表 */
        List<String> values(String name) {
            return headers.get(name);
        }

        String queryParam(String name) {
            int q = target.indexOf('?');
            if (q < 0) {
                return null;
            }
            String found = null;
            for (String pair : target.substring(q + 1).split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && urlDecode(pair.substring(0, eq)).equals(name)) {
                    found = urlDecode(pair.substring(eq + 1));
                }
            }
            return found; // 同名多值取最后一个，与 Go r.URL.Query().Get 相反？见 K-13
        }

        String path() {
            int q = target.indexOf('?');
            return q < 0 ? target : target.substring(0, q);
        }

        /** 未解码的查询串，Go 的 r.URL.RawQuery */
        String rawQuery() {
            int q = target.indexOf('?');
            return q < 0 ? "" : target.substring(q + 1);
        }

        /** Go 的 r.URL.Path：百分号转义按 UTF-8 解回，'+' 在路径里不是空格 */
        String decodedPath() {
            String raw = path();
            ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == '%' && i + 2 < raw.length()) {
                    try {
                        out.write(Integer.parseInt(raw.substring(i + 1, i + 3), 16));
                        i += 2;
                        continue;
                    } catch (NumberFormatException ignored) {
                        // 非法转义按字面保留，探针夹具不覆盖该分支
                    }
                }
                out.write(String.valueOf(c).getBytes(StandardCharsets.ISO_8859_1)[0]);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        boolean keepAlive() {
            return keepAlive;
        }

        static String urlDecode(String s) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '%' && i + 2 < s.length()) {
                    out.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                    i += 2;
                } else if (c == '+') {
                    out.write(' ');
                } else {
                    byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                    out.write(b, 0, b.length);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    // ---- 响应 ----

    /** 升级后接管连接的句柄，对应 http.Hijacker */
    static final class Hijack {
        final InputStream in;
        final OutputStream out;
        final Socket socket;

        Hijack(InputStream in, OutputStream out, Socket socket) {
            this.in = in;
            this.out = out;
            this.socket = socket;
        }
    }

    static final class Response {
        private final OutputStream out;
        private final Request request;
        private final Map<String, String> headers = new TreeMap<>();
        int status = 200;
        boolean closeAfter;
        boolean abort;
        boolean hijacked;
        InputStream raw;
        OutputStream rawOut;
        Socket socket;
        private String reasonOverride;
        private boolean committed;
        private long written;
        private Framing framing;

        Response(OutputStream out, Request request) {
            this.out = out;
            this.request = request;
        }

        void status(int code) {
            status = code;
        }

        /** 覆盖状态行原因短语：net/http 对协议错误会写 "400 Bad Request: invalid header name" 这种 */
        void reason(String text) {
            reasonOverride = text;
        }

        void header(String name, String value) {
            if (value == null) {
                headers.remove(name.toLowerCase(java.util.Locale.ROOT));
                return;
            }
            headers.put(name.toLowerCase(java.util.Locale.ROOT), value);
        }

        void closeAfter() {
            closeAfter = true;
        }

        /** 响应写完后立刻以 RST 结束连接，不排空请求体；只在复刻 net/http 的提前断连行为时用 */
        void abortAfter() {
            abort = true;
            closeAfter = true;
        }

        /**
         * 101 升级：把裸流交给上层协议。必须在写出 101 之前调用；
         * 调用后 HttpLite 不再写头部、不再排空请求体、不再记账。
         */
        Hijack hijack() throws IOException {
            if (committed) {
                throw new IOException("响应已发出，无法升级");
            }
            committed = true;
            hijacked = true;
            framing = Framing.none(rawOut);
            // net/http 的 Hijack 会清掉连接上的 deadline：升级后的超时归上层自己定
            // （WebSocket 靠 ping/pong 保活，不能让 20 秒的读超时把会话掩掉）
            socket.setSoTimeout(0);
            return new Hijack(raw, rawOut, socket);
        }

        String header(String name) {
            return headers.get(name.toLowerCase(java.util.Locale.ROOT));
        }

        boolean committed() {
            return committed;
        }

        long written() {
            return written;
        }

        /** 只写头部不写实体：304/204 与 HEAD 走这里 */
        void writeHeadersOnly() throws IOException {
            commit(0, true);
        }

        /** 确认无实体但按声明长度发 Content-Length：HEAD 要带真实长度，
         * 301/412 这类空实体响应在 Go 里也是 Content-Length: 0。
         */
        void writeNoBody(long declaredLength) throws IOException {
            commit(declaredLength, true);
        }

        /** 既不声明长度也不分块：只能靠断连收尾，net/http 的协议错误就发成这样 */
        void writeCloseDelimited(byte[] data) throws IOException {
            commit(-2, false);
            framing.stream().write(data);
        }

        OutputStream body() throws IOException {
            String cl = headers.get("content-length");
            if (cl != null) {
                long n = Long.parseLong(cl);
                commit(n, false);
                return framing.limit(n);
            }
            // 未知长度：1.0 只能靠断连收尾，1.1 用 chunked
            boolean chunked = request.version.equals("HTTP/1.1") && !noBody(request.method, status);
            commit(chunked ? -1 : -2, false);
            return framing.stream();
        }

        void write(byte[] data) throws IOException {
            body().write(data);
        }

        private void commit(long declared, boolean suppressBody) throws IOException {
            if (committed) {
                return;
            }
            committed = true;
            // 1xx/204/304 本身禁止实体，不得带 Content-Length；HEAD 虽无实体但要带真实长度
            boolean statusNoBody = status < 200 || status == 204 || status == 304;
            boolean noBody = suppressBody || statusNoBody || request.method.equals("HEAD");
            StringBuilder head = new StringBuilder();
            head.append(request.version).append(' ').append(status).append(' ')
                    .append(reasonOverride != null ? reasonOverride : HttpProto.reason(status)).append("\r\n");
            if (!headers.containsKey("date")) {
                head.append("Date: ").append(HttpProto.httpDate(System.currentTimeMillis())).append("\r\n");
            }
            if (declared >= 0 && !statusNoBody) {
                head.append("Content-Length: ").append(declared).append("\r\n");
            } else if (declared == -1 && !statusNoBody && request.version.equals("HTTP/1.1")) {
                head.append("Transfer-Encoding: chunked\r\n");
            }
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey().equals("date") || e.getKey().equals("content-length")
                        || e.getKey().equals("connection")) {
                    continue;
                }
                head.append(HttpProto.canonicalHeader(e.getKey())).append(": ").append(e.getValue()).append("\r\n");
            }
            if (!request.keepAlive || closeAfter) {
                head.append("Connection: close\r\n");
                closeAfter = true;
            } else if (!headers.isEmpty()) {
                String keepAlive = headers.get("connection");
                if (keepAlive != null) {
                    head.append("Connection: ").append(keepAlive).append("\r\n");
                }
            }
            head.append("\r\n");
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (noBody) {
                framing = Framing.none(out);
            } else if (declared == -1 && request.version.equals("HTTP/1.1")) {
                framing = Framing.chunked(out);
            } else if (declared == -1 || declared == -2) {
                framing = Framing.passthrough(out); // HTTP/1.0 无法分块，只能靠断连收尾
                closeAfter = true;
            } else {
                framing = Framing.passthrough(out); // 已声明 Content-Length，原样下发
            }
        }

        void finish() throws IOException {
            if (!committed) {
                commit(0, false);
            }
            if (framing != null) {
                framing.end();
            }
        }

        static boolean noBody(String method, int status) {
            return method.equals("HEAD") || status < 200 || status == 204 || status == 304;
        }
    }

    // ---- 成帧 ----

    private abstract static class Framing {
        abstract OutputStream stream();

        OutputStream limit(long n) {
            return new Counting(this::stream, n);
        }

        void end() throws IOException {
        }

        static Framing chunked(OutputStream out) {
            return new Framing() {
                @Override
                OutputStream stream() {
                    return new OutputStream() {
                        @Override
                        public void write(int b) throws IOException {
                            write(new byte[]{(byte) b}, 0, 1);
                        }

                        @Override
                        public void write(byte[] b, int off, int len) throws IOException {
                            if (len == 0) {
                                return;
                            }
                            out.write(Integer.toHexString(len).getBytes(StandardCharsets.US_ASCII));
                            out.write('\r');
                            out.write('\n');
                            out.write(b, off, len);
                            out.write('\r');
                            out.write('\n');
                        }

                        @Override
                        public void flush() throws IOException {
                            out.flush();
                        }
                    };
                }

                @Override
                void end() throws IOException {
                    out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                }
            };
        }

        static Framing passthrough(OutputStream out) {
            return new Framing() {
                @Override
                OutputStream stream() {
                    return out;
                }
            };
        }

        static Framing none(OutputStream out) {
            return new Framing() {
                @Override
                OutputStream stream() {
                    return new OutputStream() {
                        @Override
                        public void write(int b) {
                            // 无实体响应，静默丢弃
                        }

                        @Override
                        public void write(byte[] b, int off, int len) {
                        }
                    };
                }
            };
        }
    }

    /** 声明长度与实际写入严格对账，不一致就断连，避免下发被截断的响应 */
    private static final class Counting extends FilterOutputStream {
        private final long limit;
        private long left;

        Counting(java.util.function.Supplier<OutputStream> delegate, long limit) {
            super(delegate.get());
            this.limit = limit;
            this.left = limit;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (len > left) {
                throw new IOException("body exceeds declared Content-Length " + limit);
            }
            out.write(b, off, len);
            left -= len;
        }

        @Override
        public void write(int b) throws IOException {
            if (left <= 0) {
                throw new IOException("body exceeds declared Content-Length " + limit);
            }
            out.write(b);
            left--;
        }

        @Override
        public void close() throws IOException {
            if (left != 0) {
                throw new IOException("body short of declared Content-Length by " + left);
            }
            super.close();
        }
    }

    // ---- 请求体解码 ----

    static final class ProtocolException extends IOException {
        /** 非 null 时拼到状态行原因短语里，对应 Go 的 badRequestError */
        String reason;

        ProtocolException(String message) {
            super(message);
        }
    }

    /** 按 Content-Length 截断的读取器 */
    static final class LimitedStream extends InputStream {
        private final InputStream in;
        private long left;

        LimitedStream(InputStream in, long limit) {
            this.in = in;
            this.left = limit;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) {
                return -1;
            }
            int b = in.read();
            if (b < 0) {
                throw new EOFException("body shorter than Content-Length");
            }
            left--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) {
                return -1;
            }
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) {
                throw new EOFException("body shorter than Content-Length");
            }
            left -= n;
            return n;
        }

        void drain() throws IOException {
            byte[] sink = new byte[8192];
            while (read(sink, 0, sink.length) > 0) {
                // 排空即可
            }
        }
    }

    /** chunked 请求体解码器：跨 buffer 的 chunk 头与扩展行都要能接住 */
    static final class ChunkedStream extends InputStream {
        private final InputStream in;
        private long remaining;
        private boolean eof;

        ChunkedStream(InputStream in) {
            this.in = in;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (eof) {
                return -1;
            }
            if (remaining == 0) {
                String line = readLine(in);
                if (line == null) {
                    throw new EOFException("chunk header truncated");
                }
                int semi = line.indexOf(';');
                String sizeToken = trimSpace(semi < 0 ? line : line.substring(0, semi));
                if (sizeToken.isEmpty()) {
                    throw new ProtocolException("empty chunk size line");
                }
                long size;
                try {
                    size = Long.parseUnsignedLong(sizeToken, 16);
                } catch (NumberFormatException e) {
                    throw new ProtocolException("bad chunk size: " + sizeToken);
                }
                if (size == 0) {
                    // 终止块之后可能有 trailer 头，逐行读到空行为止
                    String trailer;
                    while ((trailer = readLine(in)) != null && !trailer.isEmpty()) {
                        // trailer 暂不使用，只要求能读干净
                    }
                    if (trailer == null) {
                        throw new EOFException("chunked body not terminated");
                    }
                    eof = true;
                    return -1;
                }
                remaining = size;
            }
            int n = in.read(b, off, (int) Math.min(len, remaining));
            if (n < 0) {
                throw new EOFException("chunk data truncated");
            }
            remaining -= n;
            if (remaining == 0) {
                String crlf = readLine(in);
                if (crlf == null) {
                    throw new EOFException("missing CRLF after chunk");
                }
            }
            return n;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        void drain() throws IOException {
            byte[] sink = new byte[8192];
            while (read(sink, 0, sink.length) > 0) {
                // 排空即可
            }
        }
    }
}
