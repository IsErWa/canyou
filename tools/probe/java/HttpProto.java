import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Go net/http 的若干行为复刻（A0-2 探针被测方，A2-3 Kotlin 版的规格来源）。
 *
 * 依据 go1.26.2 的 src/net/http/fs.go：parseRange、checkPreconditions、serveContent、serveError。
 * 其中三条容易被忽略、必须写下来的事实：
 *   1. FileServer 不生成 ETag —— 因此 If-None-Match 带具体值时永不命中，反而会把
 *      If-Modified-Since 短路掉（checkIfNoneMatch 返回 condTrue 而非 condNone）；
 *   2. If-None-Match 的 "*" 无条件返回 304，与有没有 ETag 无关；
 *   3. 响应头名是 Go 的规范化写法 "Etag"、"Www-Authenticate" 这类，不是 "ETag"。
 */
final class HttpProto {

    private HttpProto() {
    }

    static final String TIME_FORMAT = "EEE, dd MMM yyyy HH:mm:ss 'GMT'";
    private static final DateTimeFormatter HTTP_DATE =
            DateTimeFormatter.ofPattern(TIME_FORMAT, Locale.US).withZone(ZoneOffset.UTC);

    /** Go 的 http.TimeFormat，恒为 GMT 偏移 */
    static String httpDate(long epochMillis) {
        return HTTP_DATE.format(Instant.ofEpochMilli(epochMillis));
    }

    /** Go 的 ParseTime 依次尝试 TimeFormat / RFC3339 / RFC850 / ANSIC，这里覆盖前两种够用 */
    static Long parseHttpDate(String value) {
        if (value == null) {
            return null;
        }
        try {
            return LocalDateTime.parse(value.trim(), HTTP_DATE).toEpochSecond(ZoneOffset.UTC) * 1000L;
        } catch (Exception e) {
            return null;
        }
    }

