package app.gamenative.companion.core;

import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Reads a Linux process's memory through /proc/PID/mem.
 *
 * <p>Under Wine + Box64/FEX, Windows guest addresses are mapped 1:1 into the host process, so a
 * Windows pointer such as 0x14001234 is read here at exactly that offset. The game process is
 * started by GameNative itself, so it runs under the same Android UID and the kernel lets us
 * open its mem file (the same access wineserver uses for ReadProcessMemory).
 */
public final class ProcMemory implements MemorySource {
    private final int pid;
    private final RandomAccessFile file;

    public ProcMemory(int pid) throws IOException {
        this.pid = pid;
        this.file = new RandomAccessFile("/proc/" + pid + "/mem", "r");
    }

    public int pid() { return pid; }

    @Override
    public synchronized void read(long address, byte[] dst, int off, int len) throws IOException {
        if (address <= 0 || address + len < address) throw new IOException("bad address 0x" + Long.toHexString(address));
        file.seek(address);
        int done = 0;
        while (done < len) {
            int n = file.read(dst, off + done, len - done);
            if (n <= 0) throw new IOException("unreadable at 0x" + Long.toHexString(address + done));
            done += n;
        }
    }

    @Override
    public void close() {
        try { file.close(); } catch (IOException ignored) { }
    }
}
