package app.gamenative.companion.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Linux test for the companion core: runs fakegame.exe (see fakegame.c) as a real process and
 * checks that HP tracks damage, healing, heap moves and a full game restart.
 *
 *   java CompanionCoreTest <path to fakegame.exe> <path to pack-dir>
 */
public final class CompanionCoreTest {
    static int failures = 0;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
        if (!ok) failures++;
    }

    static final class Game implements AutoCloseable {
        final Process p; final Writer in; final BufferedReader out;
        Game(String exe) throws Exception {
            p = new ProcessBuilder(exe).redirectErrorStream(true).start();
            in = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8);
            out = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            String l = out.readLine();
            if (l == null || !l.startsWith("ready")) throw new IllegalStateException("game did not start: " + l);
        }
        String cmd(String c) throws Exception { in.write(c + "\n"); in.flush(); return out.readLine(); }
        @Override public void close() { p.destroyForcibly(); try { p.waitFor(); } catch (InterruptedException ignored) { } }
    }

    /** Waits until the session reports the expected hp/max (live), or times out. */
    static CompanionSession.Snapshot await(LinkedBlockingQueue<CompanionSession.Snapshot> q,
                                           CompanionSession session, double hp, double max) throws Exception {
        long until = System.currentTimeMillis() + 4000;
        CompanionSession.Snapshot s = session.lastSnapshot();
        while (System.currentTimeMillis() < until) {
            if (s != null && s.state == CompanionSession.State.ATTACHED) {
                CompanionSession.Reading h = s.get("hp"), m = s.get("hpMax");
                if (h.live && m.live && h.value == hp && m.value == max) return s;
            }
            CompanionSession.Snapshot n = q.poll(100, TimeUnit.MILLISECONDS);
            if (n != null) s = n;
        }
        return s;
    }

    static boolean is(CompanionSession.Snapshot s, double hp, double max) {
        return s != null && s.state == CompanionSession.State.ATTACHED && s.get("hp").live && s.get("hpMax").live
            && s.get("hp").value == hp && s.get("hpMax").value == max;
    }

    static String describe(CompanionSession.Snapshot s) {
        if (s == null) return "no snapshot";
        return s.state + " pid=" + s.pid + " hp=" + s.get("hp").value + (s.get("hp").live ? "" : "(stale)")
            + " max=" + s.get("hpMax").value + " [" + s.detail + "]";
    }

    public static void main(String[] args) throws Exception {
        String exe = new File(args[0]).getAbsolutePath();
        File packDir = new File(args[1]);

        PackRegistry reg = new PackRegistry();
        reg.addDirectory(packDir);
        check(reg.errors().isEmpty(), "packs parse " + reg.errors());
        unitTests(reg);

        for (String packId : Arrays.asList("fakegame-chain", "fakegame-aob")) {
            System.out.println("--- live test with pack " + packId);
            CompanionPack pack = null;
            for (File f : packDir.listFiles()) {
                File j = new File(f, "pack.json");
                if (f.getName().equals(packId)) pack = CompanionPack.parse(new String(Files.readAllBytes(j.toPath()), StandardCharsets.UTF_8));
            }
            LinkedBlockingQueue<CompanionSession.Snapshot> q = new LinkedBlockingQueue<>();
            CompanionSession session = new CompanionSession(pack, q::add, m -> System.out.println("    log: " + m));
            session.start();

            // decoy: a "launcher" whose arguments mention the game, like winhandler.exe "C:\\game.exe"
            Process decoy = new ProcessBuilder("python3", "-c", "import time; time.sleep(60)", "winhandler.exe", "fakegame.exe").start();

            int firstPid;
            try (Game g = new Game(exe)) {
                CompanionSession.Snapshot s = await(q, session, 120, 150);
                check(is(s, 120, 150), "start: reads hp 120/150 -> " + describe(s));
                check(s.pid == g.p.pid(), "attached to the game, not the launcher decoy (pid " + s.pid + ")");
                firstPid = s.pid;

                g.cmd("d 35");
                s = await(q, session, 85, 150);
                check(is(s, 85, 150), "damage 35 -> " + describe(s));

                g.cmd("h 20");
                s = await(q, session, 105, 150);
                check(is(s, 105, 150), "heal 20 -> " + describe(s));

                g.cmd("h 999");
                s = await(q, session, 150, 150);
                check(is(s, 150, 150), "heal past max clamps at max -> " + describe(s));

                g.cmd("r");
                g.cmd("d 1");
                s = await(q, session, 149, 150);
                check(is(s, 149, 150), "stats object moved on the heap, chain follows -> " + describe(s));

                g.cmd("m 200");
                s = await(q, session, 149, 200);
                check(is(s, 149, 200), "max HP change -> " + describe(s));

                g.cmd("d 999");
                s = await(q, session, 0, 200);
                check(is(s, 0, 200), "hp 0 -> " + describe(s));
            }

            // game closed: values must go stale, not drop to garbage
            Thread.sleep(800);
            CompanionSession.Snapshot s = session.lastSnapshot();
            check(!s.get("hp").live && s.state != CompanionSession.State.ATTACHED, "after exit: stale, waiting -> " + describe(s));

            try (Game g = new Game(exe)) {
                s = await(q, session, 120, 150);
                check(s.state == CompanionSession.State.ATTACHED && s.pid != firstPid && s.pid == g.p.pid(),
                      "restart: re-attached to new pid " + s.pid + " (was " + firstPid + ")");
                check(is(s, 120, 150), "restart: fresh hp 120/150 -> " + describe(s));
                g.cmd("d 7");
                s = await(q, session, 113, 150);
                check(is(s, 113, 150), "restart: damage after restart -> " + describe(s));
            }
            decoy.destroyForcibly();
            session.stop();
        }

        System.out.println("--- uncalibrated pack still proves memory access");
        {
            CompanionPack unc = CompanionPack.parse("{\"id\":\"u2\",\"game\":{\"exe\":\"fakegame.exe\"},\"values\":{\"hp\":{}},"
                + "\"screen\":{\"widgets\":[{\"type\":\"number\",\"current\":\"hp\"}]}}");
            CompanionSession session = new CompanionSession(unc, x -> { }, null);
            session.start();
            try (Game g = new Game(exe)) {
                Thread.sleep(1500);
                CompanionSession.Snapshot s = session.lastSnapshot();
                check(s.state == CompanionSession.State.NOT_CALIBRATED && s.detail.contains("is readable") && s.pid == g.p.pid(),
                      "NOT_CALIBRATED but attached: " + s.detail);
            }
            session.stop();
        }

        System.out.println("--- ambiguous signature (scope \"*\" also matches the game's own code)");
        {
            CompanionPack pack = CompanionPack.parse(new String(Files.readAllBytes(
                new File(packDir, "fakegame-ambiguous/pack.json").toPath()), StandardCharsets.UTF_8));
            List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
            CompanionSession session = new CompanionSession(pack, x -> { }, logs::add);
            session.start();
            try (Game g = new Game(exe)) {
                Thread.sleep(1500);
                CompanionSession.Snapshot s = session.lastSnapshot();
                boolean warned = logs.stream().anyMatch(l -> l.contains("matches more than once"));
                check(s != null && !s.get("hp").everRead && warned,
                      "ambiguous signature is refused instead of reading a wrong address (warned=" + warned + ")");
            }
            session.stop();
        }

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Pure tests over a fake address space: 32-bit chains, PE scan of an anonymous exe, validation. */
    static void unitTests(PackRegistry reg) throws Exception {
        // fake 32-bit process: exe image at 0x00400000 (anonymous), slot at +0x1234 -> 0x02000000 -> +0x8 -> 0x03000000 ; hp at +0x40
        final java.util.Map<Long, byte[]> pages = new java.util.HashMap<>();
        MemorySource fake = new MemorySource() {
            byte[] page(long a, boolean create) {
                long k = a & ~0xFFFL;
                byte[] p = pages.get(k);
                if (p == null && create) pages.put(k, p = new byte[4096]);
                return p;
            }
            void put(long a, byte[] b) { for (int i = 0; i < b.length; i++) page(a + i, true)[(int) ((a + i) & 0xFFF)] = b[i]; }
            @Override public void read(long address, byte[] dst, int off, int len) throws java.io.IOException {
                for (int i = 0; i < len; i++) {
                    byte[] p = page(address + i, false);
                    if (p == null) throw new java.io.IOException("unmapped");
                    dst[off + i] = p[(int) ((address + i) & 0xFFF)];
                }
            }
            @Override public void close() { }
            { // build image
                byte[] hdr = new byte[0x400];
                hdr[0] = 'M'; hdr[1] = 'Z'; hdr[0x3C] = (byte) 0x80;
                hdr[0x80] = 'P'; hdr[0x81] = 'E';
                hdr[0x84] = 0x4c; hdr[0x85] = 0x01;               // i386
                hdr[0x88] = 0x78; hdr[0x89] = 0x56; hdr[0x8A] = 0x34; hdr[0x8B] = 0x12; // stamp 0x12345678
                hdr[0x96] = 0x02; hdr[0x97] = 0x01;               // EXE, 32-bit machine
                hdr[0x98] = 0x0b; hdr[0x99] = 0x01;               // PE32 magic
                hdr[0x98 + 56] = 0x00; hdr[0x98 + 57] = 0x10; hdr[0x98 + 58] = 0x01; // SizeOfImage 0x11000
                put(0x00400000L, hdr);
                put(0x00401234L, new byte[]{0x00, 0x00, 0x00, 0x02});          // -> 0x02000000
                put(0x02000008L, new byte[]{0x00, 0x00, 0x00, 0x03});          // -> 0x03000000
                put(0x03000040L, new byte[]{(byte) 0x2C, 0x01, 0, 0});           // 300
                put(0x03000044L, new byte[]{0, 0, (byte) 0x48, (byte) 0x42});    // 50.0f
            }
        };
        List<ProcFs.Region> maps = new ArrayList<>();
        maps.add(ProcFs.parseMapsLine("00400000-00411000 r-xp 00000000 00:00 0 "));
        maps.add(ProcFs.parseMapsLine("7f0000010000-7f0000020000 r--p 00000000 08:01 42   /opt/wine/lib/wine/x86_64-windows/ntdll.dll"));

        ModuleLocator.Module m = ModuleLocator.find(fake, maps, "Game32.exe", true);
        check(m != null && m.base == 0x400000 && m.pointerSize == 4 && m.timeDateStamp == 0x12345678L,
              "PE scan finds anonymous 32-bit exe image: " + m);
        check(ProcFs.parseMapsLine("7f0000010000-7f0000020000 r--p 00000000 08:01 42   /a b/c d.dll").path.equals("/a b/c d.dll"),
              "maps parser keeps paths with spaces");

        String json = "{ \"id\":\"t32\", \"game\":{\"exe\":\"Game32.exe\", \"build\":{\"peTimestamp\":\"0x12345678\"}},"
            + "\"values\":{ \"hp\":{\"type\":\"i32\",\"valid\":[0,9999],\"address\":{\"module\":\"Game32.exe\",\"offset\":\"0x1234\",\"chain\":[\"0x8\",\"0x40\"]}},"
            + "              \"hpMax\":{\"type\":\"f32\",\"address\":{\"module\":\"Game32.exe\",\"offset\":\"0x1234\",\"chain\":[\"0x8\",\"0x44\"]}} },"
            + "\"screen\":{\"widgets\":[{\"type\":\"bar\",\"label\":\"HP\",\"current\":\"hp\",\"max\":\"hpMax\"}]} }";
        CompanionPack p = CompanionPack.parse(json);
        List<CompanionSession.Snapshot> got = new ArrayList<>();
        CompanionSession s = new CompanionSession(p, got::add, null);
        s.memoryFactory = pid -> fake;
        s.pidFinder = () -> Arrays.asList(4242);
        s.aliveCheck = pid -> true;
        s.mapsReader = pid -> maps;
        s.tick(10_000);
        CompanionSession.Snapshot snap = s.lastSnapshot();
        check(snap.state == CompanionSession.State.ATTACHED && snap.get("hp").value == 300 && snap.get("hpMax").value == 50.0,
              "32-bit pointer chain i32/f32 -> " + snap.state + " " + snap.get("hp").value + "/" + snap.get("hpMax").value);

        // out-of-range value is rejected and the last good value is kept as stale
        ((java.util.function.BiConsumer<Long, byte[]>) (a, b) -> {
            for (int i = 0; i < b.length; i++) pages.get((a + i) & ~0xFFFL)[(int) ((a + i) & 0xFFF)] = b[i];
        }).accept(0x03000040L, new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0x7F});
        s.tick(10_300);
        snap = s.lastSnapshot();
        check(!snap.get("hp").live && snap.get("hp").value == 300, "garbage value rejected, last good kept (stale)");

        // wrong build is refused
        CompanionPack wrong = CompanionPack.parse(json.replace("0x12345678", "0x11111111"));
        CompanionSession w = new CompanionSession(wrong, x -> { }, null);
        w.memoryFactory = pid -> fake; w.pidFinder = () -> Arrays.asList(4242); w.aliveCheck = pid -> true; w.mapsReader = pid -> maps;
        w.tick(10_000);
        check(w.lastSnapshot().state == CompanionSession.State.WRONG_BUILD, "build fingerprint mismatch -> " + w.lastSnapshot().detail);

        // uncalibrated pack
        CompanionPack unc = CompanionPack.parse("{\"id\":\"u\",\"game\":{\"exe\":\"x.exe\"},\"values\":{\"hp\":{}},"
            + "\"screen\":{\"widgets\":[{\"type\":\"number\",\"current\":\"hp\"}]}}");
        CompanionSession u = new CompanionSession(unc, x -> { }, null);
        u.tick(0);
        check(u.lastSnapshot().state == CompanionSession.State.NOT_CALIBRATED, "uncalibrated pack reports NOT_CALIBRATED");

        check(ProcFs.normalizeExe("\"C:\\Program Files\\Game\\PSY.EXE\"").equals("psy"), "exe name normalisation");
        check(reg.findForExe("C:\\Games\\fakegame.exe", 0) != null, "registry matches pack by exe");

        // bundled packs shipped with the app must parse
        PackRegistry bundled = new PackRegistry();
        bundled.addDirectory(new File(System.getProperty("bundledPacks")));
        check(bundled.errors().isEmpty() && bundled.size() > 0, "bundled packs parse " + bundled.errors());
        CompanionPack psy = bundled.findForExe("C:\\Program Files (x86)\\Steam\\steamapps\\common\\PSYCHO-PASS\\PSY.exe", 522880);
        check(psy != null && psy.id.equals("psychopass-mh"), "PSYCHO-PASS pack matches PSY.exe + app 522880");
        check(bundled.findForExe("", 522880) == psy, "PSYCHO-PASS pack matches by app id while exe path is still blank");
        CompanionSession ps = new CompanionSession(psy, x -> { }, null);
        ps.tick(0);
        check(ps.lastSnapshot().state == CompanionSession.State.NOT_CALIBRATED, "uncalibrated PSYCHO-PASS pack shows NOT_CALIBRATED");
    }
}
