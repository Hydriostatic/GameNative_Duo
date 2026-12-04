package app.gamenative.companion.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Finds where a Windows module (the game's .exe or a .dll such as mono.dll) sits in the
 * process's memory.
 *
 * <p>Wine maps a PE file straight from disk only when its sections are page-aligned, so the module
 * often shows up in /proc/PID/maps as anonymous memory with no path. Two strategies:
 * <ol>
 *   <li>a file-backed mapping whose file name matches;</li>
 *   <li>a scan of 64 KiB-aligned regions for PE headers, matched by the export-table name (DLLs)
 *       or, for the main executable, by being the one image without the DLL flag.</li>
 * </ol>
 */
public final class ModuleLocator {
    private ModuleLocator() {}

    public static final class Module {
        public final String name;
        public final long base;
        public final long size;
        public final int pointerSize;      // 4 or 8, from the PE header (0 if not a PE image)
        public final long timeDateStamp;   // PE link time, usable as a build fingerprint (-1 if unknown)

        Module(String name, long base, long size, int pointerSize, long timeDateStamp) {
            this.name = name; this.base = base; this.size = size;
            this.pointerSize = pointerSize; this.timeDateStamp = timeDateStamp;
        }

        @Override public String toString() {
            return name + "@0x" + Long.toHexString(base) + " size=0x" + Long.toHexString(size)
                + " ptr=" + pointerSize + " stamp=0x" + Long.toHexString(timeDateStamp);
        }
    }

    static final class PeInfo {
        int pointerSize; boolean isDll; long sizeOfImage; long stamp; String exportName;
    }

    /**
     * @param name        module file name, e.g. "PSY.exe" or "mono.dll"
     * @param isMainExe   true when {@code name} is the process's own executable
     */
    public static Module find(MemorySource mem, List<ProcFs.Region> maps, String name, boolean isMainExe) {
        String want = name.toLowerCase(Locale.ROOT);

        // 1) file-backed mapping
        long lo = Long.MAX_VALUE, hi = 0;
        for (ProcFs.Region r : maps) {
            if (r.path.isEmpty()) continue;
            String p = r.path;
            int cut = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'));
            if (p.substring(cut + 1).toLowerCase(Locale.ROOT).equals(want)) {
                lo = Math.min(lo, r.start);
                hi = Math.max(hi, r.end);
            }
        }
        if (lo != Long.MAX_VALUE) {
            PeInfo pe = readPe(mem, lo);
            if (pe != null) return new Module(name, lo, pe.sizeOfImage, pe.pointerSize, pe.stamp);
            return new Module(name, lo, hi - lo, 0, -1);
        }

        // 2) PE header scan
        Module exeCandidate = null;
        for (ProcFs.Region r : maps) {
            if (!r.readable() || (r.start & 0xFFFF) != 0) continue;
            PeInfo pe = readPe(mem, r.start);
            if (pe == null) continue;
            if (pe.exportName != null && pe.exportName.toLowerCase(Locale.ROOT).equals(want)) {
                return new Module(name, r.start, pe.sizeOfImage, pe.pointerSize, pe.stamp);
            }
            if (isMainExe && !pe.isDll && exeCandidate == null) {
                exeCandidate = new Module(name, r.start, pe.sizeOfImage, pe.pointerSize, pe.stamp);
            }
        }
        return exeCandidate;
    }

    static PeInfo readPe(MemorySource mem, long base) {
        try {
            byte[] h = mem.read(base, 0x400);
            if (h[0] != 'M' || h[1] != 'Z') return null;
            int lfanew = (int) MemorySource.LE.u32(h, 0x3C);
            if (lfanew < 0x40 || lfanew > 0x400 - 0x88) return null;
            if (h[lfanew] != 'P' || h[lfanew + 1] != 'E' || h[lfanew + 2] != 0 || h[lfanew + 3] != 0) return null;
            int coff = lfanew + 4;
            int machine = MemorySource.LE.u16(h, coff);
            PeInfo pe = new PeInfo();
            pe.stamp = MemorySource.LE.u32(h, coff + 4);
            pe.isDll = (MemorySource.LE.u16(h, coff + 18) & 0x2000) != 0;
            int opt = coff + 20;
            int magic = MemorySource.LE.u16(h, opt);
            if (magic == 0x20b) pe.pointerSize = 8;
            else if (magic == 0x10b) pe.pointerSize = 4;
            else return null;
            if (machine != 0x8664 && machine != 0x14c) return null;
            pe.sizeOfImage = MemorySource.LE.u32(h, opt + 56);
            int dataDir = opt + (pe.pointerSize == 8 ? 112 : 96);
            long exportRva = MemorySource.LE.u32(h, dataDir);
            if (exportRva != 0 && exportRva < pe.sizeOfImage) {
                try {
                    byte[] ed = mem.read(base + exportRva, 40);
                    long nameRva = MemorySource.LE.u32(ed, 12);
                    if (nameRva != 0 && nameRva < pe.sizeOfImage) pe.exportName = readCString(mem, base + nameRva, 128);
                } catch (IOException ignored) { }
            }
            return pe;
        } catch (IOException e) {
            return null;
        }
    }

    static String readCString(MemorySource mem, long addr, int max) throws IOException {
        byte[] b = mem.read(addr, max);
        int n = 0;
        while (n < max && b[n] != 0) n++;
        return new String(b, 0, n, StandardCharsets.US_ASCII);
    }
}
