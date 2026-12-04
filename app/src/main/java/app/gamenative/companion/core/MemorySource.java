package app.gamenative.companion.core;

import java.io.IOException;

/** Random-access view of a game process's address space. */
public interface MemorySource extends AutoCloseable {
    /** Reads exactly {@code len} bytes at {@code address} into {@code dst}; throws if any byte is unreadable. */
    void read(long address, byte[] dst, int off, int len) throws IOException;

    @Override
    void close();

    default byte[] read(long address, int len) throws IOException {
        byte[] b = new byte[len];
        read(address, b, 0, len);
        return b;
    }

    default long readU32(long address) throws IOException {
        byte[] b = read(address, 4);
        return LE.u32(b, 0);
    }

    default long readU64(long address) throws IOException {
        byte[] b = read(address, 8);
        return LE.u64(b, 0);
    }

    default long readPointer(long address, int pointerSize) throws IOException {
        return pointerSize == 4 ? readU32(address) : readU64(address);
    }

    /** Little-endian helpers (x86 and x86-64 guests are always little-endian). */
    final class LE {
        private LE() {}
        public static int u16(byte[] b, int o) { return (b[o] & 0xff) | (b[o + 1] & 0xff) << 8; }
        public static long u32(byte[] b, int o) {
            return (b[o] & 0xffL) | (b[o + 1] & 0xffL) << 8 | (b[o + 2] & 0xffL) << 16 | (b[o + 3] & 0xffL) << 24;
        }
        public static long u64(byte[] b, int o) { return u32(b, o) | u32(b, o + 4) << 32; }
    }
}
