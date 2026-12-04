package app.gamenative.companion.core;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects packs from several sources. Later sources override earlier ones with the same id, so a
 * pack the user drops into the user folder replaces the bundled copy.
 */
public final class PackRegistry {
    private final Map<String, CompanionPack> packs = new LinkedHashMap<>();
    private final List<String> errors = new ArrayList<>();

    public void add(String origin, String json) {
        try {
            CompanionPack p = CompanionPack.parse(json);
            packs.put(p.id, p);
        } catch (RuntimeException e) {
            errors.add(origin + ": " + e.getMessage());
        }
    }

    /** Loads every {@code <dir>/<pack>/pack.json}. */
    public void addDirectory(File dir) {
        File[] subs = dir.listFiles();
        if (subs == null) return;
        java.util.Arrays.sort(subs);
        for (File sub : subs) {
            File f = new File(sub, "pack.json");
            if (!f.isFile()) continue;
            try { add(f.getPath(), new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)); }
            catch (IOException e) { errors.add(f.getPath() + ": " + e.getMessage()); }
        }
    }

    public CompanionPack findForExe(String exePath, long steamAppId) {
        // The executable path can still be blank when the game screen opens (GameNative detects it
        // during launch), so a pack whose Steam app id matches wins on its own.
        CompanionPack byExe = null, byAppId = null;
        for (CompanionPack p : packs.values()) {
            boolean exe = p.matchesExe(exePath);
            boolean app = steamAppId > 0 && p.steamAppId == steamAppId;
            if (exe && app) return p;
            if (exe && byExe == null) byExe = p;
            if (app && byAppId == null) byAppId = p;
        }
        return byExe != null ? byExe : byAppId;
    }

    public List<String> errors() { return errors; }
    public int size() { return packs.size(); }
}
