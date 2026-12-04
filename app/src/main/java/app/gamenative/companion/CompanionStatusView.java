package app.gamenative.companion;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.View;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import app.gamenative.companion.core.CompanionPack;
import app.gamenative.companion.core.CompanionSession;

/**
 * The bottom-screen status page, drawn straight on a Canvas so it costs almost nothing while the
 * game runs. Layout follows the pack's widget list top to bottom; bars glide to new values and
 * flash red on damage / green on healing.
 */
public final class CompanionStatusView extends View {
    private final CompanionPack pack;
    private CompanionSession.Snapshot snapshot;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();

    /** Per-widget animation state. */
    private static final class Anim { double shown = Double.NaN; double target; long flashAt; int flashColor; }
    private final Map<CompanionPack.WidgetSpec, Anim> anims = new HashMap<>();
    private long lastFrame;

    private static final long FLASH_MS = 450;

    public CompanionStatusView(Context context, CompanionPack pack) {
        super(context);
        this.pack = pack;
        text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        setBackgroundColor(pack.screen.background);
    }

    public void setSnapshot(CompanionSession.Snapshot s) {
        this.snapshot = s;
        long now = SystemClock.uptimeMillis();
        for (CompanionPack.WidgetSpec w : pack.screen.widgets) {
            Double v = value(w.current);
            if (v == null) continue;
            Anim a = anims.get(w);
            if (a == null) { a = new Anim(); anims.put(w, a); }
            if (Double.isNaN(a.shown)) { a.shown = v; a.target = v; continue; }
            if (v != a.target) {
                boolean worse = w.lowIsGood ? v > a.target : v < a.target;
                a.flashAt = now;
                a.flashColor = worse ? 0xFFFF4B4B : 0xFF4BE07A;
                a.target = v;
            }
        }
        invalidate();
    }

    private Double value(CompanionPack.Operand op) {
        if (op == null) return null;
        if (op.isConstant()) return op.constant;
        if (snapshot == null) return null;
        CompanionSession.Reading rd = snapshot.get(op.valueId);
        return rd == null || !rd.everRead ? null : rd.value;
    }

    private boolean live(CompanionPack.Operand op) {
        if (op == null || op.isConstant()) return true;
        if (snapshot == null || snapshot.state != CompanionSession.State.ATTACHED) return false;
        CompanionSession.Reading rd = snapshot.get(op.valueId);
        return rd != null && rd.live;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        long now = SystemClock.uptimeMillis();
        float dt = lastFrame == 0 ? 0.016f : Math.min(0.1f, (now - lastFrame) / 1000f);
        lastFrame = now;
        boolean animating = false;

        float w = getWidth(), h = getHeight();
        float u = Math.min(w, h) / 100f; // layout unit
        float pad = 5 * u;

        // header
        fill.setColor(darken(pack.screen.background, 0.6f));
        c.drawRect(0, 0, w, 17 * u, fill);
        fill.setColor(pack.screen.accent);
        c.drawRect(0, 17 * u, w, 17.8f * u, fill);
        text.setColor(Color.WHITE);
        text.setTextSize(6.2f * u);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(ellipsize(pack.screen.title, w - 40 * u), pad, 9 * u, text);
        if (!pack.screen.subtitle.isEmpty()) {
            text.setColor(0xB3FFFFFF);
            text.setTextSize(3.6f * u);
            c.drawText(pack.screen.subtitle, pad, 14 * u, text);
        }
        drawStatusPill(c, w - pad, 8.5f * u, u);

        // widgets
        float y = 24 * u;
        for (CompanionPack.WidgetSpec ws : pack.screen.widgets) {
            Anim a = anims.get(ws);
            if (a != null && !Double.isNaN(a.shown) && a.shown != a.target) {
                double k = 1 - Math.exp(-dt * 12);
                a.shown += (a.target - a.shown) * k;
                if (Math.abs(a.target - a.shown) < 0.05) a.shown = a.target;
                animating = true;
            }
            if (a != null && now - a.flashAt < FLASH_MS) animating = true;
            switch (ws.type) {
                case "bar": y = drawBar(c, ws, a, pad, y, w - pad, u, now); break;
                case "number": y = drawNumber(c, ws, a, pad, y, w - pad, u); break;
                case "swatch": y = drawSwatch(c, ws, pad, y, w - pad, u); break;
                default: break;
            }
            y += 4 * u;
            if (y > h) break;
        }
        // Why it's not live (waiting, wrong build, memory not readable): one line at the bottom so a
        // broken pack can be diagnosed on the Thor without adb.
        if (snapshot != null && snapshot.state != CompanionSession.State.ATTACHED && snapshot.detail != null) {
            text.setTextSize(3f * u);
            text.setColor(0x80FFFFFF);
            text.setTextAlign(Paint.Align.CENTER);
            c.drawText(ellipsize(snapshot.detail, w - 2 * pad), w / 2, h - 3 * u, text);
            text.setTextAlign(Paint.Align.LEFT);
        }
        if (animating) postInvalidateOnAnimation();
    }

