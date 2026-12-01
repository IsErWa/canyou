import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 自写 RFC6455 服务端 / 客户端（A0-3 探针被测方，A2-4 Kotlin 版的形状参照）。
 *
 * 刻意不用 java.net 之外的现成库：探针要证明的就是「握手、掩码、分片、控制帧、关闭码」
 * 这套细节能自己守住，并与 gorilla/websocket（PC 版用的同一实现）双向互通。
 *
 * 语义以 gorilla v1.5.3 的 conn.go 为唯一基准，逐条对齐（差异会让 Android 与 PC 对同一个
 * 浏览器表现出不同行为，那是最坏的结果）：
 *   - 帧头校验把所有问题收集成一条以「, 」连接的文本，用 1002 关闭，
 *     检查顺序为 RSV1/2/3 → 帧类型相关（控制帧的 FIN/长度、数据帧的 data before FIN、
 *     continuation after FIN、未知 opcode）→ bad MASK（见 advanceFrame）
 *   - 不强制「长度使用最短编码」：gorilla 没有这项检查，16/64 位扩展编码一律接受
 *   - 读上限按整条消息累计（readLength），超限先发 1009（reason 空）再报错，且不读入内存
 *   - 收到 close 一律回声同码、reason 置空的 close（1005 也照回，这是 gorilla 的默认处理器）
 *   - 协议层不校验文本帧的 UTF-8；只有 close 的 reason 校验（chat.go 在业务层校验文本）
 *   - 握手：101 只有 4 行；非法握手按 400/403/405 + StatusText 实体 + Sec-Websocket-Version: 13
 */
final class WsLite {

    static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    static final int OP_CONT = 0x0, OP_TEXT = 0x1, OP_BINARY = 0x2;
    static final int OP_CLOSE = 0x8, OP_PING = 0x9, OP_PONG = 0xA;

    static final int CLOSE_NORMAL = 1000, CLOSE_GOING_AWAY = 1001, CLOSE_PROTOCOL = 1002;
    static final int CLOSE_BAD_DATA = 1003, CLOSE_NO_STATUS = 1005, CLOSE_ABNORMAL = 1006;
    static final int CLOSE_BAD_PAYLOAD = 1007, CLOSE_POLICY = 1008, CLOSE_TOO_BIG = 1009;
    static final int CLOSE_EXTENSION = 1010, CLOSE_INTERNAL = 1011, CLOSE_RESTART = 1012;
    static final int CLOSE_RETRY = 1013, CLOSE_TLS = 1015;

    /** gorilla: maxControlFramePayloadSize */
    static final int MAX_CONTROL_PAYLOAD = 125;

    private WsLite() {
    }

