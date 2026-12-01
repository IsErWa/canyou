import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 流式 multipart/form-data 解析（A0-2 探针被测方，A2-2 Kotlin 版的形状参照）。
 *
 * 要证明的三件事：
 *   1. boundary 跨读取缓冲区分片时不漏判 —— 用极小 readChunk 把分隔符切成任意位置；
 *   2. 超过内存阈值的分片转临时文件，解析结束/失败都能删干净；
 *   3. 单请求总量上限（PC 版 2 GB）能在读满之前止损，而不是先整个堆进内存。
 *
 * 成帧判据与 Go 的 mime/multipart 一致：分隔行是 CRLF + "--" + boundary，
 * 其后跟 CRLF（还有下一段）或 "--"（结束段）。
 */
final class MultipartStream {

    static final class ParseException extends IOException {
        ParseException(String message) {
            super(message);
        }
    }

    /** 一个分片。content 为内存内容；转盘时 content 为 null，bytes() 从 tempFile 取回 */
    static final class Part {
        final String name;
        final String filename;
        final String contentType;
        final byte[] content;
        final Path tempFile;

        Part(String name, String filename, String contentType, byte[] content, Path tempFile) {
            this.name = name;
            this.filename = filename;
            this.contentType = contentType;
            this.content = content;
            this.tempFile = tempFile;
        }

        boolean spilled() {
            return tempFile != null;
        }

        byte[] bytes() throws IOException {
            return tempFile == null ? content : Files.readAllBytes(tempFile);
        }
    }

    private final byte[] marker; // "--boundary"
    private final int readChunk;
    private final long maxMemory;
    private final long maxTotal;
    private final Path tempDir;
    private final List<Path> tempFiles = new ArrayList<>();

    MultipartStream(String boundary, int readChunk, long maxMemory, long maxTotal, Path tempDir) {
        this.marker = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        this.readChunk = Math.max(1, readChunk);
        this.maxMemory = maxMemory;
        this.maxTotal = maxTotal;
        this.tempDir = tempDir;
    }

    List<Path> tempFiles() {
        return tempFiles;
    }

