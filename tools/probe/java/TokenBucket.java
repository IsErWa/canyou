import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 令牌桶限速（A0-2 探针被测方，A2-4 对齐 internal/bandwidth/limiter.go 的起点）。
 *
 * 探针阶段只要求两件事：0 表示不限速；非 0 时下行与上行各自独立生效，
 * 且都不能破坏 Range 响应的头部与实体长度。
 * PC 版还有 per-IP 与 total 双层，那部分留给 A2-4 用同一批用例对齐。
 */
final class TokenBucket {

    private final long ratePerSec;
    private long available;
    private long lastNanos;

    TokenBucket(long ratePerSec) {
        this.ratePerSec = ratePerSec;
        this.lastNanos = System.nanoTime();
    }

    boolean unlimited() {
        return ratePerSec <= 0;
    }

    synchronized void acquire(int bytes) {
        if (unlimited() || bytes <= 0) {
            return;
        }
        while (true) {
            refill();
            if (available >= bytes) {
                available -= bytes;
                return;
            }
            long need = bytes - available;
            long waitMillis = Math.max(1, need * 1000L / ratePerSec);
            try {
                wait(waitMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void refill() {
        long now = System.nanoTime();
        long delta = now - lastNanos;
        if (delta <= 0) {
            return;
        }
        lastNanos = now;
        long gain = delta / 1_000_000L * ratePerSec / 1000L;
        if (gain > 0) {
            available = Math.min(ratePerSec, available + gain); // 桶容量 1 秒，不允许攒出突发
        }
    }

    /** 上行读取也要计入同一额度：PC 版把 multipart 表单开销一并计额 */
    InputStream wrap(InputStream in) {
        if (unlimited()) {
            return in;
        }
        return new InputStream() {
            @Override
            public int read() throws IOException {
                int b = in.read();
                if (b >= 0) {
                    acquire(1);
                }
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = in.read(b, off, Math.min(len, 8192));
                if (n > 0) {
                    acquire(n);
                }
                return n;
            }
        };
    }

    OutputStream wrap(OutputStream out) {
        if (unlimited()) {
            return out;
        }
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                acquire(1);
                out.write(b);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                acquire(len);
                out.write(b, off, len);
            }

            @Override
            public void flush() throws IOException {
                out.flush();
            }
        };
    }
}