    private void drawStatusPill(Canvas c, float right, float cy, float u) {
        String label; int color;
        CompanionSession.State st = snapshot == null ? CompanionSession.State.WAITING_FOR_GAME : snapshot.state;
        switch (st) {
            case ATTACHED: label = "LIVE"; color = 0xFF2EBD5F; break;
            case NOT_CALIBRATED: label = "NOT CALIBRATED"; color = 0xFFB07A1E; break;
            case WRONG_BUILD: label = "WRONG GAME VERSION"; color = 0xFFC0392B; break;
            case STOPPED: label = "OFF"; color = 0xFF555555; break;
            default: label = "WAITING"; color = 0xFF5A6275; break;
        }
        text.setTextSize(3.4f * u);
        float tw = text.measureText(label);
        r.set(right - tw - 5 * u, cy - 3.6f * u, right, cy + 2.6f * u);
        fill.setColor(color);
        c.drawRoundRect(r, 3 * u, 3 * u, fill);
        text.setColor(Color.WHITE);
        text.setTextAlign(Paint.Align.CENTER);
        c.drawText(label, r.centerX(), cy + 0.8f * u, text);
        text.setTextAlign(Paint.Align.LEFT);
    }

    private float drawBar(Canvas c, CompanionPack.WidgetSpec ws, Anim a, float left, float top, float right, float u, long now) {
        Double max = value(ws.max);
        boolean live = live(ws.current) && live(ws.max);
        double cur = a == null || Double.isNaN(a.shown) ? Double.NaN : a.shown;
        double target = a == null ? Double.NaN : a.target;

        // card
        r.set(left, top, right, top + 26 * u);
        fill.setColor(lighten(pack.screen.background, 0.07f));
        c.drawRoundRect(r, 3 * u, 3 * u, fill);
        if (a != null && now - a.flashAt < FLASH_MS) {
            float t = 1 - (now - a.flashAt) / (float) FLASH_MS;
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(0.9f * u);
            fill.setColor(withAlpha(a.flashColor, t));
            c.drawRoundRect(r, 3 * u, 3 * u, fill);
            fill.setStyle(Paint.Style.FILL);
        }
        float x0 = left + 3.5f * u, x1 = right - 3.5f * u;

        text.setColor(0xD9FFFFFF);
        text.setTextSize(4.4f * u);
        c.drawText(ws.label, x0, top + 7.5f * u, text);

        String num = Double.isNaN(target) ? "--" : fmt(ws.format, target);
        String den = max == null ? "--" : fmt(ws.format, max);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(6.5f * u);
        text.setColor(live ? Color.WHITE : 0x80FFFFFF);
        small.set(text);
        small.setTextSize(4f * u);
        small.setColor(0x99FFFFFF);
        String denStr = " / " + den;
        float denW = small.measureText(denStr);
        c.drawText(denStr, x1, top + 8.2f * u, small);
        c.drawText(num, x1 - denW, top + 8.2f * u, text);
        text.setTextAlign(Paint.Align.LEFT);

        // track
        float by0 = top + 12 * u, by1 = top + 17 * u;
        r.set(x0, by0, x1, by1);
        fill.setColor(0xFF0A0D12);
        c.drawRoundRect(r, 2.5f * u, 2.5f * u, fill);
        if (!Double.isNaN(cur) && max != null && max > 0) {
            double ratio = Math.max(0, Math.min(1, cur / max));
            r.set(x0, by0, (float) (x0 + (x1 - x0) * ratio), by1);
            int col = colorFor(ws, cur, ratio);
            fill.setColor(live ? col : desaturate(col));
            if (r.width() > 0.5f) c.drawRoundRect(r, 2.5f * u, 2.5f * u, fill);
        }
        // markers
        if (max != null && max > 0) {
            text.setTextSize(2.9f * u);
            text.setTextAlign(Paint.Align.CENTER);
            for (CompanionPack.Marker m : ws.markers) {
                float mx = (float) (x0 + (x1 - x0) * Math.max(0, Math.min(1, m.at / max)));
                fill.setColor(0xCCFFFFFF);
                c.drawRect(mx - 0.25f * u, by0 - 1 * u, mx + 0.25f * u, by1 + 1 * u, fill);
                text.setColor(0xB3FFFFFF);
                c.drawText(m.label, Math.max(x0 + 4 * u, Math.min(x1 - 4 * u, mx)), by1 + 5 * u, text);
            }
            text.setTextAlign(Paint.Align.LEFT);
        }
        if (!live) {
            text.setTextSize(3f * u);
            text.setColor(0x80FFFFFF);
            text.setTextAlign(Paint.Align.RIGHT);
            c.drawText(snapshot == null || snapshot.state != CompanionSession.State.ATTACHED ? "game not running" : "not readable right now",
                x1, top + 24.5f * u, text);
            text.setTextAlign(Paint.Align.LEFT);
        }
        return top + 26 * u;
    }

