package app.gamenative.companion.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Small helpers over /proc for finding the game's process and its memory regions. */
public final class ProcFs {
    private ProcFs() {}

    public static final class Region {
        public final long start, end;
        public final String perms;
        public final String path; // "" for anonymous memory

        Region(long start, long end, String perms, String path) {
            this.start = start; this.end = end; this.perms = perms; this.path = path;
        }

        public boolean readable() { return perms.length() > 0 && perms.charAt(0) == 'r'; }
        public long size() { return end - start; }
        @Override public String toString() {
            return Long.toHexString(start) + "-" + Long.toHexString(end) + " " + perms + " " + path;
        }
    }

    /** Lower-cased file name without directories or a trailing ".exe". */
    public static String normalizeExe(String name) {
        String t = name.trim();
        if (t.startsWith("\"")) t = t.substring(1);
        if (t.endsWith("\"")) t = t.substring(0, t.length() - 1);
        int cut = Math.max(t.lastIndexOf('/'), t.lastIndexOf('\\'));
        String base = t.substring(cut + 1).toLowerCase(Locale.ROOT);
        return base.endsWith(".exe") ? base.substring(0, base.length() - 4) : base;
    }

    /**
     * Process ids whose command line runs one of {@code exeNames}. Wine puts the Windows path of
     * the executable into argv, so "C:\\Games\\PSY.exe" matches "PSY.exe". Newest process first.
     */
    public static List<Integer> findPids(List<String> exeNames) {
        List<String> wanted = new ArrayList<>();
        for (String n : exeNames) wanted.add(normalizeExe(n));
        List<Integer> out = new ArrayList<>();
        List<Integer> secondary = new ArrayList<>();
        File[] dirs = new File("/proc").listFiles();
        if (dirs == null) return out;
        int self = selfPid();
        for (File d : dirs) {
            int pid;
            try { pid = Integer.parseInt(d.getName()); } catch (NumberFormatException e) { continue; }
            if (pid == self) continue;
            String cmd;
            try { cmd = new String(Files.readAllBytes(new File(d, "cmdline").toPath()), StandardCharsets.UTF_8); }
            catch (IOException | SecurityException e) { continue; }
            if (cmd.isEmpty()) continue;
            // A launcher such as winhandler.exe or start.exe can carry the game's path as an
            // argument, so a process whose *first* .exe argument is the game ranks first.
            boolean seenExe = false;
            for (String arg : cmd.split("\u0000")) {
                if (arg.isEmpty()) continue;
                boolean isExe = arg.toLowerCase(Locale.ROOT).trim().replace("\"", "").endsWith(".exe");
                if (wanted.contains(normalizeExe(arg))) {
                    (seenExe ? secondary : out).add(pid);
                    break;
                }
                if (isExe) seenExe = true;
            }
        }
        out.sort((a, b) -> Integer.compare(b, a));
        secondary.sort((a, b) -> Integer.compare(b, a));
        out.addAll(secondary);
        return out;
    }

    public static boolean isAlive(int pid) {
        return new File("/proc/" + pid + "/mem").exists();
    }

    private static int selfPid() {
        try { return Integer.parseInt(new File("/proc/self").getCanonicalFile().getName()); }
        catch (Exception e) { return -1; }
    }

    public static List<Region> readMaps(int pid) throws IOException {
        List<Region> out = new ArrayList<>();
        for (String line : Files.readAllLines(new File("/proc/" + pid + "/maps").toPath(), StandardCharsets.UTF_8)) {
            Region r = parseMapsLine(line);
            if (r != null) out.add(r);
        }
        return out;
    }

    static Region parseMapsLine(String line) {
        // 7f12a000-7f12b000 r-xp 00000000 fd:01 1234   /path/with spaces/file.dll
        String[] f = line.trim().split("\\s+", 6);
        if (f.length < 5) return null;
        int dash = f[0].indexOf('-');
        if (dash < 0) return null;
        try {
            long s = Long.parseUnsignedLong(f[0].substring(0, dash), 16);
            long e = Long.parseUnsignedLong(f[0].substring(dash + 1), 16);
            return new Region(s, e, f[1], f.length == 6 ? f[5].trim() : "");
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