    /** Sec-WebSocket-Accept = base64(SHA-1(key + GUID)) */
    static String acceptKey(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] sum = sha1.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(sum);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** gorilla isValidChallengeKey：非空、合法标准 base64、解码后 16 字节 */
    static boolean isValidChallengeKey(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        try {
            return Base64.getDecoder().decode(s).length == 16;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** gorilla validReceivedCloseCodes + 3000..4999 私有区间 */
    static boolean isValidReceivedCloseCode(int code) {
        switch (code) {
            case CLOSE_NORMAL: case CLOSE_GOING_AWAY: case CLOSE_PROTOCOL: case CLOSE_BAD_DATA:
            case CLOSE_BAD_PAYLOAD: case CLOSE_POLICY: case CLOSE_TOO_BIG: case CLOSE_EXTENSION:
            case CLOSE_INTERNAL: case CLOSE_RESTART: case CLOSE_RETRY:
                return true;
            case 1004: case CLOSE_NO_STATUS: case CLOSE_ABNORMAL: case CLOSE_TLS:
                return false;
            default:
                return code >= 3000 && code <= 4999;
        }
    }

    /** 严格 UTF-8：拒绝过长编码、代理区、大于 U+10FFFF（对齐 Go 的 utf8.ValidString） */
    static boolean isValidUtf8(byte[] b, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int x = b[i++] & 0xff;
            int extra;
            int cp;
            if (x < 0x80) {
                continue;
            } else if (x >= 0xC2 && x <= 0xDF) {
                extra = 1;
                cp = x & 0x1F;
            } else if (x >= 0xE0 && x <= 0xEF) {
                extra = 2;
                cp = x & 0x0F;
            } else if (x >= 0xF0 && x <= 0xF4) {
                extra = 3;
                cp = x & 0x07;
            } else {
                return false;
            }
            if (i + extra > end) {
                return false;
            }
            for (int k = 0; k < extra; k++) {
                int c = b[i++] & 0xff;
                if (c < 0x80 || c > 0xBF) {
                    return false;
                }
                cp = (cp << 6) | (c & 0x3F);
            }
            if (extra == 1 && cp < 0x80) {
                return false;
            }
            if (extra == 2 && cp < 0x800) {
                return false;
            }
            if (extra == 3 && cp < 0x10000) {
                return false;
            }
            if (cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) {
                return false;
            }
        }
        return true;
    }

    /** 对端发来的关闭帧；code/reason 的取值规则与 gorilla 的 CloseError 一致 */
    static final class CloseSignal extends IOException {
        final int code;
        final String reason;

        CloseSignal(int code, String reason) {
            super("websocket: close " + code + " " + reason);
            this.code = code;
            this.reason = reason;
        }
    }

    static final class Message {
        final int opcode;
        final byte[] payload;
        final int frames;

        Message(int opcode, byte[] payload, int frames) {
            this.opcode = opcode;
            this.payload = payload;
            this.frames = frames;
        }

        String text() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    /** 原始帧，探针用它检查「对端到底发了什么」，也用于构造非法帧 */
    static final class Frame {
        final boolean fin;
        final int opcode;
        final byte[] payload;

        Frame(boolean fin, int opcode, byte[] payload) {
            this.fin = fin;
            this.opcode = opcode;
            this.payload = payload;
        }

        boolean isControl() {
            return opcode >= 0x8;
        }
    }

    /** gorilla: FormatCloseMessage。1005 是「没有状态码」的占位值，发出去反而是非法帧，只能空载荷 */
    static byte[] formatClose(int code, String reason) {
        if (code == CLOSE_NO_STATUS) {
            return new byte[0];
        }
        byte[] r = reason == null ? new byte[0] : reason.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[2 + r.length];
        out[0] = (byte) (code >> 8);
        out[1] = (byte) code;
        System.arraycopy(r, 0, out, 2, r.length);
        return out;
    }

    // ---- 帧头构造（探针专用：允许写出非法组合） ----

    /**
     * 写出任意帧头。b0 为第一字节原样（fin/rsv/opcode 自己拼），lenForm 指定长度编码形式：
     * 0=7 位、1=126 前缀+16 位、2=127 前缀+64 位，declaredLen 允许与 payload 实际长度不符，
     * 也允许用 16 位形式表达一个小于 126 的值（非最短编码，gorilla 接受）。
     */
    static byte[] craftFrame(int b0, int lenForm, long declaredLen, byte[] maskKey, byte[] payload)
            throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream(14);
        head.write(b0);
        int flag = maskKey != null ? 0x80 : 0x00;
        if (lenForm == 0) {
            head.write(flag | (int) (declaredLen & 0x7F));
        } else if (lenForm == 1) {
            head.write(flag | 126);
            head.write((int) ((declaredLen >> 8) & 0xff));
            head.write((int) (declaredLen & 0xff));
        } else {
            head.write(flag | 127);
            for (int i = 7; i >= 0; i--) {
                head.write((int) ((declaredLen >> (8 * i)) & 0xff));
            }
        }
        if (maskKey != null) {
            head.write(maskKey, 0, 4);
        }
        byte[] body = payload == null ? new byte[0] : payload;
        if (maskKey != null) {
            byte[] masked = new byte[body.length];
            for (int i = 0; i < body.length; i++) {
                masked[i] = (byte) (body[i] ^ maskKey[i & 3]);
            }
            head.write(masked);
        } else {
            head.write(body);
        }
        return head.toByteArray();
    }

    // ---- 会话 ----

    static final class Conn implements AutoCloseable {
        final boolean serverSide;
        final InputStream in;
        final OutputStream out;
        final Socket socket;

        /** 0 表示不限，与 gorilla 的默认值一致；探针按 chat.go 设成 16 KB */
        long readLimit;

        // gorilla 的读状态
        private boolean readFinal = true;
        private long readRemaining;
        private long readLength;

        private final SecureRandom random = new SecureRandom();

        // 观测点，供探针断言
        byte[] lastPing;
        byte[] lastPong;
        int lastCloseCode = -1;
        String lastCloseText = "";
        int dataFrames;
        int messageFrames;

        /**
         * 事件队列：探针与 A2 的业务层都从这里取消息，元素形如
         * {"text"|"binary", byte[]}、{"ping"|"pong", byte[]}、{"close", Integer, String}、{"readerr", String}。
         * 对应 gorilla 的 SetPingHandler / SetPongHandler 回调 + ReadMessage 返回值的组合。
         */
        final BlockingQueue<Object[]> events = new LinkedBlockingQueue<>();

        Conn(boolean serverSide, InputStream in, OutputStream out, Socket socket) {
            this.serverSide = serverSide;
            this.in = in;
            this.out = out;
            this.socket = socket;
        }

        /** 客户端方向必须掩码，服务端方向绝不掩码 */
        private byte[] maskKey() {
            if (serverSide) {
                return null;
            }
            byte[] key = new byte[4];
            random.nextBytes(key);
            return key;
        }

        // ---- 发送 ----

        void writeFrame(int opcode, byte[] payload, boolean fin) throws IOException {
            byte[] key = maskKey();
            out.write(craftFrame((fin ? 0x80 : 0x00) | opcode,
                    frameLenForm(payload.length), payload.length, key, payload));
            out.flush();
        }

        private static int frameLenForm(int len) {
            if (len < 126) {
                return 0;
            }
            return len <= 0xFFFF ? 1 : 2;
        }

        void sendText(String text) throws IOException {
            writeFrame(OP_TEXT, text.getBytes(StandardCharsets.UTF_8), true);
        }

        void sendBinary(byte[] data) throws IOException {
            writeFrame(OP_BINARY, data, true);
        }

        /** 分片发出：首帧带 opcode，后续 OP_CONT，末帧 fin */
        void sendFragmented(int opcode, byte[][] parts) throws IOException {
            for (int i = 0; i < parts.length; i++) {
                writeFrame(i == 0 ? opcode : OP_CONT, parts[i], i == parts.length - 1);
            }
        }

        void sendPing(byte[] payload) throws IOException {
            writeFrame(OP_PING, payload, true);
        }

        void sendPong(byte[] payload) throws IOException {
            writeFrame(OP_PONG, payload, true);
        }

        void sendClose(int code, String reason) throws IOException {
            writeFrame(OP_CLOSE, formatClose(code, reason), true);
        }

        /** 直接写原始字节，探针用它发出非法帧 */
        void writeRaw(byte[] bytes) throws IOException {
            out.write(bytes);
            out.flush();
        }

        // ---- 接收 ----

        /**
         * 读到下一条数据消息。控制帧按 gorilla 的默认处理器就地处理：
         * ping → 记录并回 pong；pong → 记录；close → 回声同码空 reason 后抛 CloseSignal。
         */
        Message readMessage() throws IOException {
            int baseOpcode = -1;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            int frames = 0;
            while (true) {
                Frame f = advanceFrame();
                if (f == null) {
                    continue; // 控制帧，已处理
                }
                dataFrames++;
                if (f.opcode == OP_CONT) {
                    if (baseOpcode < 0) {
                        // advanceFrame 已按 gorilla 的顺序拦下这种组合，这里只是兜底
                        throw protocolError("continuation after FIN");
                    }
                } else {
                    baseOpcode = f.opcode;
                }
                buf.write(f.payload);
                frames++;
                if (f.fin) {
                    messageFrames = frames;
                    return new Message(baseOpcode, buf.toByteArray(), frames);
                }
            }
        }

        /**
         * 对应 gorilla 的 advanceFrame：返回数据帧，控制帧处理后返回 null。
         * 校验顺序、错误文本、错误码都照抄，使两端在同一非法输入上给出同样的关闭帧。
         */
        private Frame advanceFrame() throws IOException {
            if (readRemaining > 0) {
                skip(readRemaining);
            }
            // gorilla 在一条消息结束（readFinal）后把累计长度清零
            if (readFinal) {
                readLength = 0;
            }
            int b0 = read1();
            if (b0 < 0) {
                throw new EOFException("连接已断开，未见帧头");
            }
            int b1 = read1();
            if (b1 < 0) {
                throw new EOFException("帧头不完整");
            }
            boolean fin = (b0 & 0x80) != 0;
            boolean rsv1 = (b0 & 0x40) != 0;
            boolean rsv2 = (b0 & 0x20) != 0;
            boolean rsv3 = (b0 & 0x10) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long shortLen = b1 & 0x7FL;

            // 本项目不接受任何扩展，也没有 permessage-deflate：RSV 位非零即协议错误
            List<String> errors = new ArrayList<>(4);
            if (rsv1) {
                errors.add("RSV1 set");
            }
            if (rsv2) {
                errors.add("RSV2 set");
            }
            if (rsv3) {
                errors.add("RSV3 set");
            }
            switch (opcode) {
                case OP_CLOSE: case OP_PING: case OP_PONG:
                    if (shortLen > MAX_CONTROL_PAYLOAD) {
                        errors.add("len > 125 for control");
                    }
                    if (!fin) {
                        errors.add("FIN not set on control");
                    }
                    break;
                case OP_TEXT: case OP_BINARY:
                    if (!readFinal) {
                        errors.add("data before FIN");
                    }
                    readFinal = fin;
                    break;
                case OP_CONT:
                    if (readFinal) {
                        errors.add("continuation after FIN");
                    }
                    readFinal = fin;
                    break;
                default:
                    errors.add("bad opcode " + opcode);
            }
            if (masked != serverSide) {
                errors.add("bad MASK");
            }
            if (!errors.isEmpty()) {
                throw protocolError(String.join(", ", errors));
            }

            long len = shortLen;
            if (shortLen == 126) {
                int hi = read1(), lo = read1();
                if (hi < 0 || lo < 0) {
                    throw new EOFException("扩展长度被截断");
                }
                len = ((hi & 0xffL) << 8) | (lo & 0xffL);
            } else if (shortLen == 127) {
                long v = 0;
                for (int i = 0; i < 8; i++) {
                    int c = read1();
                    if (c < 0) {
                        throw new EOFException("64 位长度被截断");
                    }
                    v = (v << 8) | (c & 0xffL);
                }
                len = v;
            }
            // gorilla setReadRemaining：负数（64 位长度最高位为 1）直接按读上限错误处理，不发关闭帧
            if (len < 0) {
                throw new IOException("websocket: read limit exceeded");
            }
            readRemaining = len;

            byte[] key = null;
            if (masked) {
                key = new byte[4];
                readFully(key);
            }

            if (opcode == OP_CONT || opcode == OP_TEXT || opcode == OP_BINARY) {
                readLength += readRemaining;
                if (readLength < 0) {
                    throw new IOException("websocket: read limit exceeded");
                }
                if (readLimit > 0 && readLength > readLimit) {
                    // 先按 1009 通知，再报错；载荷一个字节都不读进内存
                    sendClose(CLOSE_TOO_BIG, "");
                    throw new IOException("websocket: read limit exceeded");
                }
                readRemaining = 0;
                byte[] payload = new byte[(int) len];
                readFully(payload);
                if (key != null) {
                    maskBytes(key, payload);
                }
                return new Frame(fin, opcode, payload);
            }

            readRemaining = 0;
            byte[] payload = new byte[(int) len];
            readFully(payload);
            if (key != null) {
                maskBytes(key, payload);
            }
            switch (opcode) {
                case OP_PING:
                    lastPing = payload;
                    sendPong(payload);
                    events.add(new Object[] {"ping", payload});
                    return null;
                case OP_PONG:
                    lastPong = payload;
                    events.add(new Object[] {"pong", payload});
                    return null;
                case OP_CLOSE:
                    handleClose(payload);
                    return null;
                default:
                    throw protocolError("bad opcode " + opcode);
            }
        }

        private void handleClose(byte[] payload) throws IOException {
            int code = CLOSE_NO_STATUS;
            String text = "";
            if (payload.length >= 2) {
                code = ((payload[0] & 0xff) << 8) | (payload[1] & 0xff);
                if (!isValidReceivedCloseCode(code)) {
                    throw protocolError("bad close code " + code);
                }
                text = new String(payload, 2, payload.length - 2, StandardCharsets.ISO_8859_1);
                if (!isValidUtf8(payload, 2, payload.length - 2)) {
                    throw protocolError("invalid utf8 payload in close frame");
                }
                text = new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
            }
            lastCloseCode = code;
            lastCloseText = text;
            // gorilla 默认 close handler：回声同码、reason 置空
            sendClose(code, "");
            events.add(new Object[] {"close", code, text});
            throw new CloseSignal(code, text);
        }

        /** 对应 gorilla handleProtocolError：1002 + 截断到 125 字节的说明文本 */
        private IOException protocolError(String message) throws IOException {
            byte[] data = formatClose(CLOSE_PROTOCOL, message);
            if (data.length > MAX_CONTROL_PAYLOAD) {
                byte[] cut = new byte[MAX_CONTROL_PAYLOAD];
                System.arraycopy(data, 0, cut, 0, MAX_CONTROL_PAYLOAD);
                data = cut;
            }
            writeFrame(OP_CLOSE, data, true);
            return new IOException("websocket: " + message);
        }

        /**
         * 读到连接结束的读循环（对应 chat.go 的 readPump）：数据消息、控制帧、关闭都送进 events。
         * 探针的用例线程只从队列取，不再直接调 readMessage，以免漏掉夹在分片之间的控制帧。
         */
        void pump() {
            try {
                while (true) {
                    Message m = readMessage();
                    events.add(new Object[] {m.opcode == OP_TEXT ? "text" : "binary", m.payload});
                }
            } catch (CloseSignal ignored) {
                // 关闭帧已经入队，回声也发完了
            } catch (IOException e) {
                events.add(new Object[] {"readerr", String.valueOf(e.getMessage())});
                // 读循环停摆后这条连接再没人消费，与「处理器返回后 net/http 关掉连接」一致：
                // 立刻关，让对端尽快看到 EOF，而不是干等到脚本超时
                close();
            }
        }

        private void skip(long n) throws IOException {
            long left = n;
            byte[] sink = new byte[8192];
            while (left > 0) {
                int r = in.read(sink, 0, (int) Math.min(sink.length, left));
                if (r < 0) {
                    throw new EOFException("跳过残留载荷时连接断开");
                }
                left -= r;
            }
        }

        private int read1() throws IOException {
            return in.read();
        }

        private void readFully(byte[] buf) throws IOException {
            int got = 0;
            while (got < buf.length) {
                int r = in.read(buf, got, buf.length - got);
                if (r < 0) {
                    throw new EOFException("载荷被截断，已读 " + got + "/" + buf.length);
                }
                got += r;
            }
        }

        private static void maskBytes(byte[] key, byte[] payload) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= key[i & 3];
            }
        }

