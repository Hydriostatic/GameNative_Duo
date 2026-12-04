package app.gamenative.companion.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Runs a pack against the live game: finds the process, re-attaches when the game restarts,
 * walks each value's pointer chain every tick and publishes a {@link Snapshot}.
 *
 * <p>Pointer chains are walked from the cached base on every tick, so values follow objects the
 * game re-allocates (new scene, new save loaded). Only module bases and signature hits are cached,
 * and only for the lifetime of one process id.
 */
public final class CompanionSession {
    public enum State { NOT_CALIBRATED, WAITING_FOR_GAME, WRONG_BUILD, ATTACHED, STOPPED }

    public static final class Reading {
        public final double value;
        /** False while the chain is broken (loading screen, title menu); value is the last good one. */
        public final boolean live;
        public final boolean everRead;
        Reading(double value, boolean live, boolean everRead) { this.value = value; this.live = live; this.everRead = everRead; }
        @Override public boolean equals(Object o) {
            if (!(o instanceof Reading)) return false;
            Reading r = (Reading) o;
            return Double.compare(r.value, value) == 0 && r.live == live && r.everRead == everRead;
        }
        @Override public int hashCode() { return Double.hashCode(value) * 31 + (live ? 1 : 0); }
    }

    public static final class Snapshot {
        public final State state;
        public final int pid;
        public final String detail;
        public final Map<String, Reading> values;
        Snapshot(State state, int pid, String detail, Map<String, Reading> values) {
            this.state = state; this.pid = pid; this.detail = detail;
            this.values = Collections.unmodifiableMap(values);
        }
        public Reading get(String id) { return values.get(id); }
    }

    public interface Listener { void onSnapshot(Snapshot s); }
    public interface Log { void log(String msg); }

    private final CompanionPack pack;
    private final Listener listener;
    private final Log log;
    /** Seams for tests. */
    IntFunction<MemorySource> memoryFactory = pid -> {
        try { return new ProcMemory(pid); } catch (IOException e) { return null; }
    };
    java.util.function.Supplier<List<Integer>> pidFinder;
    java.util.function.IntPredicate aliveCheck = ProcFs::isAlive;
    MapsReader mapsReader = ProcFs::readMaps;

    interface MapsReader { List<ProcFs.Region> read(int pid) throws IOException; }

    private volatile boolean running;
    private Thread thread;

    // per-attachment state
    private int pid = -1;
    private MemorySource mem;
    private int pointerSize = 8;
    private List<ProcFs.Region> maps = new ArrayList<>();
    private long mapsReadAt = 0;
    private final Map<String, ModuleLocator.Module> modules = new HashMap<>();
    private final Map<String, Long> aobHits = new HashMap<>();
    private final java.util.Set<String> ambiguousLogged = new java.util.HashSet<>();

    private final Map<String, Reading> readings = new LinkedHashMap<>();
    private Snapshot last;
    private long lastProcessScan = 0;

