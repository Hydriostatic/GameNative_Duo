package app.gamenative.companion.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A companion pack: which game it belongs to, how to read values out of the running game,
 * and how to draw them on the bottom screen. Loaded from pack.json (see docs/companion-packs.md).
 */
public final class CompanionPack {
    public static final int SCHEMA = 1;

    public String id, name, version, author = "";
    public final List<String> exeNames = new ArrayList<>();
    public long steamAppId = 0;
    /** Optional build fingerprint: PE TimeDateStamp of the main exe (or of {@link #buildModule}). */
    public long buildStamp = -1;
    public String buildModule = null;
    public int pointerSize = 0; // 0 = take it from the PE header
    public int pollMs = 200;
    public final Map<String, ValueSpec> values = new LinkedHashMap<>();
    public final ScreenSpec screen = new ScreenSpec();

    /** Where a value lives and what type it is. */
    public static final class ValueSpec {
        public String id;
        public AddressSpec address;   // null when the pack is not yet calibrated
        public String type = "i32";   // i8 u8 i16 u16 i32 u32 i64 f32 f64
        public double scale = 1.0;
        public double validMin = -Double.MAX_VALUE, validMax = Double.MAX_VALUE;
    }

    /** Cheat-Engine-style address: base (+ pointer chain). */
    public static final class AddressSpec {
        public String module;          // "PSY.exe", "mono.dll" ...  (module + offset base)
        public long offset;
        public Long absolute;          // fixed address base (non-ASLR images)
        public String aob;             // signature base, e.g. "48 8B 05 ?? ?? ?? ?? 48 85 C0"
        public String aobScope;        // module name, or "*" for every readable region
        public long aobOffset;         // added to the match address
        public boolean aobUnique = true; // refuse a signature that matches twice
        public boolean aobRipRelative; // read int32 at match+aobOffset, target = that address + 4 + int32
        /** Each entry: read a pointer at the current address, then add the entry. CE order. */
        public final List<Long> chain = new ArrayList<>();
    }

    public static final class ScreenSpec {
        public String title;
        public String subtitle = "";
        public int accent = 0xFF3FA9F5;
        public int background = 0xFF10141C;
        public final List<WidgetSpec> widgets = new ArrayList<>();
    }

    public static final class Marker { public double at; public String label; }
    public static final class Band { public double upTo; public int color; public String label; }

    public static final class WidgetSpec {
        public String type;            // "bar" | "number" | "swatch"
        public String label = "";
        public Operand current, max;   // bar/number: current (+ max); swatch: current
        public final List<Marker> markers = new ArrayList<>();
        /** Colour bands by value: the first band whose upTo >= value wins. */
        public final List<Band> bands = new ArrayList<>();
        public boolean lowIsGood = false; // flips the default bar colours
        public String format = "%.0f";
    }

    /** A widget input: either the id of a pack value or a constant. */
    public static final class Operand {
        public String valueId; public double constant;
        public boolean isConstant() { return valueId == null; }
    }

    /** True when at least one value has an address; values without one are shown as "--". */
    public boolean isCalibrated() {
        for (ValueSpec v : values.values()) if (v.address != null) return true;
        return false;
    }

    public boolean matchesExe(String exePathOrName) {
        if (exePathOrName == null || exePathOrName.isEmpty()) return false;
        String n = ProcFs.normalizeExe(exePathOrName);
        for (String e : exeNames) if (ProcFs.normalizeExe(e).equals(n)) return true;
        return false;
    }

    // ---------------------------------------------------------------- parsing