        /** 硬断：带 RST，用于复刻「不给对端回声机会」的场景 */
        void abort() {
            try {
                socket.setSoLinger(true, 0);
            } catch (IOException ignored) {
                // 已经在断开路径上
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ---- 握手 ----

    /**
     * 按 gorilla Upgrader.Upgrade 的顺序校验握手请求，返回需要回绝的 HTTP 状态码；
     * null 表示可以升级。状态码之外的实体文本由调用方用 HTTP 层写出（StatusText）。
     *
     * sameOrigin 传 internal/chat/chat.go 的 chatSameOrigin 结果。
     */
    static Integer handshakeStatus(HttpLite.Request request, boolean sameOrigin) {
        if (!HttpLite.hasToken(request.values("connection"), "upgrade")) {
            return 400;
        }
        if (!HttpLite.hasToken(request.values("upgrade"), "websocket")) {
            return 400;
        }
        if (!"GET".equals(request.method)) {
            return 405;
        }
        if (!HttpLite.hasToken(request.values("sec-websocket-version"), "13")) {
            return 400;
        }
        if (!sameOrigin) {
            return 403;
        }
        if (!isValidChallengeKey(challengeKey(request))) {
            return 400;
        }
        return null;
    }

    /** gorilla 拒绝握手时写入的头部，与 returnError + http.Error 的组合一致 */
    static String rejectReason(int status) {
        return HttpProto.reason(status);
    }

    static String challengeKey(HttpLite.Request request) {
        return request.header("sec-websocket-key");
    }

    /** 服务端侧：写 101 并建会话。101 只有 4 行，gorilla 直接裸写，不带 Date 也不带 Cache-Control */
    static Conn accept(HttpLite.Hijack hijack, String key) throws IOException {
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptKey(key) + "\r\n\r\n";
        hijack.out.write(response.getBytes(StandardCharsets.ISO_8859_1));
        hijack.out.flush();
        return new Conn(true, hijack.in, hijack.out, hijack.socket);
    }

    /**
     * 客户端侧：发起握手并校验 101 与 Sec-WebSocket-Accept。
     * origin 必须与 Host 同源，否则 PC 版会以 403 拒掉（chatSameOrigin 的行为）。
     */
    static Conn dial(String host, int port, String path) throws IOException {
        byte[] raw = new byte[16];
        new SecureRandom().nextBytes(raw);
        String key = Base64.getEncoder().encodeToString(raw);
        Socket socket = new Socket(host, port);
        socket.setSoTimeout(20_000);
        OutputStream out = new java.io.BufferedOutputStream(socket.getOutputStream(), 8192);
        InputStream in = new java.io.BufferedInputStream(socket.getInputStream(), 8192);
        String request = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "Origin: http://" + host + ":" + port + "\r\n\r\n";
        out.write(request.getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        String statusLine = HttpLite.readLine(in);
        if (statusLine == null || !statusLine.startsWith("HTTP/1.1 101")) {
            String line;
            while ((line = HttpLite.readLine(in)) != null && !line.isEmpty()) {
                // 读完头部再报错，便于打印对端给的拒绝原因
            }
            socket.close();
            throw new IOException("握手未被接受，状态行: " + statusLine);
        }
        String accept = null;
        String line;
        while ((line = HttpLite.readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("Sec-WebSocket-Accept")) {
                accept = line.substring(colon + 1).trim();
            }
        }
        if (accept == null || !accept.equals(acceptKey(key))) {
            socket.close();
            throw new IOException("Sec-WebSocket-Accept 不正确: " + accept);
        }
        return new Conn(false, in, out, socket);
    }

    /** chat.go chatSameOrigin 的等价实现：Origin 缺失同样判 false */
    static boolean chatSameOrigin(HttpLite.Request request) {
        String origin = request.header("origin");
        if (origin == null) {
            return false;
        }
        int schemeEnd = origin.indexOf("://");
        if (schemeEnd < 0) {
            return false;
        }
        String scheme = origin.substring(0, schemeEnd).toLowerCase(Locale.ROOT);
        String rest = origin.substring(schemeEnd + 3);
        // Go 的 url.Parse 会把 path/query/fragment 拆出去；这里要求 Origin 只有 scheme://host[:port]
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                return false;
            }
            if (c == '@') {
                return false; // origin.User != nil
            }
        }
        if (!scheme.equals("http")) {
            return false; // 探针全程明文，等价于 r.TLS == nil
        }
        String host = request.header("host");
        return host != null && rest.equalsIgnoreCase(host);
    }
}
