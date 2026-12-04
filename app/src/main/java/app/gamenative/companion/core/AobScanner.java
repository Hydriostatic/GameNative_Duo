package app.gamenative.companion.core;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** Array-of-bytes signature scan ("48 8B 05 ?? ?? ?? ??"), Cheat Engine syntax. */
public final class AobScanner {
    private AobScanner() {}

    /** Returns pattern bytes; -1 marks a wildcard. */
    public static int[] compile(String pattern) {
        String[] t = pattern.trim().split("\\s+");
        if (t.length == 0 || t[0].isEmpty()) throw new IllegalArgumentException("empty aob");
        int[] out = new int[t.length];
        for (int i = 0; i < t.length; i++) {
            String s = t[i].toLowerCase(Locale.ROOT);
            if (s.equals("?") || s.equals("??") || s.equals("*")) out[i] = -1;
            else if (s.length() == 2) out[i] = Integer.parseInt(s, 16);
            else throw new IllegalArgumentException("bad aob token '" + t[i] + "'");
        }
        if (out[0] == -1) throw new IllegalArgumentException("aob must not start with a wildcard");
        return out;
    }

    /** First match inside [start, end), or -1. Unreadable pages are skipped. */
    public static long scan(MemorySource mem, long start, long end, int[] pat) {
        List<Long> h = scanAll(mem, start, end, pat, 1);
        return h.isEmpty() ? -1 : h.get(0);
    }

    /** Up to {@code maxHits} matches inside [start, end). */
    public static List<Long> scanAll(MemorySource mem, long start, long end, int[] pat, int maxHits) {
        List<Long> hits = new java.util.ArrayList<>();
        final int chunk = 1 << 20;
        byte[] buf = new byte[chunk + pat.length];
        for (long a = start; a < end; a += chunk) {
            int len = (int) Math.min(chunk + pat.length - 1, end - a);
            if (len < pat.length) break;
            int got = readSome(mem, a, buf, len);
            if (got < pat.length) continue;
            int lim = got - pat.length;
            outer:
            for (int i = 0; i <= lim; i++) {
                if ((buf[i] & 0xff) != pat[0]) continue;
                for (int j = 1; j < pat.length; j++) {
                    int p = pat[j];
                    if (p >= 0 && (buf[i + j] & 0xff) != p) continue outer;
                }
                hits.add(a + i);
                if (hits.size() >= maxHits) return hits;
            }
        }
        return hits;
    }

    /** Up to {@code maxHits} matches across readable regions. */
    public static List<Long> scanRegions(MemorySource mem, List<ProcFs.Region> regions, int[] pat, int maxHits) {
        List<Long> hits = new java.util.ArrayList<>();
        for (ProcFs.Region r : regions) {
            if (!r.readable() || r.path.startsWith("[v")) continue; // skip [vvar]/[vsyscall]
            hits.addAll(scanAll(mem, r.start, r.end, pat, maxHits - hits.size()));
            if (hits.size() >= maxHits) break;
        }
        return hits;
    }

    private static int readSome(MemorySource mem, long a, byte[] buf, int len) {
        try { mem.read(a, buf, 0, len); return len; }
        catch (IOException e) {
            // Fall back to page-by-page so one unmapped page does not hide the rest of the chunk.
            int ok = 0;
            for (int off = 0; off < len; off += 4096) {
                int n = Math.min(4096, len - off);
                try { mem.read(a + off, buf, off, n); ok = off + n; }
                catch (IOException e2) { return ok; }
            }
            return ok;
        }
    }
}
