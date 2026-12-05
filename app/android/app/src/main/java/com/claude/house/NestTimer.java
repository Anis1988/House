package com.claude.house;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Nest timers, for the 1x3 Heat / Cool widget, the 1x2 Fan widget and the app:
 * - Heat or Cool on for a while, then back to how it was before (usually off, or Eco).
 *   This phone ends it with an exact alarm; Nest is reached over the internet, so it works anywhere.
 * - The fan on for a while: Nest's own fan timer, so Nest ends it by itself.
 * The chosen times are kept here ("nestTimerMin", "nestFanMin"); the running heat/cool timer is
 * "nestTimer": { mode, at (0 = no end), before: { mode, eco } }.
 */
final class NestTimer {
    static final String ACTION = "com.claude.house.NEST_TIMER";
    private static final String TAG = "NestTimer";
    /** Heat / Cool: 30 min to 8 h, or no end (0). */
    static final int[] STEPS = {30, 60, 120, 180, 240, 360, 480, 0};
    /** Fan: 15 min to 12 h (the most Nest allows). */
    static final int[] FAN_STEPS = {15, 30, 60, 120, 240, 480, 720};

    private NestTimer() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(Lifx.PREFS, Context.MODE_PRIVATE);
    }

    static int minutes(Context ctx) { return prefs(ctx).getInt("nestTimerMin", 120); }
    static int fanMinutes(Context ctx) { return prefs(ctx).getInt("nestFanMin", 60); }

    /** The running heat/cool timer, or null. */
    static JSONObject timer(Context ctx) {
        try {
            String t = prefs(ctx).getString("nestTimer", "");
            return t.isEmpty() ? null : new JSONObject(t);
        } catch (JSONException e) {
            return null;
        }
    }

    private static void saveTimer(Context ctx, JSONObject t) {
        if (t == null) prefs(ctx).edit().remove("nestTimer").apply();
        else prefs(ctx).edit().putString("nestTimer", t.toString()).apply();
        schedule(ctx);
    }

    /** "30 min", "2 h", "No end". */
    static String label(int m) {
        if (m <= 0) return "No end";
        if (m < 60) return m + " min";
        return m % 60 == 0 ? (m / 60) + " h" : (m / 60) + " h " + (m % 60) + " min";
    }

    /** Short, for the widget: "30m", "2h", "∞". */
    static String shortLabel(int m) {
        if (m <= 0) return "∞";
        return m < 60 ? m + "m" : m % 60 == 0 ? (m / 60) + "h" : (m / 60) + "h" + (m % 60);
    }

    // ---- State ----

    /** The thermostat as last read; read again when it's more than a minute old. Blocking. */
    private static JSONObject fresh(Context ctx) throws Exception {
        JSONObject s = NestWatch.state(ctx);
        if (s.optString("name").isEmpty() || System.currentTimeMillis() - s.optLong("at") > 60_000) s = NestWatch.refresh(ctx);
        if (s.optString("name").isEmpty()) throw new Exception("No thermostat (set up Nest in the app)");
        return s;
    }

    static boolean eco(JSONObject s) { return "MANUAL_ECO".equals(s.optString("eco")); }

    /** Heating (or cooling) is on: in that mode (Heat·Cool counts for both) and not in Eco. */
    static boolean isOn(JSONObject s, String mode) {
        String m = s.optString("mode");
        return !eco(s) && (mode.equals(m) || "HEATCOOL".equals(m));
    }

    static boolean available(JSONObject s, String mode) {
        JSONArray modes = s.optJSONArray("modes");
        if (modes == null) return true;
        for (int i = 0; i < modes.length(); i++) if (mode.equals(modes.optString(i))) return true;
        return false;
    }

    static boolean fanOn(JSONObject s) { return s.optLong("fanUntil") > System.currentTimeMillis(); }

    /** For the app: { mode, eco, modes, hvac, heat, cool, scale, hasFan, fanUntil, timer, minutes, fanMinutes, steps, fanSteps }. */
    static JSONObject status(Context ctx, boolean refresh) throws JSONException {
        JSONObject s = refresh ? NestWatch.refresh(ctx) : NestWatch.state(ctx);
        JSONArray steps = new JSONArray(), fanSteps = new JSONArray();
        for (int m : STEPS) steps.put(m);
        for (int m : FAN_STEPS) fanSteps.put(m);
        JSONObject t = timer(ctx);
        return new JSONObject(s.toString())
            .put("timer", t == null ? JSONObject.NULL : new JSONObject().put("mode", t.optString("mode")).put("at", t.optLong("at")))
            .put("minutes", minutes(ctx)).put("fanMinutes", fanMinutes(ctx)).put("steps", steps).put("fanSteps", fanSteps);
    }

    // ---- Heat / Cool ----

    /** Puts the thermostat in this mode, with Eco on or off. Blocking. */
    private static void set(Context ctx, JSONObject s, String mode, boolean ecoOn) throws Exception {
        String dev = s.optString("name");
        boolean ecoNow = eco(s);
        if (ecoNow && !ecoOn) NestWatch.command(ctx, dev, "ThermostatEco.SetMode", new JSONObject().put("mode", "OFF"));
        if (!mode.equals(s.optString("mode"))) NestWatch.command(ctx, dev, "ThermostatMode.SetMode", new JSONObject().put("mode", mode));
        if (ecoOn && !ecoNow) NestWatch.command(ctx, dev, "ThermostatEco.SetMode", new JSONObject().put("mode", "MANUAL_ECO"));
        s.put("mode", mode).put("eco", ecoOn ? "MANUAL_ECO" : "OFF").put("hvac", "OFF".equals(mode) ? "OFF" : s.optString("hvac"));
        NestWatch.putState(ctx, s);
    }

    /** Heat (or Cool) on now; it goes back to how it was after `minutes` (0 = stays on). Blocking. */
    static void start(Context ctx, String mode, int minutes) throws Exception {
        JSONObject s = fresh(ctx);
        if (!available(s, mode)) throw new Exception(("COOL".equals(mode) ? "Cooling" : "Heating") + " isn't available on this Nest");
        JSONObject t = timer(ctx);
        // Switching Heat ↔ Cool while a timer runs keeps how it was before the first one.
        JSONObject before = t != null && t.optJSONObject("before") != null ? t.optJSONObject("before")
            : new JSONObject().put("mode", s.optString("mode", "OFF")).put("eco", s.optString("eco", "OFF"));
        set(ctx, s, mode, false);
        long now = System.currentTimeMillis();
        saveTimer(ctx, new JSONObject().put("mode", mode).put("at", minutes > 0 ? now + minutes * 60_000L : 0).put("before", before).put("since", now));
    }

    /**
     * After a fresh reading: if the mode was changed by hand while a timer runs (turned off, the other
     * mode, or Eco), the timer is over. Readings in the first 2 minutes are skipped (they can lag).
     */
    static void reconcile(Context ctx, JSONObject s) {
        JSONObject t = timer(ctx);
        if (t == null || System.currentTimeMillis() - t.optLong("since") < 120_000 || !s.has("mode")) return;
        if (!isOn(s, t.optString("mode"))) saveTimer(ctx, null);
    }

    /** Ends the timer now: back to how it was before it started. Blocking. */
    static void stop(Context ctx) throws Exception {
        JSONObject t = timer(ctx);
        if (t == null) return;
        JSONObject s = fresh(ctx), b = t.optJSONObject("before");
        String mode = b == null ? "" : b.optString("mode");
        boolean ecoWas = b != null && "MANUAL_ECO".equals(b.optString("eco"));
        // "Before" was already this mode with Eco off (it was on): ending means off.
        if (mode.isEmpty() || (mode.equals(t.optString("mode")) && !ecoWas)) mode = "OFF";
        set(ctx, s, mode, ecoWas && !"OFF".equals(mode));
        saveTimer(ctx, null);
    }

    /** Heat or Cool tapped: off if it's on, else on for the chosen time. Returns what happened. Blocking. */
    static String toggle(Context ctx, String mode) throws Exception {
        String what = "COOL".equals(mode) ? "Cooling" : "Heating";
        JSONObject t = timer(ctx);
        if (t != null && mode.equals(t.optString("mode"))) { stop(ctx); return what + " off"; }
        JSONObject s = fresh(ctx);
        if (t == null && isOn(s, mode)) {
            set(ctx, s, "OFF", false);
            return what + " off";
        }
        int m = minutes(ctx);
        start(ctx, mode, m);
        return what + " on" + (m > 0 ? " for " + label(m) : "");
    }

    // ---- Fan ----

    /** The fan on for `minutes` (Nest stops it), or off (0). Blocking. */
    static void fan(Context ctx, int minutes) throws Exception {
        JSONObject s = fresh(ctx);
        if (!s.optBoolean("hasFan")) throw new Exception("This Nest has no fan control (it needs a fan wire)");
        JSONObject p = minutes > 0 ? new JSONObject().put("timerMode", "ON").put("duration", (minutes * 60) + "s") : new JSONObject().put("timerMode", "OFF");
        try {
            NestWatch.command(ctx, s.optString("name"), "Fan.SetTimer", p);
        } catch (Exception e) {
            String msg = String.valueOf(e.getMessage());
            if (!msg.contains("not allowed in current thermostat mode")) throw e;
            String why = eco(s) ? "in Eco" : "OFF".equals(s.optString("mode")) ? "Off" : "in this mode";
            throw new Exception("The Nest won't let apps " + (minutes > 0 ? "start" : "change") + " the fan while it's " + why
                    + ". Turn on Heat or Cool first (it can stay set so it doesn't run), or use the fan button on the thermostat.");
        }
        s.put("fanUntil", minutes > 0 ? System.currentTimeMillis() + minutes * 60_000L : 0);
        NestWatch.putState(ctx, s);
        schedule(ctx);
    }

    static String fanToggle(Context ctx) throws Exception {
        JSONObject s = fresh(ctx);
        if (fanOn(s)) { fan(ctx, 0); return "Fan off"; }
        int m = fanMinutes(ctx);
        fan(ctx, m);
        return "Fan on for " + label(m);
    }

    // ---- The time: + and − ----

    /** Next / previous time. If it's running, it now ends that long from now. Returns a message or null. Blocking. */
    static String step(Context ctx, boolean isFan, int dir) throws Exception {
        int[] steps = isFan ? FAN_STEPS : STEPS;
        int now = isFan ? fanMinutes(ctx) : minutes(ctx), i = 0;
        for (int k = 0; k < steps.length; k++) if (steps[k] == now) i = k;
        int next = steps[Math.max(0, Math.min(steps.length - 1, i + dir))];
        prefs(ctx).edit().putInt(isFan ? "nestFanMin" : "nestTimerMin", next).apply();
        if (isFan) {
            if (fanOn(NestWatch.state(ctx))) { fan(ctx, next); return "Fan on for " + label(next); }
            return null;
        }
        JSONObject t = timer(ctx);
        if (t != null) {
            t.put("at", next > 0 ? System.currentTimeMillis() + next * 60_000L : 0);
            saveTimer(ctx, t);
            return next > 0 ? ("COOL".equals(t.optString("mode")) ? "Cooling" : "Heating") + " for " + label(next) + " from now" : "Stays on until you turn it off";
        }
        return null;
    }

    /** A widget button: "HEAT", "COOL", "toggle" (fan), "plus", "minus". Returns a message or null. Blocking. */
    static String tap(Context ctx, boolean isFan, String arg) throws Exception {
        switch (arg) {
            case "plus": return step(ctx, isFan, 1);
            case "minus": return step(ctx, isFan, -1);
            case "refresh": NestWatch.refresh(ctx); return null;
            default: return isFan ? fanToggle(ctx) : toggle(ctx, arg);
        }
    }

    // ---- The alarm ----

    private static PendingIntent alarm(Context ctx) {
        Intent i = new Intent(ctx, ActionReceiver.class).setAction(ACTION);
        return PendingIntent.getBroadcast(ctx, 14, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Wakes up when the heat/cool timer ends, or when the fan stops (to redraw). Also on boot. */
    static void schedule(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        am.cancel(alarm(ctx));
        long next = 0, now = System.currentTimeMillis();
        JSONObject t = timer(ctx);
        if (t != null && t.optLong("at") > 0) next = t.optLong("at");
        long fan = NestWatch.state(ctx).optLong("fanUntil");
        if (fan > now && (next == 0 || fan < next)) next = fan;
        if (next == 0) return;
        if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm(ctx));
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, alarm(ctx));
    }

    /** The alarm: end the timer if it's due. No internet: try again in 5 minutes. */
    static void fire(Context ctx) {
        long now = System.currentTimeMillis();
        JSONObject t = timer(ctx);
        if (t != null && t.optLong("at") > 0 && t.optLong("at") <= now + 5_000) {
            try {
                JSONObject s = NestWatch.refresh(ctx);
                // Changed by hand meanwhile (another mode, or Eco)? Leave it as it is.
                if (t.optString("mode").equals(s.optString("mode")) && !eco(s)) stop(ctx);
                else saveTimer(ctx, null);
            } catch (Exception e) {
                Log.w(TAG, "fire", e);
                try {
                    saveTimer(ctx, t.put("at", now + 5 * 60_000L).put("retrying", true));
                } catch (JSONException ignored) {}
            }
        }
        JSONObject s = NestWatch.state(ctx);
        if (s.optLong("fanUntil") > 0 && s.optLong("fanUntil") <= now + 5_000) {
            try {
                NestWatch.putState(ctx, s.put("fanUntil", 0));
            } catch (JSONException ignored) {}
        }
        schedule(ctx);
        Widgets.redrawNest(ctx);
    }
}