    private float drawNumber(Canvas c, CompanionPack.WidgetSpec ws, Anim a, float left, float top, float right, float u) {
        r.set(left, top, right, top + 16 * u);
        fill.setColor(lighten(pack.screen.background, 0.07f));
        c.drawRoundRect(r, 3 * u, 3 * u, fill);
        text.setColor(0xD9FFFFFF);
        text.setTextSize(4.4f * u);
        c.drawText(ws.label, left + 3.5f * u, top + 9.5f * u, text);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setTextSize(8f * u);
        text.setColor(live(ws.current) ? Color.WHITE : 0x80FFFFFF);
        String v = a == null || Double.isNaN(a.target) ? "--" : fmt(ws.format, a.target);
        c.drawText(v, right - 3.5f * u, top + 11 * u, text);
        text.setTextAlign(Paint.Align.LEFT);
        return top + 16 * u;
    }

    private float drawSwatch(Canvas c, CompanionPack.WidgetSpec ws, float left, float top, float right, float u) {
        r.set(left, top, right, top + 16 * u);
        fill.setColor(lighten(pack.screen.background, 0.07f));
        c.drawRoundRect(r, 3 * u, 3 * u, fill);
        Double v = value(ws.current);
        CompanionPack.Band band = v == null ? null : band(ws, v);
        r.set(left + 3 * u, top + 3 * u, left + 13 * u, top + 13 * u);
        fill.setColor(band == null ? 0xFF333A46 : (live(ws.current) ? band.color : desaturate(band.color)));
        c.drawRoundRect(r, 2 * u, 2 * u, fill);
        text.setColor(0xD9FFFFFF);
        text.setTextSize(4.4f * u);
        c.drawText(ws.label, left + 16 * u, top + 7 * u, text);
        text.setTextSize(3.8f * u);
        text.setColor(0xB3FFFFFF);
        String detail = band == null ? "--" : band.label;
        if (v != null) detail += "  (" + fmt(ws.format, v) + ")";
        c.drawText(detail, left + 16 * u, top + 12.5f * u, text);
        return top + 16 * u;
    }

    private static CompanionPack.Band band(CompanionPack.WidgetSpec ws, double v) {
        for (CompanionPack.Band b : ws.bands) if (v <= b.upTo) return b;
        return ws.bands.isEmpty() ? null : ws.bands.get(ws.bands.size() - 1);
    }

    private int colorFor(CompanionPack.WidgetSpec ws, double v, double ratio) {
        CompanionPack.Band b = band(ws, v);
        if (b != null) return b.color;
        double good = ws.lowIsGood ? 1 - ratio : ratio;
        if (good > 0.5) return 0xFF3DDC84;
        if (good > 0.25) return 0xFFF5C542;
        return 0xFFFF5252;
    }

    private String ellipsize(String s, float maxW) {
        if (text.measureText(s) <= maxW) return s;
        while (s.length() > 1 && text.measureText(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private static String fmt(String f, double v) {
        try { return String.format(Locale.ROOT, f, v); } catch (RuntimeException e) { return String.valueOf(Math.round(v)); }
    }

    private static int withAlpha(int c, float a) { return (Math.round(Color.alpha(c) * a) << 24) | (c & 0xFFFFFF); }
    private static int darken(int c, float f) {
        return Color.argb(Color.alpha(c), (int) (Color.red(c) * f), (int) (Color.green(c) * f), (int) (Color.blue(c) * f));
    }
    private static int lighten(int c, float f) {
        return Color.argb(Color.alpha(c), (int) (Color.red(c) + (255 - Color.red(c)) * f),
            (int) (Color.green(c) + (255 - Color.green(c)) * f), (int) (Color.blue(c) + (255 - Color.blue(c)) * f));
    }
    private static int desaturate(int c) {
        int g = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100;
        return Color.argb(160, g, g, g);
    }
}