    @SuppressWarnings("unchecked")
    public static CompanionPack parse(String json) {
        Object root = MiniJson.parse(json);
        if (!(root instanceof Map)) throw new IllegalArgumentException("pack.json must be an object");
        Map<String, Object> m = (Map<String, Object>) root;
        long schema = num(m, "schema", SCHEMA).longValue();
        if (schema > SCHEMA) throw new IllegalArgumentException("pack schema " + schema + " is newer than this GameNative build");

        CompanionPack p = new CompanionPack();
        p.id = req(m, "id");
        p.name = str(m, "name", p.id);
        p.version = str(m, "version", "0");
        p.author = str(m, "author", "");
        p.pollMs = (int) Math.max(50, num(m, "pollMs", 200).longValue());

        Map<String, Object> game = obj(m, "game");
        for (Object e : list(game, "exe")) p.exeNames.add(String.valueOf(e));
        if (p.exeNames.isEmpty()) throw new IllegalArgumentException("game.exe must list at least one executable");
        p.steamAppId = num(game, "steamAppId", 0).longValue();
        Object ps = game.get("pointerSize");
        if (ps instanceof Number) p.pointerSize = ((Number) ps).intValue();
        Map<String, Object> build = (Map<String, Object>) game.get("build");
        if (build != null) {
            Object st = build.get("peTimestamp");
            if (st != null) p.buildStamp = parseLong(st);
            p.buildModule = (String) build.get("module");
        }

        Map<String, Object> vals = obj(m, "values");
        for (Map.Entry<String, Object> e : vals.entrySet()) {
            Map<String, Object> vm = (Map<String, Object>) e.getValue();
            ValueSpec v = new ValueSpec();
            v.id = e.getKey();
            v.type = str(vm, "type", "i32").toLowerCase(Locale.ROOT);
            if (!TYPES.contains(v.type)) throw new IllegalArgumentException("value " + v.id + ": unknown type " + v.type);
            v.scale = num(vm, "scale", 1).doubleValue();
            List<Object> valid = list(vm, "valid");
            if (valid.size() == 2) {
                v.validMin = ((Number) valid.get(0)).doubleValue();
                v.validMax = ((Number) valid.get(1)).doubleValue();
            }
            Object a = vm.get("address");
            if (a != null) v.address = parseAddress(v.id, (Map<String, Object>) a);
            p.values.put(v.id, v);
        }

        Map<String, Object> scr = obj(m, "screen");
        p.screen.title = str(scr, "title", p.name);
        p.screen.subtitle = str(scr, "subtitle", "");
        if (scr.containsKey("accent")) p.screen.accent = color(scr.get("accent"));
        if (scr.containsKey("background")) p.screen.background = color(scr.get("background"));
        for (Object wo : list(scr, "widgets")) {
            Map<String, Object> wm = (Map<String, Object>) wo;
            WidgetSpec w = new WidgetSpec();
            w.type = req(wm, "type");
            if (!w.type.equals("bar") && !w.type.equals("number") && !w.type.equals("swatch"))
                throw new IllegalArgumentException("unknown widget type " + w.type);
            w.label = str(wm, "label", "");
            w.current = operand(p, wm.get("current"), "current");
            if (wm.containsKey("max")) w.max = operand(p, wm.get("max"), "max");
            if (w.type.equals("bar") && w.max == null) throw new IllegalArgumentException("bar '" + w.label + "' needs max");
            w.lowIsGood = Boolean.TRUE.equals(wm.get("lowIsGood"));
            w.format = str(wm, "format", "%.0f");
            for (Object mo : list(wm, "markers")) {
                Map<String, Object> mm = (Map<String, Object>) mo;
                Marker mk = new Marker();
                mk.at = num(mm, "at", 0).doubleValue();
                mk.label = str(mm, "label", "");
                w.markers.add(mk);
            }
            for (Object bo : list(wm, "bands")) {
                Map<String, Object> bm = (Map<String, Object>) bo;
                Band b = new Band();
                b.upTo = num(bm, "upTo", Double.MAX_VALUE).doubleValue();
                b.color = color(bm.get("color"));
                b.label = str(bm, "label", "");
                w.bands.add(b);
            }
            p.screen.widgets.add(w);
        }
        return p;
    }

    private static final List<String> TYPES =
        Collections.unmodifiableList(java.util.Arrays.asList("i8", "u8", "i16", "u16", "i32", "u32", "i64", "f32", "f64"));

    @SuppressWarnings("unchecked")
    private static AddressSpec parseAddress(String id, Map<String, Object> am) {
        AddressSpec a = new AddressSpec();
        if (am.containsKey("module")) {
            a.module = (String) am.get("module");
            a.offset = parseLong(am.getOrDefault("offset", 0L));
        } else if (am.containsKey("absolute")) {
            a.absolute = parseLong(am.get("absolute"));
        } else if (am.containsKey("aob")) {
            a.aob = (String) am.get("aob");
            AobScanner.compile(a.aob); // validate early
            a.aobScope = str(am, "scope", "*");
            a.aobOffset = parseLong(am.getOrDefault("aobOffset", 0L));
            a.aobRipRelative = Boolean.TRUE.equals(am.get("ripRelative"));
            a.aobUnique = !Boolean.FALSE.equals(am.get("unique"));
        } else {
            throw new IllegalArgumentException("value " + id + ": address needs module, absolute or aob");
        }
        for (Object o : list(am, "chain")) a.chain.add(parseLong(o));
        return a;
    }

    private static Operand operand(CompanionPack p, Object o, String what) {
        if (o == null) throw new IllegalArgumentException("widget is missing '" + what + "'");
        Operand op = new Operand();
        if (o instanceof Number) { op.constant = ((Number) o).doubleValue(); return op; }
        op.valueId = String.valueOf(o);
        if (!p.values.containsKey(op.valueId)) throw new IllegalArgumentException("widget refers to unknown value '" + op.valueId + "'");
        return op;
    }

    static long parseLong(Object o) {
        if (o instanceof Number) return ((Number) o).longValue();
        String s = String.valueOf(o).trim().toLowerCase(Locale.ROOT).replace("_", "");
        boolean neg = s.startsWith("-");
        if (neg || s.startsWith("+")) s = s.substring(1);
        long v = s.startsWith("0x") ? Long.parseUnsignedLong(s.substring(2), 16) : Long.parseLong(s);
        return neg ? -v : v;
    }

    static int color(Object o) {
        String s = String.valueOf(o).trim();
        if (!s.startsWith("#")) throw new IllegalArgumentException("colour must look like #RRGGBB: " + s);
        long v = Long.parseLong(s.substring(1), 16);
        if (s.length() == 7) v |= 0xFF000000L;
        return (int) v;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Map<String, Object> m, String k) {
        Object o = m.get(k);
        if (!(o instanceof Map)) throw new IllegalArgumentException("missing object '" + k + "'");
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Map<String, Object> m, String k) {
        Object o = m.get(k);
        if (o == null) return Collections.emptyList();
        if (o instanceof List) return (List<Object>) o;
        return Collections.singletonList(o);
    }

    private static String req(Map<String, Object> m, String k) {
        Object o = m.get(k);
        if (o == null) throw new IllegalArgumentException("missing '" + k + "'");
        return String.valueOf(o);
    }

    private static String str(Map<String, Object> m, String k, String d) {
        Object o = m.get(k);
        return o == null ? d : String.valueOf(o);
    }

    private static Number num(Map<String, Object> m, String k, Number d) {
        Object o = m.get(k);
        if (o == null) return d;
        if (o instanceof Number) return (Number) o;
        return parseLong(o);
    }
}
