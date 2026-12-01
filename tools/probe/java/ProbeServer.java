import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A0-2 探针的 JVM 侧被测服务：用 HttpLite + HttpProto + MultipartStream 复刻 PC 版
 * （net/http FileServer + internal/share/upload.go）在 Range、前置条件、chunked、
 * multipart、限速这几条路径上的可观测行为。
 *
 * 与 tools/probe/gohttp 的端点一一对应，探针用同一批原始报文体分别打两端再 diff。
 */
final class ProbeServer {

    private static final String FILES_PREFIX = "/files";

    private final Path root;
    private final Path uploadDir;
    private final long maxUpload;
    private final long maxMemory;
    private final int multipartChunk;
    private final Path tempDir;
    private final TokenBucket downloadRate;
    private final TokenBucket uploadRate;

    ProbeServer(Path root, Path uploadDir, long maxUpload, long maxMemory, int multipartChunk,
                Path tempDir, long downloadBytesPerSec, long uploadBytesPerSec) {
        this.root = root;
        this.uploadDir = uploadDir;
        this.maxUpload = maxUpload;
        this.maxMemory = maxMemory;
        this.multipartChunk = multipartChunk;
        this.tempDir = tempDir;
        this.downloadRate = new TokenBucket(downloadBytesPerSec);
        this.uploadRate = new TokenBucket(uploadBytesPerSec);
    }

    void handle(HttpLite.Request request, HttpLite.Response response) throws IOException {
        // Go 的 ServeMux 拿 r.URL.EscapedPath()（即未解码的 request-target）判非规范路径：
        // "/files/../secret.txt" 会 307，"/files/%2e%2e/secret.txt" 不会（探针实测，见 K-17）
        String rawPath = request.path();
        String clean = cleanPath(rawPath);
        if (!clean.equals(rawPath)) {
            temporaryRedirect(request, response, clean);
            return;
        }
        if (clean.startsWith(FILES_PREFIX + "/")) {
            // StripPrefix 与 FileServer 都作用在解码后的 r.URL.Path 上，再由 path.Clean 收敛，
            // 因此编码出来的 ".." 不会穿越，只会落到「文件不存在」
            String rel = request.decodedPath().substring(FILES_PREFIX.length());
            if (!rel.startsWith("/")) {
                rel = "/" + rel;
            }
            serveFile(request, response, rel, pathClean(rel));
        } else if (clean.equals("/upload")) {
            handleUpload(request, response);
        } else if (clean.equals("/chunked")) {
            handleChunked(request, response);
        } else if (clean.equals("/echo")) {
            handleEcho(request, response);
        } else {
            notFound(response);
        }
    }

    // ---- 静态文件（对齐 net/http serveContent） ----

    /** Go 的 path.Clean 且恒以 '/' 开头，等价于 PC 版的 path.Clean("/"+urlPath) */
    static String cleanPath(String urlPath) {
        List<String> out = new ArrayList<>();
        boolean trailingSlash = false;
        for (String part : urlPath.split("/", -1)) {
            if (part.isEmpty() || part.equals(".")) {
                trailingSlash = true;
                continue;
            }
            trailingSlash = false;
            if (part.equals("..")) {
                if (!out.isEmpty()) {
                    out.remove(out.size() - 1);
                }
                continue;
            }
            out.add(part);
        }
        StringBuilder sb = new StringBuilder();
        for (String s : out) {
            sb.append('/').append(s);
        }
        if (sb.isEmpty()) {
            return "/";
        }
        return trailingSlash && out.size() > 0 ? sb.append('/').toString() : sb.toString();
    }

