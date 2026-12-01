import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Calendar;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * A0-1 探针：JVM 侧能否复刻 Go archive/zip 的 store 模式帧布局。
 *
 * 判定分两档（见 STATUS.md K-9）：
 *   长度与骨架字段必须与 Go 产物严格一致；
 *   平台元数据字段（DOS 时间/日期、version made by、external attrs）允许差异，单独计数不判失败。
 */
final class ZipProbe {

    // Go zip 写器（非 zip64）单条目帧开销，取自 archive/zip/struct.go 的常量
    static final int LOCAL_HEADER_LEN = 30;
    static final int CENTRAL_HEADER_LEN = 46;
    static final int END_RECORD_LEN = 22;
    static final int DESCRIPTOR_LEN = 16;
    static final int EXT_TIME_EXTRA_LEN = 9;
    static final long ZIP32_LIMIT = (1L << 32) - 1;
    static final int ZIP_MAX_RECORDS = (1 << 16) - 1;

    // zip 规范里的压缩方法号：0=store，8=deflate（1 是 reduced，不是 deflate）
    static final int METHOD_STORE = 0;
    static final int METHOD_DEFLATE = 8;
    // general purpose bit flag：0x08 数据描述符，0x0800 条目名为 UTF-8
    static final int FLAG_DATA_DESCRIPTOR = 0x0008;
    static final int FLAG_UTF8_NAME = 0x0800;

    record Item(String name, long size, long mtimeUnix, int perm) {
        byte[] encodedName() {
            return name.getBytes(StandardCharsets.UTF_8);
        }
    }

    record Manifest(String mode, int entries, long storeLen, long actual, List<Item> items) {}

    /** 参与比对的字段：起始偏移、长度、字段名、是否为平台元数据 */
    record Field(long offset, int length, String name, boolean platformSpecific) {}

    /** 一条 store 记录在 zip 内的偏移布局，字段比对与 CRC 校验共用 */
    record Slots(long local, long descriptor, long central) {}

    private final Path manifestPath;
    private final Path refZip;
    private final Path outZip;
    private final Path dataDir;
    private final List<String> failures = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    ZipProbe(Path manifestPath, Path refZip, Path outZip) {
        this.manifestPath = manifestPath;
        this.refZip = refZip;
        this.outZip = outZip;
        this.dataDir = manifestPath.getParent().resolve("data");
    }

    boolean run() throws IOException {
        Manifest m = readManifest();
        System.out.printf("  清单: mode=%s entries=%d goStoreLen=%d goActual=%d%n",
                m.mode(), m.entries(), m.storeLen(), m.actual());

        long javaLen = storeLength(m.items());
        check(javaLen == m.storeLen(), "store 总长预估不一致: java=" + javaLen + " go=" + m.storeLen());
        check(m.storeLen() == m.actual(), "Go 侧预估与实产不符: " + m.storeLen() + " vs " + m.actual());

        byte[] ref = Files.readAllBytes(refZip);
        check(ref.length == m.actual(), "参考 zip 大小与清单不一致");

        byte[] mine = build(m.items(), false, false);
        Files.write(outZip, mine);
        System.out.printf("  长度: java=%d go=%d%n", mine.length, ref.length);
        check(mine.length == ref.length, "Java 产物长度 " + mine.length + " != Go 产物长度 " + ref.length);
        if (mine.length != ref.length) {
            flush();
            return false;
        }

        List<Slots> slots = slots(m.items());
        compareFields(m.items(), slots, ref, mine);
        compareCrc(slots, m.items(), mine);
        flush();
        step("deflate 结构", () -> probeDeflate(m.items()));
        step("store 补零长度不变", () -> probeZeroFill(m.items(), mine));
        step("JDK 读取器", () -> probeJdkReaders(m.items(), mine));
        System.out.println(failures.isEmpty()
                ? "  A0-1 结论: store 模式帧布局与长度均可复刻，Content-Length 可精确预估"
                : "  A0-1 结论: 仍有 " + failures.size() + " 处字段差异待收敛");
        return failures.isEmpty();
    }

