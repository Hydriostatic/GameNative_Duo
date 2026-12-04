package app.gamenative.companion;

import android.app.Presentation;
import android.content.Context;
import android.content.res.AssetManager;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import app.gamenative.companion.core.CompanionPack;
import app.gamenative.companion.core.CompanionSession;
import app.gamenative.companion.core.PackRegistry;

/**
 * Glue between a running game and its companion pack: picks the pack for the launched executable,
 * runs the {@link CompanionSession} reader on a background thread and shows
 * {@link CompanionStatusView} on the second screen (the AYN Thor's bottom display).
 *
 * <p>Packs are read from the app's bundled assets ({@code assets/companion_packs/<id>/pack.json})
 * and from {@code Android/data/<package>/files/companion_packs/<id>/pack.json}; a user pack with the
 * same id replaces the bundled one, so a pack can be edited on the device without rebuilding.
 */
public final class CompanionController {
    private static final String TAG = "Companion";
    public static final String ASSET_DIR = "companion_packs";

    private final Context context;
    private final CompanionPack pack;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final DisplayManager displayManager;
    private CompanionSession session;
    private StatusPresentation presentation;
    private CompanionSession.Snapshot latest;

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { updatePresentation(); }
        @Override public void onDisplayRemoved(int id) {
            if (presentation != null && presentation.getDisplay().getDisplayId() == id) dismiss();
            updatePresentation();
        }
        @Override public void onDisplayChanged(int id) { }
    };

    private CompanionController(Context context, CompanionPack pack) {
        this.context = context;
        this.pack = pack;
        this.displayManager = context.getSystemService(DisplayManager.class);
    }

    /**
     * Starts the companion screen when a pack matches {@code executablePath}; returns null otherwise.
     * Call {@link #stop()} when the game session ends.
     */
    public static CompanionController startIfPackMatches(Context context, String executablePath, long steamAppId) {
        try {
            PackRegistry registry = loadPacks(context);
            for (String e : registry.errors()) Log.w(TAG, "pack error: " + e);
            CompanionPack pack = registry.findForExe(executablePath, steamAppId);
            if (pack == null) {
                Log.i(TAG, "no companion pack for " + executablePath + " (" + registry.size() + " packs loaded)");
                return null;
            }
            Log.i(TAG, "companion pack " + pack.id + " v" + pack.version + " for " + executablePath);
            CompanionController c = new CompanionController(context, pack);
            c.start();
            return c;
        } catch (RuntimeException e) {
            Log.e(TAG, "companion start failed", e);
            return null;
        }
    }

    public static PackRegistry loadPacks(Context context) {
        PackRegistry reg = new PackRegistry();
        AssetManager am = context.getAssets();
        try {
            String[] ids = am.list(ASSET_DIR);
            if (ids != null) {
                for (String id : ids) {
                    String path = ASSET_DIR + "/" + id + "/pack.json";
                    try (InputStream in = am.open(path)) { reg.add("assets/" + path, readAll(in)); }
                    catch (IOException ignored) { /* not a pack folder */ }
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "cannot list bundled packs", e);
        }
        File user = context.getExternalFilesDir(ASSET_DIR);
        if (user != null) reg.addDirectory(user);
        return reg;
    }

    private void start() {
        session = new CompanionSession(pack, snap -> main.post(() -> onSnapshot(snap)), msg -> Log.i(TAG, msg));
        session.start();
        if (displayManager != null) displayManager.registerDisplayListener(displayListener, main);
        updatePresentation();
    }

    public void stop() {
        if (session != null) session.stop();
        session = null;
        main.post(() -> {
            try { if (displayManager != null) displayManager.unregisterDisplayListener(displayListener); }
            catch (RuntimeException ignored) { }
            dismiss();
        });
    }

    private void onSnapshot(CompanionSession.Snapshot s) {
        latest = s;
        if (presentation != null) presentation.view.setSnapshot(s);
    }

    private void updatePresentation() {
        if (session == null) return;
        Display target = findBottomDisplay();
        if (target == null) { dismiss(); return; }
        if (presentation != null && presentation.getDisplay().getDisplayId() == target.getDisplayId()) return;
        dismiss();
        try {
            presentation = new StatusPresentation(context, target, pack);
            presentation.show();
            if (latest != null) presentation.view.setSnapshot(latest);
        } catch (WindowManager.InvalidDisplayException e) {
            Log.w(TAG, "bottom display went away", e);
            presentation = null;
        }
    }

    private void dismiss() {
        if (presentation != null) {
            try { presentation.dismiss(); } catch (RuntimeException ignored) { }
            presentation = null;
        }
    }

    /** Same rule as ExternalDisplaySwapController: the presentation display that isn't ours. */
    private Display findBottomDisplay() {
        if (displayManager == null) return null;
        int currentId = Display.DEFAULT_DISPLAY;
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                Display current = context.getDisplay();
                if (current != null) currentId = current.getDisplayId();
            } catch (UnsupportedOperationException ignored) { /* not a visual context */ }
        }
        for (Display d : displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != currentId && !"HiddenDisplay".equals(d.getName())) return d;
        }
        return null;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static final class StatusPresentation extends Presentation {
        final CompanionStatusView view;

        StatusPresentation(Context outer, Display display, CompanionPack pack) {
            super(outer, display);
            view = new CompanionStatusView(getContext(), pack);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            // Never take focus or input from the game on the top screen.
            if (getWindow() != null) {
                getWindow().setFlags(
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            setContentView(view);
        }
    }
}
