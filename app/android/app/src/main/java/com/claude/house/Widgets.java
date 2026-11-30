package com.claude.house;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The Lights widgets: drawing each one for its current size, and what their buttons do.
 * Buttons send explicit broadcasts to ActionReceiver (not exported), which calls handle().
 */
final class Widgets {
    static final String ACTION = "com.claude.house.WIDGET_TAP";

    private Widgets() {}

    static final Class<?>[] PROVIDERS = {
        ToggleWidget.class, OneLightWidget.class, ScenesWidget.class, RoomsWidget.class, BrightWidget.class, AwayWidget.class,
    };

    // ---- Taps ----

    private static PendingIntent tap(Context ctx, String op, String arg) {
        Intent i = new Intent(ctx, ActionReceiver.class).setAction(ACTION).putExtra("op", op).putExtra("arg", arg);
        int code = (op + "|" + arg).hashCode();
        return PendingIntent.getBroadcast(ctx, code, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent open(Context ctx) {
        return PendingIntent.getActivity(ctx, 200, new Intent(ctx, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    }

    /** A widget button was tapped. Blocking. */
    static void handle(Context ctx, String op, String arg) {
        Map<String, Lifx.Light> lights = Lifx.cached(ctx);
        try {
            switch (op) {
                case "all": {
                    boolean anyOn = false;
                    for (Lifx.Light l : lights.values()) anyOn |= l.on;
                    Lifx.setPower(ctx, null, !anyOn, anyOn ? 800 : 400);
                    break;
                }
                case "light": {
                    Lifx.Light l = lights.get(arg);
                    if (l != null) Lifx.setPower(ctx, java.util.Collections.singletonList(arg), !l.on, 400);
                    break;
                }
                case "room": {
                    List<String> ids = new ArrayList<>();
                    boolean anyOn = false;
                    for (Lifx.Light l : lights.values()) if (arg.equals(group(l))) { ids.add(l.id); anyOn |= l.on; }
                    if (!ids.isEmpty()) Lifx.setPower(ctx, ids, !anyOn, anyOn ? 800 : 400);
                    break;
                }
                case "scene": {
                    JSONArray all = SceneTimers.scenes(ctx);
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject s = all.getJSONObject(i);
                        if (arg.equals(s.optString("id"))) { SceneTimers.runScene(ctx, s, 0); break; }
                    }
                    break;
                }
                case "bri": {
                    // Brighter/darker in steps of 20 for the lights that are on (all of them if none are).
                    List<String> ids = new ArrayList<>();
                    for (Lifx.Light l : lights.values()) if (l.on) ids.add(l.id);
                    boolean wasOff = ids.isEmpty();
                    if (wasOff) ids.addAll(lights.keySet());
                    int now = wasOff ? 0 : avgPct(lights);
                    int next = Math.max(5, Math.min(100, ("up".equals(arg) ? now + 20 : now - 20) / 5 * 5));
                    if (wasOff && !"up".equals(arg)) break;
                    Lifx.setColor(ctx, ids, -1, -1, Lifx.pct(next), -1, 300);
                    if (wasOff) Lifx.setPower(ctx, ids, true, 300);
                    break;
                }
                case "vacation": {
                    JSONObject v = VacationMode.settings(ctx);
                    v.put("on", !v.optBoolean("on"));
                    VacationMode.save(ctx, v);
                    break;
                }
                case "bedtime":
                    Bedtime.set(ctx, !Bedtime.enabled(ctx), Bedtime.minutes(ctx));
                    break;
                case "pc":
                    // Sleep / lock / shut down / wake / refresh, then show the result.
                    try {
                        if ("wake".equals(arg)) PcLink.wake(ctx);
                        else if (!"refresh".equals(arg)) PcLink.cmd(ctx, arg);
                        if ("refresh".equals(arg) || "lock".equals(arg)) PcLink.refresh(ctx);
                        String done = "wake".equals(arg) ? "Waking the PC… give it a minute" : "sleep".equals(arg) ? "Putting the PC to sleep"
                            : "shutdown".equals(arg) ? "The PC shuts down in 10 seconds" : "lock".equals(arg) ? "PC locked" : null;
                        if (done != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(ctx, done, android.widget.Toast.LENGTH_SHORT).show());
                    } catch (Exception e) {
                        String why = e.getMessage() == null ? "didn't answer" : e.getMessage();
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(ctx, why, android.widget.Toast.LENGTH_SHORT).show());
                    }
                    redraw(ctx, PcWidget.class);
                    redraw(ctx, PcOffWidget.class);
                    return;
                case "pcoff": {
                    String msg;
                    try {
                        msg = pcOff(ctx);
                    } catch (Exception e) {
                        msg = e.getMessage() == null ? "The PC didn't answer" : e.getMessage();
                    }
                    String toast = msg;
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        android.widget.Toast.makeText(ctx, toast, android.widget.Toast.LENGTH_LONG).show());
                    redraw(ctx, PcOffWidget.class);
                    redraw(ctx, PcWidget.class);
                    return;
                }
                case "prio": {
                    // Priority on for the chosen time, or off if it's on.
                    JSONObject cfg = prioCfg(ctx, Integer.parseInt(arg));
                    if (cfg == null) return;
                    String mac = cfg.optString("mac"), name = cfg.optString("name", "Device");
                    boolean on = RouterControl.priorityOf(ctx, mac).optBoolean("on");
                    String msg;
                    try {
                        int m = 60; // always 1 hour, then it ends by itself
                        RouterControl.priority(ctx, mac, name, !on, m);
                        msg = on ? name + ": priority off" : name + ": priority on" + (m > 0 ? " for " + (m >= 60 ? m / 60 + " h" : m + " min") : "");
                    } catch (Exception e) {
                        msg = e.getMessage() == null ? "The router didn't answer" : e.getMessage();
                    }
                    String toast = msg;
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        android.widget.Toast.makeText(ctx, toast, android.widget.Toast.LENGTH_LONG).show());
                    redraw(ctx, PriorityWidget.class);
                    return;
                }
                case "ntimer":
                case "fan": {
                    // Heat / Cool / fan on or off, or the timer's + and −.
                    String msg;
                    try {
                        msg = NestTimer.tap(ctx, "fan".equals(op), arg);
                    } catch (Exception e) {
                        msg = "Nest: " + (e.getMessage() == null ? "didn't answer" : e.getMessage());
                    }
                    if (msg != null) {
                        String toast = msg;
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(ctx, toast, android.widget.Toast.LENGTH_SHORT).show());
                    }
                    redrawNest(ctx);
                    return;
                }
                case "nest":
                    // Warmer / cooler, or refresh. The Nest widget is redrawn by NestWatch.
                    try {
                        if ("refresh".equals(arg)) NestWatch.refresh(ctx);
                        else NestWatch.adjust(ctx, "up".equals(arg) ? 1 : -1);
                    } catch (Exception e) {
                        String why = e.getMessage() == null ? "didn't answer" : e.getMessage();
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                            android.widget.Toast.makeText(ctx, "Nest: " + why, android.widget.Toast.LENGTH_SHORT).show());
                    }
                    return;
                default:
                    break;
            }
        } catch (Exception ignored) {}
        redrawAll(ctx);
    }

    private static String group(Lifx.Light l) {
        return l.group == null || l.group.isEmpty() ? "Other" : l.group;
    }

    private static int avgPct(Map<String, Lifx.Light> lights) {
        int n = 0, sum = 0;
        for (Lifx.Light l : lights.values()) if (l.on) { n++; sum += Math.round(l.bri / 65535f * 100); }
        return n == 0 ? 0 : Math.round(sum / (float) n);
    }

    // ---- Drawing ----

    /** Redraws every Lights widget on the home screen (after any change to the lights). */
    static void redrawAll(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        for (Class<?> cls : PROVIDERS) {
            for (int id : mgr.getAppWidgetIds(new ComponentName(ctx, cls))) draw(ctx, mgr, cls, id);
        }
        LightsWidget.redrawOnly(ctx);
    }

    /** Redraws the Wi-Fi widget (after a speed test, internet check or who's-home change). */
    static void redrawWifi(Context ctx) { redraw(ctx, WifiWidget.class); }
    static void redrawNest(Context ctx) { redraw(ctx, NestWidget.class); redraw(ctx, NestTimerWidget.class); redraw(ctx, FanWidget.class); }

    /** Is any Nest widget (thermostat, Heat / Cool, fan) on the home screen? Then Nest is read more often. */
    static boolean nestWidgetsOn(Context ctx) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        for (Class<?> cls : new Class<?>[] {NestWidget.class, NestTimerWidget.class, FanWidget.class}) {
            if (mgr.getAppWidgetIds(new ComponentName(ctx, cls)).length > 0) return true;
        }
        return false;
    }
    static void redrawDoorbell(Context ctx) { redraw(ctx, DoorbellWidget.class); }
    static void redrawPrio(Context ctx) { redraw(ctx, PriorityWidget.class); }

    private static void redraw(Context ctx, Class<?> cls) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        for (int id : mgr.getAppWidgetIds(new ComponentName(ctx, cls))) draw(ctx, mgr, cls, id);
    }

    static void draw(Context ctx, AppWidgetManager mgr, Class<?> cls, int id) {
        Bundle o = mgr.getAppWidgetOptions(id);
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250), h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110);
        RemoteViews v;
        if (cls == ToggleWidget.class) v = toggle(ctx);
        else if (cls == OneLightWidget.class) v = one(ctx, id);
        else if (cls == ScenesWidget.class) v = scenes(ctx, w, h);
        else if (cls == RoomsWidget.class) v = rooms(ctx, h);
        else if (cls == BrightWidget.class) v = bright(ctx);
        else if (cls == WifiWidget.class) v = wifi(ctx, h);
        else if (cls == NestWidget.class) v = nest(ctx, h);
        else if (cls == NestTimerWidget.class) v = nestTimer(ctx);
        else if (cls == FanWidget.class) v = fanWidget(ctx);
        else if (cls == PcWidget.class) v = pcWidget(ctx);
        else if (cls == PcOffWidget.class) v = pcOffWidget(ctx);
        else if (cls == PriorityWidget.class) v = prio(ctx, id);
        else if (cls == DoorbellWidget.class) v = doorbell(ctx, w, h);
        else v = away(ctx);
        mgr.updateAppWidget(id, v);
    }

    /** A widget drawn for a given size without placing it (for checking layouts). */
    static RemoteViews preview(Context ctx, String kind, int w, int h) {
        switch (kind) {
            case "one": {
                Map<String, Lifx.Light> ls = Lifx.cached(ctx);
                if (!ls.isEmpty()) ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE).edit().putString("wone_-1", ls.keySet().iterator().next()).apply();
                return one(ctx, -1);
            }
            case "scenes": return scenes(ctx, w, h);
            case "rooms": return rooms(ctx, h);
            case "bright": return bright(ctx);
            case "away": return away(ctx);
            case "wifi": return wifi(ctx, h);
            case "nest": return nest(ctx, h);
            case "ntimer": return nestTimer(ctx);
            case "fan": return fanWidget(ctx);
            case "pc": return pcWidget(ctx);
            case "pcoff": return pcOffWidget(ctx);
            case "prio": return prio(ctx, -1);
            case "doorbell": return doorbell(ctx, w, h);
            default: return toggle(ctx);
        }
    }

    private static final int[] WP = {R.id.ww_p0, R.id.ww_p1, R.id.ww_p2, R.id.ww_p3};
    private static final int[] WD = {R.id.ww_pd0, R.id.ww_pd1, R.id.ww_pd2, R.id.ww_pd3};
    private static final int[] WN = {R.id.ww_pn0, R.id.ww_pn1, R.id.ww_pn2, R.id.ww_pn3};
    private static final int[] WS = {R.id.ww_ps0, R.id.ww_ps1, R.id.ww_ps2, R.id.ww_ps3};

    private static String ago(long at) {
        long m = (System.currentTimeMillis() - at) / 60000;
        return m < 1 ? "just now" : m < 60 ? m + " min ago" : m < 1440 ? (m / 60) + " h ago" : (m / 1440) + " d ago";
    }

    static JSONObject prioCfg(Context ctx, int widgetId) {
        try {
            String s = ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE).getString("wprio_" + widgetId, null);
            return s == null ? null : new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** Priority (1x1): the device's name, lit while it has priority, with the time left. */
    private static RemoteViews prio(Context ctx, int widgetId) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_one);
        v.setImageViewResource(R.id.wl_icon, R.drawable.wl_star);
        JSONObject cfg = prioCfg(ctx, widgetId);
        if (cfg == null) {
            v.setTextViewText(R.id.wl_name, "Priority");
            v.setTextViewText(R.id.wl_state, "Tap to pick");
            v.setImageViewResource(R.id.wl_badge, R.drawable.wl_badge_off);
            Intent pick = new Intent(ctx, PriorityConfig.class).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
            v.setOnClickPendingIntent(R.id.wl_root, PendingIntent.getActivity(ctx, 400 + widgetId, pick, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            return v;
        }
        JSONObject st = RouterControl.priorityOf(ctx, cfg.optString("mac"));
        boolean on = st.optBoolean("on");
        long until = st.optLong("until");
        String left = "";
        if (on && until > 0) {
            long m = Math.max(1, (until - System.currentTimeMillis()) / 60000);
            left = m >= 60 ? (m / 60) + "h " + (m % 60) + "m" : m + " min";
        }
        v.setTextViewText(R.id.wl_name, cfg.optString("name", "Device"));
        v.setTextViewText(R.id.wl_state, on ? (until > 0 ? left : "Priority") : "Off");
        v.setImageViewResource(R.id.wl_badge, on ? R.drawable.wl_badge_amber : R.drawable.wl_badge_off);
        v.setOnClickPendingIntent(R.id.wl_root, tap(ctx, "prio", String.valueOf(widgetId)));
        return v;
    }

    /** The PC: green dot when on; Sleep, Lock, Shut down, or Turn on when off. Asks the PC again when the last answer is old. */
    private static RemoteViews pcWidget(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_pc);
        JSONObject pc = PcLink.pc(ctx), s = PcLink.state(ctx);
        v.setOnClickPendingIntent(R.id.wp_head, pc == null ? open(ctx) : tap(ctx, "pc", "refresh"));
        if (pc == null) {
            v.setTextViewText(R.id.wp_name, "PC");
            v.setTextViewText(R.id.wp_state, "Pair it in the app");
            v.setViewVisibility(R.id.wp_on, View.GONE);
            v.setViewVisibility(R.id.wp_wake, View.GONE);
            return v;
        }
        boolean on = s.optBoolean("online");
        v.setTextViewText(R.id.wp_name, pc.optString("name", "PC"));
        v.setImageViewResource(R.id.wp_dot, on ? R.drawable.wl_dot_on : R.drawable.wl_dot_off);
        v.setTextViewText(R.id.wp_state, (on ? "On" : "Off") + (s.has("at") ? " · " + shortAgo(s.optLong("at")) : ""));
        v.setViewVisibility(R.id.wp_on, on ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.wp_wake, on ? View.GONE : View.VISIBLE);
        v.setOnClickPendingIntent(R.id.wp_sleep, tap(ctx, "pc", "sleep"));
        v.setOnClickPendingIntent(R.id.wp_lock, tap(ctx, "pc", "lock"));
        v.setOnClickPendingIntent(R.id.wp_off, tap(ctx, "pc", "shutdown"));
        v.setOnClickPendingIntent(R.id.wp_turnon, tap(ctx, "pc", "wake"));
        if (System.currentTimeMillis() - s.optLong("at") > 5 * 60_000L) {
            Context app = ctx.getApplicationContext();
            ActionReceiver.worker.execute(() -> { PcLink.refresh(app); redraw(app, PcWidget.class); });
        }
        return v;
    }

    // ---- PC shut down (1x1) ----

    /** Windows waits 10 seconds after "shutdown"; a second tap a little before that cancels it. */
    private static final long PC_UNDO_MS = 9_500;

    private static long pcOffAt(Context ctx) {
        return ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE).getLong("pcOffAt", 0);
    }

    /** Shut down, or undo a shutdown started moments ago. Returns what happened. Blocking. */
    private static String pcOff(Context ctx) throws Exception {
        JSONObject pc = PcLink.pc(ctx);
        if (pc == null) throw new Exception("Pair your PC in the app first");
        String name = pc.optString("name", "PC");
        android.content.SharedPreferences p = ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - pcOffAt(ctx) < PC_UNDO_MS) {
            p.edit().remove("pcOffAt").apply();
            PcLink.cmd(ctx, "cancel");
            PcLink.refresh(ctx);
            return "Cancelled: " + name + " stays on";
        }
        JSONObject s = PcLink.state(ctx);
        if (!s.optBoolean("online") || System.currentTimeMillis() - s.optLong("at") > 60_000) s = PcLink.refresh(ctx);
        if (!s.optBoolean("online")) return name + " is already off";
        PcLink.cmd(ctx, "shutdown");
        p.edit().putLong("pcOffAt", System.currentTimeMillis()).apply();
        // Back to the plain button when the undo time is over.
        Context app = ctx.getApplicationContext();
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() ->
            ActionReceiver.worker.execute(() -> redraw(app, PcOffWidget.class)), PC_UNDO_MS + 500);
        return name + " shuts down in 10 seconds. Tap again to undo.";
    }

    /** PC shut down (1x1): green while the PC is on; "Tap to undo" for the 10 seconds after a tap. */
    private static RemoteViews pcOffWidget(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_one);
        v.setImageViewResource(R.id.wl_icon, R.drawable.wl_power);
        JSONObject pc = PcLink.pc(ctx), s = PcLink.state(ctx);
        if (pc == null) {
            v.setTextViewText(R.id.wl_name, "PC");
            v.setTextViewText(R.id.wl_state, "Pair in the app");
            v.setImageViewResource(R.id.wl_badge, R.drawable.wl_badge_off);
            v.setOnClickPendingIntent(R.id.wl_root, open(ctx));
            return v;
        }
        long now = System.currentTimeMillis();
        boolean pending = now - pcOffAt(ctx) < PC_UNDO_MS, on = s.optBoolean("online");
        v.setTextViewText(R.id.wl_name, pc.optString("name", "PC"));
        v.setTextViewText(R.id.wl_state, pending ? "Tap to undo" : on ? "Shut down" : "Off");
        v.setImageViewResource(R.id.wl_badge, pending ? R.drawable.wl_badge_amber : on ? R.drawable.wl_badge_green : R.drawable.wl_badge_off);
        v.setOnClickPendingIntent(R.id.wl_root, tap(ctx, "pcoff", "tap"));
        if (!pending && now - s.optLong("at") > 5 * 60_000L) {
            Context app = ctx.getApplicationContext();
            ActionReceiver.worker.execute(() -> { PcLink.refresh(app); redraw(app, PcOffWidget.class); redraw(app, PcWidget.class); });
        }
        return v;
    }

    /** Nest: inside temperature, target, and warmer / cooler buttons. */
    private static RemoteViews nest(Context ctx, int h) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_nest);
        JSONObject s = NestWatch.state(ctx);
        boolean signed = !HouseActions.creds(ctx).optString("nestRefresh").isEmpty();
        if (!signed || !s.has("temp")) {
            v.setTextViewText(R.id.wn_temp, "—");
            v.setTextViewText(R.id.wn_target, signed ? "Tap to load" : "Set up Nest in the app");
            v.setViewVisibility(R.id.wn_btns, View.GONE);
            v.setOnClickPendingIntent(R.id.wn_mid, signed ? tap(ctx, "nest", "refresh") : open(ctx));
            v.setOnClickPendingIntent(R.id.wn_head, open(ctx));
            return v;
        }
        v.setTextViewText(R.id.wn_temp, NestText.temp(s, s.optDouble("temp")));
        String hvac = s.optString("hvac");
        String target = NestText.target(s) + ("HEATING".equals(hvac) ? " · heating" : "COOLING".equals(hvac) ? " · cooling" : "");
        v.setTextViewText(R.id.wn_target, target);
        v.setTextViewText(R.id.wn_hum, s.has("hum") ? Math.round(s.optDouble("hum")) + "% · " + shortAgo(s.optLong("at")) : shortAgo(s.optLong("at")));
        v.setTextViewText(R.id.wn_set, NestText.setpoint(s));
        boolean adjustable = !"MANUAL_ECO".equals(s.optString("eco")) && ("HEAT".equals(s.optString("mode")) || "COOL".equals(s.optString("mode")) || "HEATCOOL".equals(s.optString("mode")));
        v.setViewVisibility(R.id.wn_btns, adjustable && h >= 100 ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.wn_head, h >= 90 ? View.VISIBLE : View.GONE);
        v.setOnClickPendingIntent(R.id.wn_up, tap(ctx, "nest", "up"));
        v.setOnClickPendingIntent(R.id.wn_down, tap(ctx, "nest", "down"));
        v.setOnClickPendingIntent(R.id.wn_mid, tap(ctx, "nest", "refresh"));
        v.setOnClickPendingIntent(R.id.wn_head, open(ctx));
        return v;
    }

    /** Nest Heat / Cool (1x3): each lit while on; the timer square counts down while a timer runs. */
    private static RemoteViews nestTimer(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_nest_timer);
        JSONObject s = NestWatch.state(ctx), t = NestTimer.timer(ctx);
        modeCell(v, s, "HEAT", R.id.nt_heat_badge, R.id.nt_heat_state, R.drawable.wl_badge_coral);
        modeCell(v, s, "COOL", R.id.nt_cool_badge, R.id.nt_cool_state, R.drawable.wl_badge_blue);
        timeCell(v, R.id.nt_time_len, R.id.nt_time_left, R.id.nt_time_cap, t != null, t == null ? 0 : t.optLong("at"), NestTimer.minutes(ctx));
        if (HouseActions.creds(ctx).optString("nestRefresh").isEmpty()) {
            v.setTextViewText(R.id.nt_heat_state, "Set up Nest");
            v.setOnClickPendingIntent(R.id.nt_root, open(ctx));
            return v;
        }
        v.setOnClickPendingIntent(R.id.nt_heat, tap(ctx, "ntimer", "HEAT"));
        v.setOnClickPendingIntent(R.id.nt_cool, tap(ctx, "ntimer", "COOL"));
        v.setOnClickPendingIntent(R.id.nt_time_minus, tap(ctx, "ntimer", "minus"));
        v.setOnClickPendingIntent(R.id.nt_time_plus, tap(ctx, "ntimer", "plus"));
        v.setOnClickPendingIntent(R.id.nt_time_mid, tap(ctx, "ntimer", "refresh"));
        return v;
    }

    /** Heat or Cool square: "On · 21°", "Off", "Eco", or "Not here" when the system can't. */
    private static void modeCell(RemoteViews v, JSONObject s, String mode, int badge, int state, int onBadge) {
        boolean known = s.has("mode"), on = known && NestTimer.isOn(s, mode);
        v.setImageViewResource(badge, on ? onBadge : R.drawable.wl_badge_off);
        String text;
        if (!known) text = "Tap to load";
        else if (!NestTimer.available(s, mode)) text = "Not here";
        else if (on) {
            String key = "COOL".equals(mode) ? "cool" : "heat";
            text = "On" + (s.has(key) ? " · " + NestText.temp(s, s.optDouble(key)) : "");
        } else if (NestTimer.eco(s) && (mode.equals(s.optString("mode")) || "HEATCOOL".equals(s.optString("mode")))) text = "Eco";
        else text = "Off";
        v.setTextViewText(state, text);
    }

    /** The timer square: the chosen time, or the time left counting down while it runs. */
    private static void timeCell(RemoteViews v, int len, int left, int cap, boolean running, long until, int chosen) {
        long now = System.currentTimeMillis();
        boolean counting = running && until > now;
        v.setViewVisibility(len, counting ? View.GONE : View.VISIBLE);
        v.setViewVisibility(left, counting ? View.VISIBLE : View.GONE);
        if (counting) {
            v.setChronometer(left, android.os.SystemClock.elapsedRealtime() + (until - now), null, true);
            v.setChronometerCountDown(left, true);
            v.setTextViewText(cap, "left");
        } else {
            v.setChronometer(left, android.os.SystemClock.elapsedRealtime(), null, false);
            boolean noEnd = running && until == 0;
            v.setTextViewText(len, noEnd ? "∞" : NestTimer.shortLabel(chosen));
            v.setTextViewText(cap, noEnd ? "no end" : chosen > 0 ? "timer" : "no timer");
        }
    }

    /** Nest fan (1x2): lit while it runs; the timer square counts down. */
    private static RemoteViews fanWidget(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_fan);
        JSONObject s = NestWatch.state(ctx);
        boolean on = NestTimer.fanOn(s);
        v.setImageViewResource(R.id.nf_fan_badge, on ? R.drawable.wl_badge_teal : R.drawable.wl_badge_off);
        v.setTextViewText(R.id.nf_fan_state, s.has("hasFan") && !s.optBoolean("hasFan") ? "No fan wire" : on ? "On" : "Off");
        timeCell(v, R.id.nf_time_len, R.id.nf_time_left, R.id.nf_time_cap, on, s.optLong("fanUntil"), NestTimer.fanMinutes(ctx));
        if (HouseActions.creds(ctx).optString("nestRefresh").isEmpty()) {
            v.setTextViewText(R.id.nf_fan_state, "Set up Nest");
            v.setOnClickPendingIntent(R.id.nf_root, open(ctx));
            return v;
        }
        v.setOnClickPendingIntent(R.id.nf_fan, tap(ctx, "fan", "toggle"));
        v.setOnClickPendingIntent(R.id.nf_time_minus, tap(ctx, "fan", "minus"));
        v.setOnClickPendingIntent(R.id.nf_time_plus, tap(ctx, "fan", "plus"));
        v.setOnClickPendingIntent(R.id.nf_time_mid, tap(ctx, "fan", "refresh"));
        return v;
    }

    /** Doorbell: the last ring or person, with its picture when there is one. */
    private static RemoteViews doorbell(Context ctx, int w, int h) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_doorbell);
        JSONObject r = NestWatch.lastRing(ctx);
        v.setOnClickPendingIntent(R.id.wd_root, open(ctx));
        if (!r.has("at")) {
            v.setTextViewText(R.id.wd_when, "");
            v.setTextViewText(R.id.wd_msg, HouseActions.creds(ctx).optString("nestSub").isEmpty()
                ? "Turn on doorbell alerts in the app (Nest → Settings) to see rings here" : "No rings yet");
            return v;
        }
        v.setTextViewText(R.id.wd_title, "person".equals(r.optString("kind")) ? "Person at the door" : "Doorbell rang");
        v.setTextViewText(R.id.wd_when, ago(r.optLong("at")));
        java.io.File f = new java.io.File(ctx.getFilesDir(), "doorbell.jpg");
        android.graphics.Bitmap bmp = null;
        if (r.optBoolean("image") && f.exists()) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inSampleSize = 2; // a widget doesn't need the full picture (and must stay small)
            bmp = android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
        }
        if (bmp != null) {
            v.setImageViewBitmap(R.id.wd_img, bmp);
            v.setViewVisibility(R.id.wd_img, View.VISIBLE);
            v.setTextViewText(R.id.wd_msg, "");
        } else {
            v.setViewVisibility(R.id.wd_img, View.GONE);
            v.setTextViewText(R.id.wd_msg, new java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(new java.util.Date(r.optLong("at")))
                + "\n" + r.optString("device", "Doorbell") + "\n(this doorbell doesn't send pictures)");
        }
        return v;
    }

    private static String shortAgo(long at) {
        long m = (System.currentTimeMillis() - at) / 60000;
        return m < 1 ? "now" : m < 60 ? m + "m" : m < 1440 ? (m / 60) + "h" : (m / 1440) + "d";
    }

    /** Wi-Fi: internet, last speed test, how many are home; the people below when it's tall enough. */
    private static RemoteViews wifi(Context ctx, int h) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_wifi);
        android.content.SharedPreferences p = ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE);
        // Internet: what the last outage check found (only kept while the outage log is on).
        if (!WifiLog.outageWatchOn(ctx) || !p.contains("netUp")) {
            v.setTextViewText(R.id.ww_b0, "—");
            v.setTextViewText(R.id.ww_s0, "Internet");
        } else {
            boolean up = p.getBoolean("netUp", true);
            v.setTextViewText(R.id.ww_b0, up ? "Up" : "Down");
            v.setTextViewText(R.id.ww_s0, "Internet");
            v.setTextColor(R.id.ww_b0, up ? 0xFF10B981 : 0xFFF43F5E);
        }
        // Last speed test.
        try {
            JSONObject s = new JSONObject(p.getString("lastSpeed", "{}"));
            v.setTextViewText(R.id.ww_b1, s.has("down") ? Math.round(s.optDouble("down")) + " ↓" : "—");
            v.setTextViewText(R.id.ww_s1, s.has("down") ? "Mbps · " + shortAgo(s.optLong("at")) : "Speed");
        } catch (Exception e) {
            v.setTextViewText(R.id.ww_b1, "—");
        }
        // Who's home.
        JSONArray people = WifiWatch.settings(ctx).optJSONArray("people");
        JSONObject state = WifiWatch.presence(ctx);
        int n = people == null ? 0 : people.length(), home = 0;
        long now = System.currentTimeMillis();
        boolean tall = h >= 150;
        for (int i = 0; i < 4; i++) {
            if (i >= n || !tall) { v.setViewVisibility(WP[i], View.GONE); continue; }
        }
        for (int i = 0; i < n; i++) {
            JSONObject person = people.optJSONObject(i);
            String key = person.optString("key").toLowerCase(java.util.Locale.ROOT);
            JSONObject st = state.optJSONObject(key);
            boolean in = st != null && st.optBoolean("home")
                && (Presence.KEY.equals(key) || now - st.optLong("seenAt", st.optLong("since")) < 30 * 60_000L);
            if (in) home++;
            if (i < 4 && tall) {
                v.setViewVisibility(WP[i], View.VISIBLE);
                v.setImageViewResource(WD[i], in ? R.drawable.wl_dot_on : R.drawable.wl_dot_off);
                v.setTextViewText(WN[i], person.optString("name"));
                v.setTextViewText(WS[i], in ? "Home" : "Away");
            }
        }
        v.setTextViewText(R.id.ww_b2, n == 0 ? "—" : home + "/" + n);
        v.setTextViewText(R.id.ww_s2, n == 0 ? "Who's home" : "home");
        v.setViewVisibility(R.id.ww_people, tall && n > 0 ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.ww_head, h >= 100 ? View.VISIBLE : View.GONE);
        long checked = p.getLong("netCheckedAt", 0);
        v.setTextViewText(R.id.ww_when, checked > 0 && WifiLog.outageWatchOn(ctx) ? "checked " + ago(checked) : "");
        v.setOnClickPendingIntent(R.id.ww_root, open(ctx));
        return v;
    }

    private static int color(Context ctx, int res) {
        return ContextCompat.getColor(ctx, res);
    }

    private static RemoteViews toggle(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_toggle);
        Map<String, Lifx.Light> lights = Lifx.cached(ctx);
        int on = 0;
        for (Lifx.Light l : lights.values()) if (l.on) on++;
        v.setImageViewResource(R.id.wl_badge, on > 0 ? R.drawable.wl_badge : R.drawable.wl_badge_off);
        v.setTextViewText(R.id.wl_name, "Lights");
        v.setTextViewText(R.id.wl_state, lights.isEmpty() ? "Open app" : on == 0 ? "All off" : on == lights.size() ? "All on" : on + " on");
        v.setOnClickPendingIntent(R.id.wl_root, lights.isEmpty() ? open(ctx) : tap(ctx, "all", ""));
        return v;
    }

    static String oneLightId(Context ctx, int widgetId) {
        return ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE).getString("wone_" + widgetId, "");
    }

    private static RemoteViews one(Context ctx, int widgetId) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_one);
        Lifx.Light l = Lifx.cached(ctx).get(oneLightId(ctx, widgetId));
        if (l == null) {
            v.setTextViewText(R.id.wl_name, "One light");
            v.setTextViewText(R.id.wl_state, "Tap to pick");
            v.setImageViewResource(R.id.wl_badge, R.drawable.wl_badge_off);
            Intent pick = new Intent(ctx, OneLightConfig.class).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
            v.setOnClickPendingIntent(R.id.wl_root, PendingIntent.getActivity(ctx, 300 + widgetId, pick, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            return v;
        }
        v.setTextViewText(R.id.wl_name, l.label);
        v.setTextViewText(R.id.wl_state, l.on ? Math.round(l.bri / 65535f * 100) + "%" : "Off");
        v.setImageViewResource(R.id.wl_badge, l.on ? R.drawable.wl_badge : R.drawable.wl_badge_off);
        v.setOnClickPendingIntent(R.id.wl_root, tap(ctx, "light", l.id));
        return v;
    }

    private static final int[] S = {R.id.wl_s0, R.id.wl_s1, R.id.wl_s2, R.id.wl_s3, R.id.wl_s4, R.id.wl_s5, R.id.wl_s6, R.id.wl_s7};
    private static final int[] SB = {R.id.wl_sb0, R.id.wl_sb1, R.id.wl_sb2, R.id.wl_sb3, R.id.wl_sb4, R.id.wl_sb5, R.id.wl_sb6, R.id.wl_sb7};
    private static final int[] SI = {R.id.wl_si0, R.id.wl_si1, R.id.wl_si2, R.id.wl_si3, R.id.wl_si4, R.id.wl_si5, R.id.wl_si6, R.id.wl_si7};
    private static final int[] ST = {R.id.wl_st0, R.id.wl_st1, R.id.wl_st2, R.id.wl_st3, R.id.wl_st4, R.id.wl_st5, R.id.wl_st6, R.id.wl_st7};

    /** A scene's icon colour (picked in the app; built-ins have their own), as its badge drawable. */
    static int badge(JSONObject scene) {
        String c = scene.optString("color");
        if (c.isEmpty()) {
            switch (scene.optString("id")) {
                case "bright": c = "amber"; break;
                case "movie": c = "violet"; break;
                case "night": c = "coral"; break;
                case "off": c = "grey"; break;
            }
        }
        switch (c) {
            case "amber": return R.drawable.wl_badge_amber;
            case "coral": return R.drawable.wl_badge_coral;
            case "pink": return R.drawable.wl_badge_pink;
            case "violet": return R.drawable.wl_badge_violet;
            case "blue": return R.drawable.wl_badge_blue;
            case "teal": return R.drawable.wl_badge_teal;
            case "green": return R.drawable.wl_badge_green;
            case "grey": return R.drawable.wl_badge_grey;
            default: return R.drawable.wl_badge;
        }
    }

    static int icon(String name) {
        switch (name == null ? "" : name) {
            case "bulb": return R.drawable.wl_bulb;
            case "sun": return R.drawable.wl_sun;
            case "moon": return R.drawable.wl_moon;
            case "tv": return R.drawable.wl_tv;
            case "leaf": return R.drawable.wl_leaf;
            case "flame": return R.drawable.wl_flame;
            case "home": return R.drawable.wl_home;
            case "bell": return R.drawable.wl_bell;
            case "power": return R.drawable.wl_power;
            case "drop": return R.drawable.wl_drop;
            default: return R.drawable.wl_star;
        }
    }

    /** Scenes: as many buttons as fit (4 per row, 2 rows when the widget is tall enough). */
    private static RemoteViews scenes(Context ctx, int w, int h) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_scenes);
        JSONArray all = SceneTimers.scenes(ctx);
        int cols = Math.max(1, Math.min(4, w / 70)), rows = h >= 150 ? 2 : 1;
        v.setViewVisibility(R.id.wl_head, h >= 100 ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.wl_row1, rows == 2 ? View.VISIBLE : View.GONE);
        v.setTextViewText(R.id.wl_status, all.length() == 0 ? "Make scenes in the app" : "");
        for (int i = 0; i < 8; i++) {
            int col = i % 4, row = i / 4, index = row * cols + col;
            boolean show = col < cols && row < rows && index < all.length();
            v.setViewVisibility(S[i], col < cols && row < rows ? (show ? View.VISIBLE : View.INVISIBLE) : View.GONE);
            if (!show) continue;
            JSONObject s = all.optJSONObject(index);
            v.setTextViewText(ST[i], s.optString("name"));
            v.setImageViewResource(SI[i], icon(s.optString("icon")));
            v.setImageViewResource(SB[i], badge(s));
            v.setOnClickPendingIntent(S[i], tap(ctx, "scene", s.optString("id")));
        }
        v.setOnClickPendingIntent(R.id.wl_head, open(ctx));
        return v;
    }

    private static final int[] R_ROW = {R.id.wl_r0, R.id.wl_r1, R.id.wl_r2, R.id.wl_r3, R.id.wl_r4};
    private static final int[] R_ICON = {R.id.wl_ri0, R.id.wl_ri1, R.id.wl_ri2, R.id.wl_ri3, R.id.wl_ri4};
    private static final int[] R_NAME = {R.id.wl_rn0, R.id.wl_rn1, R.id.wl_rn2, R.id.wl_rn3, R.id.wl_rn4};
    private static final int[] R_STATE = {R.id.wl_rs0, R.id.wl_rs1, R.id.wl_rs2, R.id.wl_rs3, R.id.wl_rs4};

    /** Rooms: one row per room, as many as fit the height. */
    private static RemoteViews rooms(Context ctx, int h) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_rooms);
        Map<String, int[]> rooms = new TreeMap<>(); // room → {on, total}
        for (Lifx.Light l : Lifx.cached(ctx).values()) {
            int[] c = rooms.computeIfAbsent(group(l), k -> new int[2]);
            if (l.on) c[0]++;
            c[1]++;
        }
        int fit = Math.max(1, Math.min(5, (h - 40) / 48));
        List<String> names = new ArrayList<>(rooms.keySet());
        int totalOn = 0;
        for (int[] c : rooms.values()) totalOn += c[0];
        v.setTextViewText(R.id.wl_status, rooms.isEmpty() ? "Open the app to find lights" : totalOn == 0 ? "all off" : totalOn + " on");
        v.setViewVisibility(R.id.wl_head, h >= 90 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < 5; i++) {
            boolean show = i < fit && i < names.size();
            v.setViewVisibility(R_ROW[i], show ? View.VISIBLE : View.GONE);
            if (!show) continue;
            String room = names.get(i);
            int[] c = rooms.get(room);
            v.setTextViewText(R_NAME[i], room);
            v.setTextViewText(R_STATE[i], c[0] == 0 ? "off" : c[0] == c[1] ? "on" : c[0] + " of " + c[1]);
            v.setInt(R_ROW[i], "setBackgroundResource", c[0] > 0 ? R.drawable.wl_tile_on : R.drawable.wl_tile);
            v.setInt(R_ICON[i], "setColorFilter", color(ctx, c[0] > 0 ? R.color.w_on : R.color.w_fg_muted));
            v.setOnClickPendingIntent(R_ROW[i], tap(ctx, "room", room));
        }
        v.setOnClickPendingIntent(R.id.wl_head, open(ctx));
        return v;
    }

    private static RemoteViews bright(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_bright);
        Map<String, Lifx.Light> lights = Lifx.cached(ctx);
        int on = 0;
        for (Lifx.Light l : lights.values()) if (l.on) on++;
        v.setTextViewText(R.id.wl_status, lights.isEmpty() ? "Open the app to find lights" : on == 0 ? "all off" : on + " of " + lights.size() + " on");
        v.setTextViewText(R.id.wl_pct, on == 0 ? "Off" : avgPct(lights) + "%");
        v.setInt(R.id.wl_pow, "setBackgroundResource", on > 0 ? R.drawable.wl_tile_on : R.drawable.wl_tile);
        int fg = color(ctx, R.color.w_fg);
        v.setInt(R.id.wl_pow_i, "setColorFilter", on > 0 ? color(ctx, R.color.w_on) : fg);
        v.setInt(R.id.wl_down_i, "setColorFilter", fg);
        v.setInt(R.id.wl_up_i, "setColorFilter", fg);
        v.setOnClickPendingIntent(R.id.wl_pow, tap(ctx, "all", ""));
        v.setOnClickPendingIntent(R.id.wl_down, tap(ctx, "bri", "down"));
        v.setOnClickPendingIntent(R.id.wl_up, tap(ctx, "bri", "up"));
        v.setOnClickPendingIntent(R.id.wl_head, open(ctx));
        return v;
    }

    private static String clock(Context ctx, int minutes) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, minutes / 60);
        c.set(java.util.Calendar.MINUTE, minutes % 60);
        return android.text.format.DateFormat.getTimeFormat(ctx).format(c.getTime());
    }

    private static RemoteViews away(Context ctx) {
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_away);
        JSONObject vac = VacationMode.settings(ctx);
        boolean vOn = vac.optBoolean("on");
        Object from = vac.opt("from");
        String start = from instanceof Number ? clock(ctx, ((Number) from).intValue()) : "sunset";
        v.setTextViewText(R.id.wl_vac_s, vOn ? "From " + start + " until " + clock(ctx, vac.optInt("until", 1410)) : "Random lights while you're away");
        v.setTextViewText(R.id.wl_vac_t, vOn ? "ON" : "OFF");
        v.setInt(R.id.wl_vac, "setBackgroundResource", vOn ? R.drawable.wl_tile_on : R.drawable.wl_tile);
        v.setInt(R.id.wl_vac_i, "setColorFilter", color(ctx, vOn ? R.color.w_on : R.color.w_fg_muted));
        boolean bOn = Bedtime.enabled(ctx);
        v.setTextViewText(R.id.wl_bed_s, bOn ? "All lights off at " + clock(ctx, Bedtime.minutes(ctx)) : "Every light off at a set time");
        v.setTextViewText(R.id.wl_bed_t, bOn ? "ON" : "OFF");
        v.setInt(R.id.wl_bed, "setBackgroundResource", bOn ? R.drawable.wl_tile_on : R.drawable.wl_tile);
        v.setInt(R.id.wl_bed_i, "setColorFilter", color(ctx, bOn ? R.color.w_on : R.color.w_fg_muted));
        v.setOnClickPendingIntent(R.id.wl_vac, tap(ctx, "vacation", ""));
        v.setOnClickPendingIntent(R.id.wl_bed, tap(ctx, "bedtime", ""));
        return v;
    }
}