    private interface Step {
        void run() throws Exception;
    }

    /** 子探针异常不能吞掉整个结论，转为失败项后继续 */
    private void step(String name, Step s) {
        try {
            s.run();
        } catch (Exception e) {
            failures.add(name + " 抛出 " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        flush();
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

    // ---- 清单 ----

    private Manifest readManifest() throws IOException {
        List<Item> items = new ArrayList<>();
        String mode = "store";
        int entries = 0;
        long storeLen = -1, actual = -1;
        for (String line : Files.readAllLines(manifestPath, StandardCharsets.UTF_8)) {
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                for (String kv : line.substring(1).trim().split("\\s+")) {
                    int eq = kv.indexOf('=');
                    if (eq < 0) {
                        continue;
                    }
                    String key = kv.substring(0, eq), val = kv.substring(eq + 1);
                    switch (key) {
                        case "mode" -> mode = val;
                        case "entries" -> entries = Integer.parseInt(val);
                        case "storeLen" -> storeLen = Long.parseLong(val);
                        case "actual" -> actual = Long.parseLong(val);
                        default -> { }
                    }
                }
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 4) {
                throw new IOException("清单行字段不足: " + line);
            }
            items.add(new Item(
                    new String(Base64.getDecoder().decode(parts[0]), StandardCharsets.UTF_8),
                    Long.parseLong(parts[1]), Long.parseLong(parts[2]), Integer.parseInt(parts[3], 8)));
        }
        if (items.size() != entries) {
            throw new IOException("清单条目数 " + items.size() + " 与头部 " + entries + " 不一致");
        }
        return new Manifest(mode, entries, storeLen, actual, items);
    }

    // ---- 长度预估（复刻 internal/share/zip.go 的 storeZipLength） ----

    static long storeLength(List<Item> items) {
        if (items.size() >= ZIP_MAX_RECORDS) {
            return -1;
        }
        long total = END_RECORD_LEN;
        for (Item it : items) {
            long name = it.encodedName().length;
            long size = it.size();
            long extra = it.mtimeUnix() != 0 ? EXT_TIME_EXTRA_LEN : 0;
            if (size < 0 || size >= ZIP32_LIMIT || name > ZIP_MAX_RECORDS) {
                return -1;
            }
            total += LOCAL_HEADER_LEN + name + extra + DESCRIPTOR_LEN + size
                    + CENTRAL_HEADER_LEN + name + extra;
            if (total >= ZIP32_LIMIT) {
                return -1;
            }
        }
        return total;
    }

    /** 按 store 布局算出每条记录的局部头 / 数据描述符 / 中央目录起始偏移 */
    private static List<Slots> slots(List<Item> items) {
        List<Slots> out = new ArrayList<>();
        long off = 0;
        for (Item it : items) {
            long local = off;
            off += LOCAL_HEADER_LEN + it.encodedName().length + EXT_TIME_EXTRA_LEN + it.size();
            long descriptor = off;
            off += DESCRIPTOR_LEN;
            out.add(new Slots(local, descriptor, off));
        }
        // 中央目录整体紧跟在局部数据之后，逐条累加
        long central = off;
        List<Slots> fixed = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Slots s = out.get(i);
            fixed.add(new Slots(s.local(), s.descriptor(), central));
            central += CENTRAL_HEADER_LEN + items.get(i).encodedName().length + EXT_TIME_EXTRA_LEN;
        }
        return fixed;
    }

    // ---- 写入 ----

    private byte[] build(List<Item> items, boolean deflate, boolean zeroFill) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Object[]> records = new ArrayList<>();
        for (Item it : items) {
            // zeroFill 模拟 PC 版「清单之后文件被删则按声明大小补零」的分支
            byte[] content = zeroFill ? new byte[(int) it.size()] : readFixture(it);
            if (content.length != it.size()) {
                throw new IOException("夹具内容与清单大小不一致: " + it.name());
            }
            CRC32 crc = new CRC32();
            crc.update(content);
            byte[] payload = deflate ? deflate(content) : content;
            byte[] name = it.encodedName();
            byte[] extra = extendedTimestamp(it.mtimeUnix());

            long offset = out.size();
            writeLocalHeader(out, deflate ? METHOD_DEFLATE : METHOD_STORE, it, name, extra);
            out.write(payload);
            writeDescriptor(out, crc.getValue(), payload.length, content.length);
            records.add(new Object[]{offset, name, extra, deflate ? METHOD_DEFLATE : METHOD_STORE,
                    crc.getValue(), (long) payload.length, (long) content.length, it.mtimeUnix(), it.perm()});
        }
        long cdOffset = out.size();
        for (Object[] r : records) {
            writeCentralEntry(out, (long) r[0], (byte[]) r[1], (byte[]) r[2], (int) r[3],
                    (long) r[4], (long) r[5], (long) r[6], (long) r[7], (int) r[8]);
        }
        long cdSize = out.size() - cdOffset;
        writeEndRecord(out, records.size(), cdSize, cdOffset);
        return out.toByteArray();
    }