    /** net/http 的状态行原因短语表（只收录本项目会用到的） */
    static String reason(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 204 -> "No Content";
            case 206 -> "Partial Content";
            case 301 -> "Moved Permanently";
            case 302 -> "Found";
            case 304 -> "Not Modified";
            case 307 -> "Temporary Redirect";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 409 -> "Conflict";
            case 412 -> "Precondition Failed";
            case 413 -> "Request Entity Too Large";
            case 416 -> "Requested Range Not Satisfiable";
            case 500 -> "Internal Server Error";
            case 501 -> "Not Implemented";
            case 503 -> "Service Unavailable";
            default -> "Status Text Here";
        };
    }

    /** Go 的 http.CanonicalHeaderKey：首字母与 '-' 后大写，其余小写 */
    static String canonicalHeader(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        boolean upper = true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (upper && c >= 'a' && c <= 'z') {
                c = (char) (c - 32);
            } else if (!upper && c >= 'A' && c <= 'Z') {
                c = (char) (c + 32);
            }
            upper = c == '-';
            sb.append(c);
        }
        return sb.toString();
    }

    // ---- MIME ----

    /**
     * Go 的 mime.TypeByExtension 子集。注意 ".json" 不带 charset，".txt" 带 ——
     * 两端必须一致，否则浏览器对预览的处置会不同。
     * 完整表在 A2-3 落地时补齐，探针阶段只覆盖夹具用到的扩展名。
     */
    static String typeByExtension(String path) {
        int dot = path.lastIndexOf('.');
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        if (dot < 0 || dot < slash) {
            return "";
        }
        return switch (path.substring(dot).toLowerCase(Locale.ROOT)) {
            case ".txt", ".md", ".css", ".js", ".svg" -> "text/plain; charset=utf-8";
            case ".html", ".htm" -> "text/html; charset=utf-8";
            case ".json" -> "application/json";
            case ".zip" -> "application/zip";
            case ".pdf" -> "application/pdf";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".mp4" -> "video/mp4";
            default -> "";
        };
    }

    /** Go 的 DetectContentType 尾部逻辑：签名表未命中时在 text/plain 与 octet-stream 间二选一 */
    static String detectContentType(byte[] head) {
        int n = Math.min(head.length, 512);
        if (startsWith(head, n, new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF})) {
            return "text/plain; charset=utf-8";
        }
        if (startsWith(head, n, "<?xm".getBytes(StandardCharsets.US_ASCII))) {
            return "text/xml; charset=utf-8";
        }
        if (startsWith(head, n, "<!DOC".getBytes(StandardCharsets.US_ASCII))
                || startsWith(head, n, "<HEAD".getBytes(StandardCharsets.US_ASCII))
                || startsWith(head, n, "<BODY".getBytes(StandardCharsets.US_ASCII))
                || startsWith(head, n, "<html".getBytes(StandardCharsets.US_ASCII))) {
            return "text/html; charset=utf-8";
        }
        return isPrintable(head, n) ? "text/plain; charset=utf-8" : "application/octet-stream";
    }

    /** 照搬 Go 的 isPrintable 判据 */
    private static boolean isPrintable(byte[] data, int n) {
        for (int i = 0; i < n; i++) {
            int b = data[i] & 0xff;
            if (b >= 0x80 && b < 0xA0) {
                return false;
            }
            if (b == 0x00 || b == 0x13) {
                return false;
            }
            if (b <= 0x1F && b != 0x09 && b != 0x0A && b != 0x0D) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWith(byte[] data, int n, byte[] prefix) {
        if (n < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    // ---- Range（parseRange 的逐行移植） ----

    record HttpRange(long start, long length) {
        String contentRange(long size) {
            return "bytes " + start + "-" + (start + length - 1) + "/" + size;
        }
    }

    /** noOverlap 对应 Go 的 errNoOverlap；返回 null 表示「语法非法，忽略 Range 并回 416」 */
    record RangeResult(List<HttpRange> ranges, boolean malformed, boolean noOverlap) {
        boolean isNoOverlap() {
            return noOverlap;
        }
    }

    static RangeResult parseRange(String spec, long size) {
        if (spec == null || spec.isEmpty()) {
            return new RangeResult(List.of(), false, false);
        }
        if (!spec.startsWith("bytes=")) {
            return new RangeResult(List.of(), true, false); // errors.New("invalid range")
        }
        List<HttpRange> ranges = new ArrayList<>();
        boolean noOverlap = false;
        for (String raw : spec.substring("bytes=".length()).split(",", -1)) {
            String ra = raw.trim();
            if (ra.isEmpty()) {
                continue;
            }
            int dash = ra.indexOf('-');
            if (dash < 0) {
                return new RangeResult(List.of(), true, false);
            }
            String start = ra.substring(0, dash).trim();
            String end = ra.substring(dash + 1).trim();
            HttpRange r;
            if (start.isEmpty()) {
                if (end.isEmpty() || end.charAt(0) == '-') {
                    return new RangeResult(List.of(), true, false);
                }
                Long i = parseNonNegative(end);
                if (i == null) {
                    return new RangeResult(List.of(), true, false);
                }
                long len = Math.min(i, size);
                r = new HttpRange(size - len, size - (size - len));
            } else {
                Long i = parseNonNegative(start);
                if (i == null) {
                    return new RangeResult(List.of(), true, false);
                }
                if (i >= size) {
                    noOverlap = true;
                    continue;
                }
                if (end.isEmpty()) {
                    r = new HttpRange(i, size - i);
                } else {
                    Long j = parseNonNegative(end);
                    if (j == null || i > j) {
                        return new RangeResult(List.of(), true, false);
                    }
                    long last = Math.min(j, size - 1);
                    r = new HttpRange(i, last - i + 1);
                }
            }
            ranges.add(r);
        }
        if (noOverlap && ranges.isEmpty()) {
            return new RangeResult(List.of(), false, true);
        }
        return new RangeResult(ranges, false, false);
    }

    /** Go 用 strconv.ParseInt(…,10,64) 且拒绝负数；带 '+' 号或前导空格之外的畸形值一律非法 */
    private static Long parseNonNegative(String s) {
        if (s.isEmpty()) {
            return null;
        }
        int i = 0;
        if (s.charAt(0) == '+' || s.charAt(0) == '-') {
            if (s.charAt(0) == '-') {
                return null;
            }
            i = 1;
        }
        if (i >= s.length()) {
            return null;
        }
        long v = 0;
        for (; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            v = v * 10 + (c - '0');
            if (v > Long.MAX_VALUE / 2) {
                return null; // 溢出即视为非法，与 Go 的 ErrRange 效果一致
            }
        }
        return v;
    }

    static long sumRangesSize(List<HttpRange> ranges) {
        long total = 0;
        for (HttpRange r : ranges) {
            total += r.length();
        }
        return total;
    }

    // ---- 前置条件（checkPreconditions 的移植） ----

    static final int COND_NONE = 0, COND_TRUE = 1, COND_FALSE = 2;

    /** Go 的 scanETag：允许 W/ 前缀，必须成对引号 */
    static String scanETag(String s) {
        s = s.trim();
        int start = 0;
        if (s.startsWith("W/")) {
            start = 2;
        }
        if (s.length() - start < 2 || s.charAt(start) != '"') {
            return "";
        }
        for (int i = start + 1; i < s.length(); i++) {
            int c = s.charAt(i) & 0xff;
            if (c == 0x21 || (c >= 0x23 && c <= 0x7E) || c >= 0x80) {
                continue;
            }
            if (c == '"') {
                return s.substring(0, i + 1);
            }
            return "";
        }
        return "";
    }

    /** Go 的 checkIfMatch：无 If-Match 头即 condNone；有头但响应没 ETag 时永不匹配 → condFalse（FileServer 从不发 ETag） */
    static int checkIfMatch(String im, String responseEtag) {
        if (im == null || im.isEmpty()) {
            return COND_NONE;
        }
        String buf = im;
        while (true) {
            buf = buf.trim();
            if (buf.isEmpty()) {
                break;
            }
            if (buf.charAt(0) == ',') {
                buf = buf.substring(1);
                continue;
            }
            if (buf.charAt(0) == '*') {
                return COND_TRUE;
            }
            String etag = scanETag(buf);
            if (etag.isEmpty()) {
                break;
            }
            if (etagStrongMatch(etag, responseEtag)) {
                return COND_TRUE;
            }
            buf = buf.substring(etag.length());
        }
        return COND_FALSE;
    }

    /** Go 的 checkIfUnmodifiedSince：时间戳同样截断到秒 */
    static int checkIfUnmodifiedSince(String ius, long modtimeMillis) {
        if (ius == null || ius.isEmpty() || modtimeMillis == 0) {
            return COND_NONE;
        }
        Long t = parseHttpDate(ius);
        if (t == null) {
            return COND_NONE;
        }
        return modtimeMillis / 1000L <= t / 1000L ? COND_TRUE : COND_FALSE;
    }

    /** 强比较：完全相等，响应无 ETag 时永不成立 */
    static boolean etagStrongMatch(String a, String b) {
        return b != null && !b.isEmpty() && a.equals(b);
    }

    /** 弱比较：忽略 W/ 前缀，响应无 ETag 时永不成立 */
    static boolean etagWeakMatch(String a, String b) {
        return b != null && !b.isEmpty() && stripWeak(a).equals(stripWeak(b));
    }

    static int checkIfNoneMatch(String inm, String responseEtag) {
        if (inm == null || inm.isEmpty()) {
            return COND_NONE;
        }
        String buf = inm;
        while (true) {
            buf = buf.trim();
            if (buf.isEmpty()) {
                break;
            }
            if (buf.charAt(0) == ',') {
                buf = buf.substring(1);
                continue;
            }
            if (buf.charAt(0) == '*') {
                return COND_FALSE;
            }
            String etag = scanETag(buf);
            if (etag.isEmpty()) {
                break;
            }
            if (etagWeakMatch(etag, responseEtag)) {
                return COND_FALSE;
            }
            buf = buf.substring(etag.length());
        }
        return COND_TRUE;
    }

    private static String stripWeak(String etag) {
        return etag.startsWith("W/") ? etag.substring(2) : etag;
    }

    static int checkIfModifiedSince(String ims, long modtimeMillis) {
        if (ims == null || ims.isEmpty() || modtimeMillis == 0) {
            return COND_NONE;
        }
        Long t = parseHttpDate(ims);
        if (t == null) {
            return COND_NONE;
        }
        // Last-Modified 只有秒精度，比较前同样截断
        return modtimeMillis / 1000L <= t / 1000L ? COND_FALSE : COND_TRUE;
    }

    /** If-Range：先看 ETag 强比较（无 ETag 即不匹配），否则按秒比较修改时间 */
    static int checkIfRange(String ifRange, String responseEtag, long modtimeMillis) {
        if (ifRange == null || ifRange.isEmpty()) {
            return COND_NONE;
        }
        String etag = scanETag(ifRange);
        if (!etag.isEmpty()) {
            return etagStrongMatch(etag, responseEtag) ? COND_TRUE : COND_FALSE;
        }
        if (modtimeMillis == 0) {
            return COND_FALSE;
        }
        Long t = parseHttpDate(ifRange);
        if (t == null) {
            return COND_FALSE;
        }
        return t / 1000L == modtimeMillis / 1000L ? COND_TRUE : COND_FALSE;
    }
}
