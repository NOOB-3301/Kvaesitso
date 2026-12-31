package dev.arka.quark;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Messages to and from Blood. Codes are listed in core.blood; the hundreds digit names the feature. */
final class Bridge {
    static volatile Home home;

    /** Called by Blood on its render thread. */
    static void call(int code, byte[] data) {
        Home h = home;
        if (h != null) h.receive(code, new In(data));
    }

    /** A message from Blood. */
    static final class In {
        private final ByteBuffer data;

        In(byte[] b) { data = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }

        boolean more() { return data.hasRemaining(); }
        int u32() { return data.getInt(); }
        long i64() { return data.getLong(); }

        byte[] blob() {
            byte[] b = new byte[data.getInt()];
            data.get(b);
            return b;
        }

        String text() { return new String(blob(), StandardCharsets.UTF_8); }
    }

    /** A message being written: little-endian, strings are a length and UTF-8. */
    static final class Out extends ByteArrayOutputStream {
        Out() { super(256); }
        Out(int size) { super(size); }

        Out u32(int v) {
            write(v); write(v >> 8); write(v >> 16); write(v >> 24);
            return this;
        }

        Out i64(long v) { return u32((int) v).u32((int) (v >> 32)); }

        Out blob(byte[] b) {
            u32(b.length);
            write(b, 0, b.length);
            return this;
        }

        Out text(String s) { return blob((s == null ? "" : s).getBytes(StandardCharsets.UTF_8)); }
    }
}