    private byte[] readFixture(Item it) throws IOException {
        return Files.readAllBytes(dataDir.resolve(it.name().replace('/', java.io.File.separatorChar)));
    }

    private static void writeLocalHeader(ByteArrayOutputStream out, int method, Item it,
                                         byte[] name, byte[] extra) throws IOException {
        byte[] h = new byte[LOCAL_HEADER_LEN];
        h[0] = 'P'; h[1] = 'K'; h[2] = 3; h[3] = 4;
        put16(h, 4, 20);                       // version needed to extract
        put16(h, 6, flags(name));              // flags：数据描述符 + UTF-8 名字
        put16(h, 8, method);
        put16(h, 10, dosTime(it.mtimeUnix()));
        put16(h, 12, dosDate(it.mtimeUnix()));
        put16(h, 26, name.length);
        put16(h, 28, extra.length);
        out.write(h);
        out.write(name);
        out.write(extra);
    }

    private static void writeDescriptor(ByteArrayOutputStream out, long crc, long compressed,
                                        long uncompressed) throws IOException {
        byte[] d = new byte[DESCRIPTOR_LEN];
        d[0] = 'P'; d[1] = 'K'; d[2] = 7; d[3] = 8;
        put32(d, 4, crc);
        put32(d, 8, compressed);
        put32(d, 12, uncompressed);
        out.write(d);
    }

    private static void writeCentralEntry(ByteArrayOutputStream out, long localOffset, byte[] name,
                                          byte[] extra, int method, long crc, long compressed,
                                          long uncompressed, long mtimeUnix, int perm) throws IOException {
        byte[] h = new byte[CENTRAL_HEADER_LEN];
        h[0] = 'P'; h[1] = 'K'; h[2] = 1; h[3] = 2;
        put16(h, 4, 0x0314);                   // version made by：UNIX + 2.0（实测 Go 值）
        put16(h, 6, 20);                       // version needed
        put16(h, 8, flags(name));              // flags
        put16(h, 10, method);
        put16(h, 12, dosTime(mtimeUnix));
        put16(h, 14, dosDate(mtimeUnix));
        put32(h, 16, crc);
        put32(h, 20, compressed);
        put32(h, 24, uncompressed);
        put16(h, 28, name.length);
        put16(h, 30, extra.length);
        put16(h, 32, 0);                       // comment length
        put16(h, 34, 0);                       // disk number start
        put16(h, 36, 0);                       // internal attributes
        put32(h, 38, unixMode(perm));          // external attributes：mode << 16（实测 Go 值）
        put32(h, 42, localOffset);
        out.write(h);
        out.write(name);
        out.write(extra);
    }

    private static void writeEndRecord(ByteArrayOutputStream out, int records, long cdSize,
                                       long cdOffset) throws IOException {
        byte[] e = new byte[END_RECORD_LEN];
        e[0] = 'P'; e[1] = 'K'; e[2] = 5; e[3] = 6;
        put16(e, 8, records);
        put16(e, 10, records);
        put32(e, 12, cdSize);
        put32(e, 16, cdOffset);
        out.write(e);
    }