    /** Go 的 path.Clean：收敛 '.' 与 '..'，去掉结尾斜杠，绝对路径恒以 '/' 开头 */
    static String pathClean(String p) {
        boolean abs = p.startsWith("/");
        List<String> out = new ArrayList<>();
        for (String part : p.split("/", -1)) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                if (!out.isEmpty()) {
                    out.remove(out.size() - 1);
                } else if (!abs) {
                    out.add("..");
                }
                continue;
            }
            out.add(part);
        }
        String joined = String.join("/", out);
        if (abs) {
            return "/" + joined;
        }
        return joined.isEmpty() ? "." : joined;
    }

    private void serveFile(HttpLite.Request request, HttpLite.Response response, String urlPath, String name) throws IOException {
        // 以下顺序严格照 net/http fs.go 的 serveFile：先 index.html，再目录补斜杠，再目录列表，最后 serveContent
        if (urlPath.endsWith("/index.html")) {
            localRedirect(request, response, "./");
            return;
        }
        Path file = name.equals("/") ? root : root.resolve(name.substring(1).replace('/', java.io.File.separatorChar)).normalize();
        if (!file.startsWith(root) || !Files.exists(file)) {
            // http.Dir 拒穿越、不存在的文件都只能给 404 page not found
            notFound(response);
            return;
        }
        boolean isDir = Files.isDirectory(file);
        if (isDir && !urlPath.endsWith("/")) {
            localRedirect(request, response, goBase(urlPath) + "/");
            return;
        }
        if (!isDir && urlPath.endsWith("/")) {
            String base = goBase(urlPath);
            if (base.equals("/") || base.equals(".")) {
                error(response, "http: attempting to traverse a non-directory", 500, 0);
                return;
            }
            localRedirect(request, response, "../" + base);
            return;
        }
        if (isDir && Files.isRegularFile(file.resolve("index.html"))) {
            file = file.resolve("index.html");
            isDir = false;
        }
        if (isDir) {
            long dirMod = Files.getLastModifiedTime(file).toMillis();
            if (HttpProto.checkIfModifiedSince(request.header("if-modified-since"), dirMod) == HttpProto.COND_FALSE) {
                notModified(response, dirMod);
                return;
            }
            byte[] body = dirList(file);
            response.status(200);
            response.header("Content-Type", "text/html; charset=utf-8");
            response.header("Last-Modified", HttpProto.httpDate(dirMod));
            response.header("Content-Length", Integer.toString(body.length));
            if (request.method.equals("HEAD")) {
                response.writeNoBody(body.length);
            } else {
                response.body().write(body);
            }
            return;
        }
        long size = Files.size(file);
        long modtime = Files.getLastModifiedTime(file).toMillis();
    
        response.header("Last-Modified", HttpProto.httpDate(modtime));
        // FileServer 从不生成 ETag，因此带具体值的 If-Match / If-None-Match 都永远不命中
        String etag = response.header("etag");
        int match = HttpProto.checkIfMatch(request.header("if-match"), etag);
        if (match == HttpProto.COND_NONE) {
            match = HttpProto.checkIfUnmodifiedSince(request.header("if-unmodified-since"), modtime);
        }
        if (match == HttpProto.COND_FALSE) {
            response.status(412);
            response.writeNoBody(0);
            return;
        }
        int none = HttpProto.checkIfNoneMatch(request.header("if-none-match"), etag);
        if (none == HttpProto.COND_FALSE) {
            if (request.method.equals("GET") || request.method.equals("HEAD")) {
                notModified(response, modtime);
            } else {
                response.status(412);
                response.writeNoBody(0);
            }
            return;
        }
        if (none == HttpProto.COND_NONE
                && HttpProto.checkIfModifiedSince(request.header("if-modified-since"), modtime) == HttpProto.COND_FALSE) {
            notModified(response, modtime);
            return;
        }

        String rangeHeader = request.header("range");
        if (rangeHeader != null && !rangeHeader.isEmpty()
                && HttpProto.checkIfRange(request.header("if-range"), etag, modtime) == HttpProto.COND_FALSE) {
            rangeHeader = null; // If-Range 不成立则整份下发
        }

        String ctype = HttpProto.typeByExtension(name);
        byte[] head = null;
        if (ctype.isEmpty()) {
            head = readHead(file, 512);
            ctype = HttpProto.detectContentType(head);
        }
        response.header("Content-Type", ctype);

        int code = 200;
        List<HttpProto.HttpRange> ranges = List.of();
        if (rangeHeader != null) {
            HttpProto.RangeResult parsed = HttpProto.parseRange(rangeHeader, size);
            if (parsed.malformed()) {
                error(response, "invalid range", 416, modtime);
                return;
            }
            if (parsed.noOverlap()) {
                if (size == 0) {
                    ranges = List.of();
                } else {
                    response.header("Content-Range", "bytes */" + size);
                    error(response, "invalid range: failed to overlap", 416, modtime);
                    return;
                }
            } else {
                ranges = parsed.ranges();
                if (sum(ranges) > size) {
                    ranges = List.of(); // 疑似攻击或笨客户端，忽略
                }
                if (ranges.size() == 1) {
                    code = 206;
                } else if (ranges.size() > 1) {
                    code = 206;
                }
            }
        }

        byte[] body;
        if (ranges.size() > 1) {
            body = multipartByteRanges(ranges, file, ctype, size);
            response.header("Content-Type", "multipart/byteranges; boundary=" + MULTIPART_BOUNDARY);
        } else if (ranges.size() == 1) {
            HttpProto.HttpRange r = ranges.get(0);
            body = slice(file, r.start(), r.length());
            response.header("Content-Range", r.contentRange(size));
        } else {
            body = head == null ? Files.readAllBytes(file) : join(head, file);
        }
        response.header("Accept-Ranges", "bytes");
        response.status(code);
        response.header("Content-Length", Integer.toString(body.length));
        if (request.method.equals("HEAD")) {
            response.writeNoBody(body.length);
            return;
        }
        // 限速与 Range 共存：分片喂令牌桶，头部与实体长度都不受影响
        byte[] limited = body;
        OutputStream sink = response.body();
        for (int off = 0; off < limited.length; off += 4096) {
            int len = Math.min(4096, limited.length - off);
            downloadRate.acquire(len);
            sink.write(limited, off, len);
        }
    }

    /** Go 的 serveFile 目录分支：localRedirect 只给 Location + 301，没实体也没 Content-Type */
    private void localRedirect(HttpLite.Request request, HttpLite.Response response, String target) throws IOException {
        String location = request.rawQuery().isEmpty() ? target : target + "?" + request.rawQuery();
        response.status(301);
        response.header("Location", location);
        response.header("Content-Type", null);
        response.writeNoBody(0);
    }

    /** Go 的 ServeMux 对非规范路径发 307，实体固定为 <a href=...>Temporary Redirect</a>.加两个换行 */
    private void temporaryRedirect(HttpLite.Request request, HttpLite.Response response, String target) throws IOException {
        String location = request.rawQuery().isEmpty() ? target : target + "?" + request.rawQuery();
        byte[] body = ("<a href=\"" + location + "\">Temporary Redirect</a>.\n\n")
                .getBytes(StandardCharsets.UTF_8);
        response.status(307);
        response.header("Location", location);
        response.header("Content-Type", "text/html; charset=utf-8");
        response.header("Content-Length", Integer.toString(body.length));
        if (request.method.equals("HEAD")) {
            response.writeNoBody(body.length);
        } else {
            response.body().write(body);
        }
    }

    /** Go 1.26 的 dirList：无表格只列名字，名称按字节序排序，目录加斜杠 */
    static byte[] dirList(Path dir) throws IOException {
        List<String> names = new ArrayList<>();
        try (java.nio.file.DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                names.add(p.getFileName().toString());
            }
        }
        names.sort(null);
        ByteArrayOutputStream out = new ByteArrayOutputStream(256);
        out.write("<!doctype html>\n".getBytes(StandardCharsets.UTF_8));
        out.write("<meta name=\"viewport\" content=\"width=device-width\">\n".getBytes(StandardCharsets.UTF_8));
        out.write("<pre>\n".getBytes(StandardCharsets.UTF_8));
        for (String name : names) {
            String href = name + (Files.isDirectory(dir.resolve(name)) ? "/" : "");
            out.write(("<a href=\"" + href + "\">" + htmlText(name) + "</a>\n").getBytes(StandardCharsets.UTF_8));
        }
        out.write("</pre>\n".getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    /** Go 的 htmlReplacer：只转义 & < > ' " 与除空格制表换行外的控制字符 */
    static String htmlText(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&#34;");
                case '\'' -> sb.append("&#39;");
                default -> {
                    if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                        sb.append("&#xfffd;");
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static byte[] join(byte[] head, Path file) throws IOException {
        byte[] all = Files.readAllBytes(file);
        return all;
    }

    private static byte[] readHead(Path file, int n) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[n];
            int read = in.readNBytes(buf, 0, n);
            return Arrays.copyOf(buf, read);
        }
    }

    private static byte[] slice(Path file, long start, long length) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            in.skipNBytes(start);
            return in.readNBytes((int) length);
        }
    }

    /**
     * Go 的 randomBoundary：30 个随机字节经 %x 格式化 = 60 个小写十六进制字符
     * （mime/multipart/writer.go:85，不是“30 个字母数字”，长一度就会改变 Content-Length）。
     * 探针里固定成同长度的常量，比对时再把字面值归一化（见 K-14）。
     */
    private static final String MULTIPART_BOUNDARY =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789ab";

    private static byte[] multipartByteRanges(List<HttpProto.HttpRange> ranges, Path file,
                                              String ctype, long size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < ranges.size(); i++) {
            HttpProto.HttpRange r = ranges.get(i);
            // multipart.Writer：首段前面没有 CRLF，后续段以 CRLF 起头
            out.write(((i == 0 ? "" : "\r\n") + "--" + MULTIPART_BOUNDARY + "\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            // Go 的 multipart.Writer 按 key 排序写分片头：Content-Range 在 Content-Type 之前
            out.write(("Content-Range: " + r.contentRange(size) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(("Content-Type: " + ctype + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            out.write(slice(file, r.start(), r.length()));
        }
        out.write(("\r\n--" + MULTIPART_BOUNDARY + "--\r\n").getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static long sum(List<HttpProto.HttpRange> ranges) {
        long total = 0;
        for (HttpProto.HttpRange r : ranges) {
            total += r.length();
        }
        return total;
    }

    private void notModified(HttpLite.Response response, long modtime) throws IOException {
        response.status(304);
        response.header("Content-Type", null);
        response.header("Content-Length", null);
        response.header("Last-Modified", HttpProto.httpDate(modtime));
        response.writeNoBody(0);
    }

    /**
     * serveError + http.Error：清掉 Cache-Control/Content-Encoding/Etag，
     * 再给 text/plain; charset=utf-8 与 nosniff，实体以换行结尾并带 Content-Length。
     * 探针实测：416 响应仍保留 Last-Modified（见 STATUS.md 的对应条目）。
     */
    private void error(HttpLite.Response response, String text, int code, long modtime) throws IOException {
        response.status(code);
        response.header("Cache-Control", null);
        response.header("Content-Encoding", null);
        response.header("Etag", null);
        response.header("Content-Type", "text/plain; charset=utf-8");
        response.header("X-Content-Type-Options", "nosniff");
        byte[] body = (text + "\n").getBytes(StandardCharsets.UTF_8);
        response.header("Content-Length", Integer.toString(body.length));
        if (code == 304 || code < 200) {
            response.writeNoBody(0);
        } else {
            response.body().write(body);
        }
    }

    /** net/http 对非法请求行的裸 400：无实体，带 Connection: close */
    void badRequest(HttpLite.Response response) throws IOException {
        response.status(400);
        response.header("Connection", "close");
        response.closeAfter();
        response.writeNoBody(0);
    }

    private void notFound(HttpLite.Response response) throws IOException {
        error(response, "404 page not found", 404, 0);
    }

    // ---- 上传（对齐 internal/share/upload.go） ----

    void handleUpload(HttpLite.Request request, HttpLite.Response response) throws IOException {
        if (!request.method.equals("POST")) {
            writeUploadJson(response, 405, false, "上传仅支持 POST", null, null);
            return;
        }
        if (uploadDir == null) {
            writeUploadJson(response, 400, false, "服务端未配置上传目录", null, null);
            return;
        }
        if (request.contentLength > maxUpload) {
            writeUploadJson(response, 413, false, "上传解析失败或文件过大", null, null);
            // net/http 在这条路径上不读请求体就断连，接收缓冲留有未读数据 -> RST，
            // 探针实测两端必须同样以 reset 结束（见 K-19）
            response.abortAfter();
            return;
        }
        Files.createDirectories(uploadDir);
        List<MultipartStream.Part> parts = new ArrayList<>();
        String boundary = boundaryOf(request.header("content-type"));
        if (boundary == null) {
            // Go 的 ParseMultipartForm 对非 multipart 请求体直接报错，upload.go 统一回 413
            writeUploadJson(response, 413, false, "上传解析失败或文件过大", null, null);
            return;
        }
        MultipartStream stream = new MultipartStream(boundary, multipartChunk, maxMemory, maxUpload, tempDir);
        try {
            InputStream body = uploadRate.wrap(request.body);
            stream.parse(body, parts);
        } catch (IOException e) {
            writeUploadJson(response, 413, false, "上传解析失败或文件过大", null, null);
            // 与 Go 一致：解析失败也要把已落的临时文件清掉
            stream.removeAll();
            return;
        }
        stream.removeAll();
        List<MultipartStream.Part> files = new ArrayList<>();
        for (MultipartStream.Part p : parts) {
            // 只认 file 字段：Go 取的是 MultipartForm.File["file"]，其他字段名进 Value 映射
            if (!p.filename.isEmpty() && p.name.equals("file")) {
                files.add(p);
            }
        }
        if (files.isEmpty()) {
            writeUploadJson(response, 400, false, "未选择任何文件", null, null);
            return;
        }
        List<String> saved = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (MultipartStream.Part p : files) {
            try {
                saved.add(saveUploadedFile(p));
            } catch (Exception e) {
                failed.add(goBase(p.filename) + "（" + e.getMessage() + "）");
            }
        }
        boolean ok = !saved.isEmpty();
        String message = ok && failed.isEmpty() ? "上传成功" : ok ? "部分文件上传成功" : "上传失败";
        writeUploadJson(response, 200, ok, message, saved, failed);
    }

    private String saveUploadedFile(MultipartStream.Part part) throws IOException {
        String base = goBase(part.filename);
        if (base.isEmpty() || base.equals(".") || base.equals("..") || base.equals(java.io.File.separator)) {
            throw new IOException("非法文件名");
        }
        Path target = uniqueFilePath(uploadDir.resolve(base));
        Files.write(target, part.bytes());
        return target.getFileName().toString();
    }

    /** 复刻 PC 版 filepath.Base 在 Windows 下的行为：'\\' 与 '/' 都算分隔符 */
    static String goBase(String filename) {
        String s = filename;
        int i = s.lastIndexOf('\\');
        int j = s.lastIndexOf('/');
        int cut = Math.max(i, j);
        if (cut >= 0) {
            s = s.substring(cut + 1);
        }
        if (s.isEmpty()) {
            return ".";
        }
        return s;
    }

    private static Path uniqueFilePath(Path target) {
        if (!Files.exists(target)) {
            return target;
        }
        String name = target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        Path dir = target.getParent();
        for (int i = 1; ; i++) {
            Path candidate = dir.resolve(stem + "(" + i + ")" + ext);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
    }

    private static String boundaryOf(String contentType) {
        if (contentType == null) {
            return null;
        }
        for (String piece : contentType.split(";")) {
            String p = piece.trim();
            if (p.toLowerCase(java.util.Locale.ROOT).startsWith("boundary=")) {
                String v = p.substring("boundary=".length()).trim();
                if (v.length() >= 2 && v.charAt(0) == '"' && v.charAt(v.length() - 1) == '"') {
                    v = v.substring(1, v.length() - 1);
                }
                return v;
            }
        }
        return null;
    }

    /**
     * 与 Go 的 json.Encoder 对齐：字段顺序固定、nil 切片输出 null、尖括号与与号转成六字符 u 转义、结尾换行。
     */
    private static void writeUploadJson(HttpLite.Response response, int status, boolean ok, String message,
                                        List<String> saved, List<String> failed) throws IOException {
        StringBuilder sb = new StringBuilder(128);
        sb.append("{\"ok\":").append(ok)
                .append(",\"message\":").append(jsonString(message))
                .append(",\"saved\":").append(jsonArray(saved))
                .append(",\"failed\":").append(jsonArray(failed))
                .append("}\n");
        byte[] body = sb.toString().getBytes(StandardCharsets.UTF_8);
        response.status(status);
        response.header("Content-Type", "application/json; charset=utf-8");
        response.header("Content-Length", Integer.toString(body.length));
        response.write(body);
    }

    /** Go 的 json.Encoder 对 nil 切片输出 null；upload.go 里 saved/failed 只在 append 时才分配，所以空集就是 null */
    private static String jsonArray(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(jsonString(values.get(i)));
        }
        return sb.append(']').toString();
    }

    static String jsonString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                // Go 的 SetEscapeHTML 默认开启
                case '<' -> sb.append("\\u003c");
                case '>' -> sb.append("\\u003e");
                case '&' -> sb.append("\\u0026");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }

    // ---- chunked 与回显 ----

    private void handleChunked(HttpLite.Request request, HttpLite.Response response) throws IOException {
        response.status(200);
        response.header("Content-Type", "text/plain; charset=utf-8");
        OutputStream out = response.body();
        for (int i = 0; i < 6; i++) {
            out.write(("chunk-" + i + "|" + "x".repeat(17 + i) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private void handleEcho(HttpLite.Request request, HttpLite.Response response) throws IOException {
        byte[] body;
        try {
            body = request.body.readAllBytes();
        } catch (IOException e) {
            writeUploadJson(response, 413, false, "读取请求体失败: " + e.getMessage(), null, null);
            return;
        }
        Map<String, String> fields = new TreeMap<>();
        fields.put("len", Long.toString(body.length));
        fields.put("sha", HexFormat.of().formatHex(sha256(body)));
        fields.put("tenc", String.valueOf(request.transferEncoding));
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : fields.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            if (e.getKey().equals("len")) {
                sb.append("\"len\":").append(e.getValue());
            } else {
                sb.append('"').append(e.getKey()).append("\":").append(jsonString(e.getValue()));
            }
        }
        sb.append("}\n");
        byte[] out = sb.toString().getBytes(StandardCharsets.UTF_8);
        response.status(200);
        response.header("Content-Type", "application/json; charset=utf-8");
        response.header("X-Content-Length-Seen", Long.toString(request.contentLength));
        response.header("Content-Length", Integer.toString(out.length));
        response.write(out);
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