    public CompanionSession(CompanionPack pack, Listener listener, Log log) {
        this.pack = pack;
        this.listener = listener;
        this.log = log == null ? m -> { } : log;
        this.pidFinder = () -> ProcFs.findPids(pack.exeNames);
        for (String id : pack.values.keySet()) readings.put(id, new Reading(0, false, false));
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "companion-" + pack.id);
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        Thread t = thread;
        if (t != null) {
            t.interrupt();
            try { t.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
        detach();
        publish(State.STOPPED, "stopped");
    }

    private void loop() {
        while (running) {
            try { tick(System.currentTimeMillis()); }
            catch (RuntimeException e) { log.log("companion tick failed: " + e); }
            try { Thread.sleep(pack.pollMs); } catch (InterruptedException e) { break; }
        }
    }

    /** One polling step. Package-private so tests can drive it without the thread. */
    void tick(long now) {
        boolean calibrated = pack.isCalibrated();

        if (mem != null && !aliveCheck.test(pid)) {
            log.log("game process " + pid + " ended; waiting for it to start again");
            detach();
            markAllStale();
        }
        if (mem == null) {
            if (now - lastProcessScan < 1000 && last != null) return;
            lastProcessScan = now;
            String why = tryAttach();
            if (mem == null) {
                if (!calibrated) { publish(State.NOT_CALIBRATED, "pack has no addresses yet; " + (why == null ? "game not running" : why)); return; }
                publish(why != null && why.startsWith("build") ? State.WRONG_BUILD : State.WAITING_FOR_GAME,
                        why == null ? "waiting for " + pack.exeNames.get(0) : why);
                return;
            }
        }
        if (!calibrated) {
            // Still attach, so an uncalibrated pack already proves on the device that the game's
            // memory is readable from GameNative.
            publish(State.NOT_CALIBRATED, "memory of " + pack.exeNames.get(0) + " (pid " + pid + ") is readable; pack has no addresses yet");
            return;
        }

        for (CompanionPack.ValueSpec v : pack.values.values()) {
            if (v.address == null) continue; // not calibrated yet
            Reading prev = readings.get(v.id);
            Double val = readValue(v, now);
            if (val != null) readings.put(v.id, new Reading(val, true, true));
            else readings.put(v.id, new Reading(prev.value, false, prev.everRead));
        }
        publish(State.ATTACHED, "pid " + pid);
    }

    private String tryAttach() {
        List<Integer> pids = pidFinder.get();
        String why = null;
        for (int candidate : pids) {
            MemorySource m = memoryFactory.apply(candidate);
            if (m == null) { why = "cannot open memory of pid " + candidate; continue; }
            List<ProcFs.Region> r;
            try { r = mapsReader.read(candidate); } catch (IOException e) { m.close(); continue; }

            ModuleLocator.Module exe = null;
            for (String name : pack.exeNames) {
                exe = ModuleLocator.find(m, r, name, true);
                if (exe != null) break;
            }
            if (exe == null) { m.close(); why = "pid " + candidate + " has no " + pack.exeNames.get(0) + " image yet"; continue; }

            if (pack.buildStamp >= 0) {
                ModuleLocator.Module fp = pack.buildModule == null ? exe : ModuleLocator.find(m, r, pack.buildModule, false);
                if (fp == null) { m.close(); why = "build check: " + pack.buildModule + " not loaded yet"; continue; }
                if (fp.timeDateStamp != pack.buildStamp) {
                    m.close();
                    why = "build mismatch: " + fp.name + " stamp 0x" + Long.toHexString(fp.timeDateStamp)
                        + ", pack expects 0x" + Long.toHexString(pack.buildStamp);
                    continue;
                }
            }

            pid = candidate;
            mem = m;
            maps = r;
            mapsReadAt = System.currentTimeMillis();
            pointerSize = pack.pointerSize > 0 ? pack.pointerSize : (exe.pointerSize > 0 ? exe.pointerSize : 8);
            modules.clear();
            aobHits.clear();
            modules.put(exe.name.toLowerCase(), exe);
            log.log("attached to pid " + pid + " (" + exe + ")");
            return null;
        }
        return why;
    }

    private void detach() {
        if (mem != null) mem.close();
        mem = null;
        pid = -1;
        modules.clear();
        aobHits.clear();
    }

    private void markAllStale() {
        for (Map.Entry<String, Reading> e : readings.entrySet()) {
            Reading r = e.getValue();
            e.setValue(new Reading(r.value, false, r.everRead));
        }
    }

    private Double readValue(CompanionPack.ValueSpec v, long now) {
        try {
            Long base = resolveBase(v.address, now);
            if (base == null) return null;
            long addr = base;
            for (long off : v.address.chain) {
                long p = mem.readPointer(addr, pointerSize);
                if (p == 0) return null;
                addr = p + off;
            }
            double raw = readTyped(addr, v.type) * v.scale;
            if (Double.isNaN(raw) || raw < v.validMin || raw > v.validMax) return null;
            return raw;
        } catch (IOException e) {
            return null;
        }
    }

    private Long resolveBase(CompanionPack.AddressSpec a, long now) throws IOException {
        if (a.absolute != null) return a.absolute;
        if (a.module != null) {
            ModuleLocator.Module m = module(a.module, now);
            return m == null ? null : m.base + a.offset;
        }
        Long hit = aobHits.get(a.aob + "|" + a.aobScope);
        if (hit == null) {
            List<ProcFs.Region> scope;
            if (a.aobScope == null || a.aobScope.equals("*")) {
                scope = maps;
            } else {
                ModuleLocator.Module m = module(a.aobScope, now);
                if (m == null) return null;
                scope = Collections.singletonList(new ProcFs.Region(m.base, m.base + m.size, "r--p", ""));
            }
            // A signature must match exactly once; a second hit means it also matches unrelated
            // code and the value would be read from the wrong place.
            List<Long> h = AobScanner.scanRegions(mem, scope, AobScanner.compile(a.aob), a.aobUnique ? 2 : 1);
            if (h.isEmpty()) { refreshMaps(now); return null; }
            if (h.size() > 1) {
                if (ambiguousLogged.add(a.aob + "|" + a.aobScope))
                    log.log("signature matches more than once in scope " + a.aobScope + " (0x" + Long.toHexString(h.get(0))
                        + ", 0x" + Long.toHexString(h.get(1)) + "); make it longer or narrow the scope");
                return null;
            }
            hit = h.get(0);
            aobHits.put(a.aob + "|" + a.aobScope, hit);
            log.log("signature found at 0x" + Long.toHexString(hit));
        }
        long at = hit + a.aobOffset;
        if (a.aobRipRelative) {
            long rel = (int) mem.readU32(at); // sign-extend
            return at + 4 + rel;
        }
        return at;
    }

    private ModuleLocator.Module module(String name, long now) {
        String key = name.toLowerCase();
        ModuleLocator.Module m = modules.get(key);
        if (m != null) return m;
        refreshMaps(now);
        boolean isExe = false;
        for (String e : pack.exeNames) if (e.equalsIgnoreCase(name)) isExe = true;
        m = ModuleLocator.find(mem, maps, name, isExe);
        if (m != null) {
            modules.put(key, m);
            log.log("module " + m);
        }
        return m;
    }

    /** DLLs such as mono.dll load after the exe starts; re-read maps at most once a second. */
    private void refreshMaps(long now) {
        if (now - mapsReadAt < 1000) return;
        try { maps = mapsReader.read(pid); mapsReadAt = now; } catch (IOException ignored) { }
    }

    private double readTyped(long addr, String type) throws IOException {
        switch (type) {
            case "i8": return mem.read(addr, 1)[0];
            case "u8": return mem.read(addr, 1)[0] & 0xff;
            case "i16": return (short) MemorySource.LE.u16(mem.read(addr, 2), 0);
            case "u16": return MemorySource.LE.u16(mem.read(addr, 2), 0);
            case "i32": return (int) mem.readU32(addr);
            case "u32": return mem.readU32(addr);
            case "i64": return mem.readU64(addr);
            case "f32": return Float.intBitsToFloat((int) mem.readU32(addr));
            case "f64": return Double.longBitsToDouble(mem.readU64(addr));
            default: throw new IOException("type " + type);
        }
    }

    private void publish(State state, String detail) {
        Snapshot s = new Snapshot(state, pid, detail, new LinkedHashMap<>(readings));
        if (last != null && last.state == s.state && last.values.equals(s.values) && last.pid == s.pid
            && java.util.Objects.equals(last.detail, s.detail)) return;
        last = s;
        try { listener.onSnapshot(s); } catch (RuntimeException e) { log.log("listener failed: " + e); }
    }

    public Snapshot lastSnapshot() { return last; }
}