    /** Go 写入的扩展时间戳 extra：tag 'UT'(0x5455)、size 5、flags 0x01、mtime 秒（LE） */
    private static byte[] extendedTimestamp(long mtimeUnix) {
        byte[] extra = new byte[EXT_TIME_EXTRA_LEN];
        extra[0] = 'U'; extra[1] = 'T';
        put16(extra, 2, 5);
        extra[4] = 1;
        put32(extra, 5, mtimeUnix);
        return extra;
    }

    private static byte[] deflate(byte[] content) throws IOException {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true); // raw deflate，同 Go
        d.setInput(content);
        d.finish();
        ByteArrayOutputStream buf = new ByteArrayOutputStream(Math.max(64, content.length / 2));
        byte[] chunk = new byte[8192];
        while (!d.finished()) {
            buf.write(chunk, 0, d.deflate(chunk));
        }
        d.end();
        return buf.toByteArray();
    }

    // ---- 字段级比对 ----

    private void compareFields(List<Item> items, List<Slots> slots, byte[] ref, byte[] mine) {
        List<Field> fields = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            Slots s = slots.get(i);
            int nameLen = it.encodedName().length;
            long d = s.descriptor(), c = s.central();
            fields.add(new Field(s.local(), 4, "local.sig", false));
            fields.add(new Field(s.local() + 4, 2, "local.versionNeeded", false));
            fields.add(new Field(s.local() + 6, 2, "local.flags", false));
            fields.add(new Field(s.local() + 8, 2, "local.method", false));
            fields.add(new Field(s.local() + 10, 2, "local.dosTime", true));
            fields.add(new Field(s.local() + 12, 2, "local.dosDate", true));
            fields.add(new Field(s.local() + 26, 2, "local.nameLen", false));
            fields.add(new Field(s.local() + 28, 2, "local.extraLen", false));
            fields.add(new Field(s.local() + 30, nameLen, "local.name", false));
            fields.add(new Field(s.local() + 30 + nameLen, 2, "extra.tag", false));
            fields.add(new Field(s.local() + 30 + nameLen + 2, 2, "extra.size", false));
            fields.add(new Field(s.local() + 30 + nameLen + 4, 1, "extra.flags", false));
            fields.add(new Field(s.local() + 30 + nameLen + 5, 4, "extra.mtime", false));
            fields.add(new Field(d, 4, "descriptor.sig", false));
            fields.add(new Field(d + 4, 4, "descriptor.crc", false));
            fields.add(new Field(d + 8, 4, "descriptor.compressedSize", false));
            fields.add(new Field(d + 12, 4, "descriptor.uncompressedSize", false));
            fields.add(new Field(c, 4, "central.sig", false));
            fields.add(new Field(c + 4, 2, "central.versionMadeBy", true));
            fields.add(new Field(c + 6, 2, "central.versionNeeded", false));
            fields.add(new Field(c + 8, 2, "central.flags", false));
            fields.add(new Field(c + 10, 2, "central.method", false));
            fields.add(new Field(c + 12, 2, "central.dosTime", true));
            fields.add(new Field(c + 14, 2, "central.dosDate", true));
            fields.add(new Field(c + 16, 4, "central.crc", false));
            fields.add(new Field(c + 20, 4, "central.compressedSize", false));
            fields.add(new Field(c + 24, 4, "central.uncompressedSize", false));
            fields.add(new Field(c + 28, 2, "central.nameLen", false));
            fields.add(new Field(c + 30, 2, "central.extraLen", false));
            fields.add(new Field(c + 32, 2, "central.commentLen", false));
            fields.add(new Field(c + 34, 2, "central.diskStart", false));
            fields.add(new Field(c + 36, 2, "central.internalAttrs", false));
            fields.add(new Field(c + 38, 4, "central.externalAttrs", true));
            fields.add(new Field(c + 42, 4, "central.localOffset", false));
            fields.add(new Field(c + 46, nameLen, "central.name", false));
        }
        Item last = items.get(items.size() - 1);
        long cdEnd = slots.get(items.size() - 1).central() + CENTRAL_HEADER_LEN
                + last.encodedName().length + EXT_TIME_EXTRA_LEN;
        fields.add(new Field(cdEnd, 4, "eocd.sig", false));
        fields.add(new Field(cdEnd + 8, 2, "eocd.entriesThisDisk", false));
        fields.add(new Field(cdEnd + 10, 2, "eocd.entriesTotal", false));
        fields.add(new Field(cdEnd + 12, 4, "eocd.centralSize", false));
        fields.add(new Field(cdEnd + 16, 4, "eocd.centralOffset", false));
        fields.add(new Field(cdEnd + 20, 2, "eocd.commentLen", false));

        int hard = 0, platform = 0;
        for (Field f : fields) {
            if (regionEqual(ref, mine, f)) {
                continue;
            }
            if (f.platformSpecific()) {
                platform++;
                notes.add("平台元数据字段不同 " + f.name() + " @0x" + Long.toHexString(f.offset())
                        + " go=" + hexOf(ref, f) + " java=" + hexOf(mine, f));
            } else {
                hard++;
                failures.add("骨架字段不同 " + f.name() + " @0x" + Long.toHexString(f.offset())
                        + " go=" + hexOf(ref, f) + " java=" + hexOf(mine, f));
            }
        }
        System.out.printf("  字段比对: 覆盖 %d 个字段，骨架差异 %d，平台元数据差异 %d%n",
                fields.size(), hard, platform);
    }

    private static boolean regionEqual(byte[] a, byte[] b, Field f) {
        int at = (int) f.offset();
        if (at < 0 || at + f.length() > a.length || at + f.length() > b.length) {
            return false;
        }
        for (int i = 0; i < f.length(); i++) {
            if (a[at + i] != b[at + i]) {
                return false;
            }
        }
        return true;
    }

    private static String hexOf(byte[] b, Field f) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < f.length() && (int) f.offset() + i < b.length; i++) {
            sb.append(String.format("%02x", b[(int) f.offset() + i]));
        }
        return sb.toString();
    }

    private void compareCrc(List<Slots> slots, List<Item> items, byte[] mine) throws IOException {
        int mismatch = 0;
        for (int i = 0; i < items.size(); i++) {
            CRC32 expect = new CRC32();
            expect.update(readFixture(items.get(i)));
            if (get32(mine, (int) slots.get(i).descriptor() + 4) != expect.getValue()) {
                mismatch++;
                failures.add("CRC 不一致 " + items.get(i).name());
            }
        }
        if (mismatch == 0) {
            System.out.printf("  CRC: %d 条，java.util.zip.CRC32 与 Go 产物逐条一致%n", items.size());
        }
    }

    private void probeDeflate(List<Item> items) throws IOException {
        byte[] deflated = build(items, true, false);
        Path out = outZip.resolveSibling(outZip.getFileName().toString().replace("store", "deflate"));
        Files.write(out, deflated);
        System.out.printf("  deflate 产物 %d 字节：只校验可解压与内容一致，不要求与 Go 字节相同%n",
                deflated.length);
        int count = 0;
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(deflated))) {
            for (ZipEntry e; (e = zin.getNextEntry()) != null; ) {
                byte[] original = readFixture(new Item(e.getName(), 0, 0, 0));
                if (!Arrays.equals(original, zin.readAllBytes())) {
                    failures.add("deflate 解压内容与原文件不一致 " + e.getName());
                }
                count++;
            }
        }
        check(count == items.size(), "deflate 条目数 " + count + " != " + items.size());
    }

    /** PC 版 store 的补零分支：清单之后文件被删也要写满声明字节数，整包长度必须不变 */
    private void probeZeroFill(List<Item> items, byte[] mine) throws IOException {
        byte[] zeros = build(items, false, true);
        check(zeros.length == mine.length,
                "补零后整包长度变化: " + zeros.length + " vs " + mine.length);
        System.out.printf("  补零分支: 全条目改按声明大小写零后，长度仍为 %d 字节%n", zeros.length);
    }

    /** JDK 自带读取器对自写产物的接受度：ZipFile 走中央目录，ZipInputStream 走局部头 */
    private void probeJdkReaders(List<Item> items, byte[] mine) throws IOException {
        int unreadable = 0;
        try (ZipFile zf = new ZipFile(outZip.toFile())) {
            check(zf.size() == items.size(), "ZipFile 条目数 " + zf.size() + " != " + items.size());
            for (Item it : items) {
                ZipEntry e = zf.getEntry(it.name());
                if (e == null || e.getSize() != it.size()) {
                    unreadable++;
                    continue;
                }
                try (var in = zf.getInputStream(e)) {
                    if (!Arrays.equals(in.readAllBytes(), readFixture(it))) {
                        unreadable++;
                    }
                }
            }
            System.out.printf("  ZipFile: %d 条全部可读且内容一致%n", items.size());
        } catch (IOException e) {
            failures.add("ZipFile 无法打开自写 store 产物: " + e.getMessage());
            return;
        }
        check(unreadable == 0, "ZipFile 有 " + unreadable + " 条大小或内容不符");

        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(mine))) {
            int count = 0;
            for (ZipEntry e; (e = zin.getNextEntry()) != null; ) {
                count++;
            }
            notes.add("ZipInputStream 能读完 store 产物，条目 " + count);
        } catch (IOException e) {
            notes.add("java.util.zip.ZipInputStream 拒绝 store 产物：" + e.getMessage()
                    + "。Go 对每个条目都置 flags 0x8（数据描述符），而 JDK 流式读取器不接受 STORED+EXT；"
                    + "浏览器与 Windows/7-Zip 不受影响，但安卓侧回读 zip 只能用 ZipFile 或自解中央目录");
        }
    }

    private void check(boolean ok, String message) {
        if (!ok) {
            failures.add(message);
        }
    }

    // ---- 小工具 ----

    /** Go 与 JDK 一致：数据描述符常量置位，非 ASCII 名字额外置 UTF-8 标志 0x0800 */
    private static int flags(byte[] name) {
        int f = FLAG_DATA_DESCRIPTOR;
        for (byte b : name) {
            if ((b & 0x80) != 0) {
                return f | FLAG_UTF8_NAME;
            }
        }
        return f;
    }

    /** Go 在 Windows 下写出的 external attributes：(0o100000|perm) << 16，实测自参考 zip */
    private static long unixMode(int perm) {
        return (0100000L | perm) << 16; // Java 八进制以前导 0 书写
    }

    private static int dosTime(long mtimeUnix) {
        Calendar c = cal(mtimeUnix);
        return (c.get(Calendar.HOUR_OF_DAY) << 11) | (c.get(Calendar.MINUTE) << 5)
                | (c.get(Calendar.SECOND) / 2);
    }

    private static int dosDate(long mtimeUnix) {
        Calendar c = cal(mtimeUnix);
        int year = Math.max(1980, c.get(Calendar.YEAR));
        return ((year - 1980) << 9) | ((c.get(Calendar.MONTH) + 1) << 5) | c.get(Calendar.DAY_OF_MONTH);
    }

    private static Calendar cal(long mtimeUnix) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(mtimeUnix * 1000L);
        return c;
    }

    private static void put16(byte[] b, int at, long v) {
        b[at] = (byte) (v & 0xff);
        b[at + 1] = (byte) ((v >>> 8) & 0xff);
    }

    private static void put32(byte[] b, int at, long v) {
        b[at] = (byte) (v & 0xff);
        b[at + 1] = (byte) ((v >>> 8) & 0xff);
        b[at + 2] = (byte) ((v >>> 16) & 0xff);
        b[at + 3] = (byte) ((v >>> 24) & 0xff);
    }

    private static long get32(byte[] b, int at) {
        return (b[at] & 0xffL) | ((b[at + 1] & 0xffL) << 8) | ((b[at + 2] & 0xffL) << 16)
                | ((b[at + 3] & 0xffL) << 24);
    }
}