    /** 对应 Go 的 request.MultipartForm.RemoveAll()：临时文件必须一个不剩 */
    void removeAll() {
        for (Path p : tempFiles) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // 清理失败不影响响应，但会被探针的残留检查抓到
            }
        }
        tempFiles.clear();
    }

    void parse(InputStream in, List<Part> out) throws IOException {
        Buf buf = new Buf(in, readChunk);
        // 1. 跳过 preamble，定位首个分隔行
        int at = buf.indexOf(marker);
        if (at < 0) {
            throw new ParseException("缺少起始 boundary");
        }
        buf.skip(at);
        buf.skip(marker.length);
        while (true) {
            String rest = buf.readLine(); // 分隔行之后的行尾：空、"--"
            if (rest == null) {
                throw new ParseException("boundary 行被截断");
            }
            if (rest.startsWith("--")) {
                break; // 结束段
            }
            if (!rest.isEmpty()) {
                throw new ParseException("boundary 行有尾随内容: " + rest);
            }
            Map<String, String> headers = buf.readHeaders();
            ByteArrayOutputStream content = new ByteArrayOutputStream();
            consumeUntilBoundary(buf, content);
            Path temp = null;
            byte[] bytes = content.toByteArray();
            if (bytes.length > maxMemory) {
                temp = spill(bytes);
                bytes = null;
            }
            String[] nv = contentDisposition(headers.getOrDefault("content-disposition", ""));
            out.add(new Part(nv[0], nv[1], headers.getOrDefault("content-type", ""), bytes, temp));
        }
    }

    /**
     * 把内容读到下一个分隔行为止，返回写入字节数。
     * 分隔符前的 CRLF 属成帧开销，不计入内容；读满 maxTotal 仍见不到分隔符即判为超限。
     */
    private long consumeUntilBoundary(Buf buf, ByteArrayOutputStream out) throws IOException {
        byte[] needle = new byte[2 + marker.length]; // "\r\n--boundary"
        needle[0] = '\r';
        needle[1] = '\n';
        System.arraycopy(marker, 0, needle, 2, marker.length);
        int at = buf.indexOf(needle);
        if (at < 0) {
            throw new ParseException("缺少结束 boundary");
        }
        byte[] pending = buf.take(at);
        if (out.size() + pending.length > maxTotal) {
            throw new ParseException("请求体超过上限");
        }
        out.write(pending);
        buf.skip(needle.length);
        return pending.length;
    }

    private Path spill(byte[] bytes) throws IOException {
        Files.createDirectories(tempDir);
        Path p = Files.createTempFile(tempDir, "mp-", ".part");
        Files.write(p, bytes);
        tempFiles.add(p);
        return p;
    }

    // ---- Content-Disposition / RFC 5987 ----

    /** 返回 {name, filename}。filename* 优先，且需按 RFC 5987 百分号解码 */
    static String[] contentDisposition(String value) {
        String name = "", filename = "", filenameStar = "";
        int semi = value.indexOf(';');
        if (semi >= 0) {
            for (String chunk : value.substring(semi + 1).split(";")) {
                int eq = chunk.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                String key = chunk.substring(0, eq).trim().toLowerCase(Locale.ROOT);
                String val = unquote(chunk.substring(eq + 1).trim());
                switch (key) {
                    case "name" -> name = val;
                    case "filename" -> filename = val;
                    case "filename*" -> filenameStar = val;
                    default -> { }
                }
            }
        }
        if (!filenameStar.isEmpty()) {
            String decoded = decodeRfc5987(filenameStar);
            if (decoded != null) {
                return new String[]{name, decoded};
            }
        }
        return new String[]{name, filename};
    }

    private static String unquote(String v) {
        if (v.length() >= 2 && v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"') {
            return v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return v;
    }

    /** charset'lang'percent-encoded */
    static String decodeRfc5987(String v) {
        int first = v.indexOf('\'');
        int second = first < 0 ? -1 : v.indexOf('\'', first + 1);
        if (first < 0 || second < 0) {
            return null;
        }
        Charset cs;
        try {
            String label = v.substring(0, first);
            cs = Charset.forName(label.isEmpty() ? "UTF-8" : label);
        } catch (Exception e) {
            return null;
        }
        String value = v.substring(second + 1);
        ByteArrayOutputStream out = new ByteArrayOutputStream(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length()) {
                try {
                    out.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                    i += 2;
                } catch (NumberFormatException e) {
                    return null;
                }
            } else {
                out.write(c);
            }
        }
        return new String(out.toByteArray(), cs);
    }

    // ---- 带保留区的缓冲读取 ----

    /** 每次只从 socket 读 readChunk 字节，boundary 因此可能落在任意位置 */
    private static final class Buf {
        private final InputStream in;
        private final byte[] chunk;
        private byte[] bytes = new byte[0];
        private int pos;
        private boolean eof;

        Buf(InputStream in, int readChunk) {
            this.in = in;
            this.chunk = new byte[readChunk];
        }

        int len() {
            return bytes.length - pos;
        }

        /** 读满一块；返回是否还有数据可读 */
        boolean fill() throws IOException {
            if (eof) {
                return false;
            }
            int n = in.read(chunk);
            if (n < 0) {
                eof = true;
                return false;
            }
            byte[] merged = new byte[len() + n];
            System.arraycopy(bytes, pos, merged, 0, len());
            System.arraycopy(chunk, 0, merged, len(), n);
            bytes = merged;
            pos = 0;
            return true;
        }

        /**
         * 在已读窗口里找 needle；未命中且未到 EOF 时，把扫描起点回退到 needle.length-1
         * 字节之前再读一块，因此分隔符被任意切分也不会漏判。
         */
        int indexOf(byte[] needle) throws IOException {
            int scanFrom = 0;
            while (true) {
                int known = len();
                int at = search(needle, scanFrom);
                if (at >= 0) {
                    return at;
                }
                if (eof) {
                    return -1;
                }
                scanFrom = Math.max(0, known - (needle.length - 1));
                fill();
            }
        }

        private int search(byte[] needle, int from) {
            int limit = len() - needle.length;
            outer:
            for (int i = from; i <= limit; i++) {
                for (int j = 0; j < needle.length; j++) {
                    if (bytes[pos + i + j] != needle[j]) {
                        continue outer;
                    }
                }
                return i;
            }
            return -1;
        }

        byte[] take(int n) {
            byte[] out = new byte[n];
            System.arraycopy(bytes, pos, out, 0, n);
            pos += n;
            return out;
        }

        void skip(int n) {
            pos = Math.min(bytes.length, pos + n);
        }

        String readLine() throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            while (true) {
                if (len() == 0 && !fill()) {
                    return line.size() == 0 ? null : line.toString(StandardCharsets.UTF_8);
                }
                int nl = indexOfByte((byte) '\n');
                if (nl < 0) {
                    byte[] all = take(len());
                    line.write(all, 0, all.length);
                    continue;
                }
                byte[] upTo = take(nl);
                line.write(upTo, 0, upTo.length);
                skip(1);
                String s = line.toString(StandardCharsets.UTF_8);
                return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
            }
        }

        private int indexOfByte(byte b) {
            for (int i = 0; i < len(); i++) {
                if (bytes[pos + i] == b) {
                    return i;
                }
            }
            return -1;
        }

        Map<String, String> readHeaders() throws IOException {
            Map<String, String> headers = new LinkedHashMap<>();
            while (true) {
                String line = readLine();
                if (line == null) {
                    throw new ParseException("分片头部被截断");
                }
                if (line.isEmpty()) {
                    return headers;
                }
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            line.substring(colon + 1).trim());
                }
            }
        }
    }

    /** 供探针造用例：写一个完整分片（含结尾 CRLF） */
    static void appendPart(java.io.ByteArrayOutputStream out, String boundary, String name,
                           String filename, String contentType, byte[] content) throws IOException {
        StringBuilder headers = new StringBuilder();
        headers.append("--").append(boundary).append("\r\n");
        headers.append("Content-Disposition: form-data; name=\"").append(name).append('"');
        if (filename != null) {
            headers.append("; filename=\"").append(filename).append('"');
        }
        headers.append("\r\n");
        if (contentType != null) {
            headers.append("Content-Type: ").append(contentType).append("\r\n");
        }
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write("\r\n".getBytes(StandardCharsets.ISO_8859_1));
    }

    /** 便于单测：直接从字节数组解析 */
    static List<Part> parseAll(byte[] body, String boundary, int readChunk, long maxMemory,
                               long maxTotal, Path tempDir) throws IOException {
        MultipartStream ms = new MultipartStream(boundary, readChunk, maxMemory, maxTotal, tempDir);
        List<Part> parts = new ArrayList<>();
        ms.parse(new InputStream() {
            private int at;

            @Override
            public int read(byte[] b, int off, int len) {
                if (at >= body.length) {
                    return -1;
                }
                int n = Math.min(len, body.length - at);
                System.arraycopy(body, at, b, off, n);
                at += n;
                return n;
            }

            @Override
            public int read() {
                return at >= body.length ? -1 : body[at++] & 0xff;
            }
        }, parts);
        return parts;
    }
}
