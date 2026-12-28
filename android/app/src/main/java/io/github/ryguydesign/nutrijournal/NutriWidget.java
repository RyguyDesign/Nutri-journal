package io.github.ryguydesign.nutrijournal;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;
import java.time.LocalDate;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Home-screen widget: calories left (or over), protein eaten / target, water
 * so far, and a "+250 ml" button that logs water without opening the app.
 *
 * The numbers come from the app (js/widget.js sends a summary through the
 * bridge after every change). Water tapped on the widget is queued here and
 * added to the journal by the app the next time it runs; until then the
 * widget adds the queued water to what it shows. On a new day the widget
 * shows the day as empty until the app sends fresh numbers.
 *
 * Not exported: only the launcher (via the system) and this app can send it
 * anything, so other apps can't log water.
 */
public class NutriWidget extends AppWidgetProvider {
    static final String ACTION_ADD_WATER = "io.github.ryguydesign.nutrijournal.ADD_WATER";
    static final int WATER_STEP_ML = 250;
    private static final String PREFS = "widget";
    private static final int MAX_PENDING = 200;

    // ---- Data from the app ---------------------------------------------------

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static int num(JSONObject o, String k) {
        double v = o.optDouble(k, 0);
        if (Double.isNaN(v) || Double.isInfinite(v) || v < 0) return 0;
        return (int) Math.min(100000, Math.round(v));
    }

    /** Store the app's summary (validated) and redraw. Returns false if unusable. */
    static boolean saveSummary(Context c, JSONObject s) {
        if (s == null || !s.optString("date").matches("\\d{4}-\\d{2}-\\d{2}")) return false;
        try {
            JSONObject clean = new JSONObject()
                    .put("date", s.optString("date"))
                    .put("kcal", num(s, "kcal"))
                    .put("kcalTarget", num(s, "kcalTarget"))
                    .put("protein", num(s, "protein"))
                    .put("proteinTarget", num(s, "proteinTarget"))
                    .put("waterMl", num(s, "waterMl"))
                    .put("waterGoalMl", num(s, "waterGoalMl"));
            prefs(c).edit().putString("summary", clean.toString()).apply();
        } catch (Exception e) {
            return false;
        }
        updateAll(c);
        return true;
    }

    /** Queued widget water: [{ id, date, ml }]. */
    static synchronized JSONArray pending(Context c) {
        try {
            return new JSONArray(prefs(c).getString("pending", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    /** Forget queued water the app has added to the journal. */
    static synchronized void ack(Context c, JSONArray ids) {
        JSONArray keep = new JSONArray();
        JSONArray all = pending(c);
        for (int i = 0; i < all.length(); i++) {
            JSONObject it = all.optJSONObject(i);
            if (it == null) continue;
            boolean done = false;
            for (int j = 0; j < ids.length(); j++) if (ids.optLong(j, -1) == it.optLong("id")) done = true;
            if (!done) keep.put(it);
        }
        prefs(c).edit().putString("pending", keep.toString()).apply();
    }

    private static synchronized void addPending(Context c, int ml) {
        JSONArray all = pending(c);
        if (all.length() >= MAX_PENDING) return;
        SharedPreferences p = prefs(c);
        long id = p.getLong("nextId", 1);
        try {
            all.put(new JSONObject().put("id", id).put("date", LocalDate.now().toString()).put("ml", ml));
        } catch (Exception e) {
            return;
        }
        p.edit().putString("pending", all.toString()).putLong("nextId", id + 1).apply();
    }

    // ---- Widget --------------------------------------------------------------

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) manager.updateAppWidget(id, render(context));
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (ACTION_ADD_WATER.equals(intent.getAction())) {
            addPending(context, WATER_STEP_ML);
            updateAll(context);
        }
    }

    static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, NutriWidget.class));
        if (ids.length == 0) return;
        RemoteViews v = render(c);
        for (int id : ids) m.updateAppWidget(id, v);
    }

    private static String n(int v) {
        return String.format(Locale.UK, "%,d", v);
    }

    /** 1250 → "1.25", 2500 → "2.5" (litres). */
    private static String litres(int ml) {
        String s = String.format(Locale.UK, "%.2f", ml / 1000.0);
        return s.replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    static RemoteViews render(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_nutri);

        Intent open = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        Intent water = new Intent(c, NutriWidget.class).setAction(ACTION_ADD_WATER);
        v.setOnClickPendingIntent(R.id.widget_add_water, PendingIntent.getBroadcast(c, 1, water, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));

        JSONObject s = null;
        try {
            s = new JSONObject(prefs(c).getString("summary", ""));
        } catch (Exception ignored) {
            // no summary yet
        }
        String today = LocalDate.now().toString();
        int queued = 0;
        JSONArray q = pending(c);
        for (int i = 0; i < q.length(); i++) {
            JSONObject it = q.optJSONObject(i);
            if (it != null && today.equals(it.optString("date"))) queued += it.optInt("ml");
        }

        boolean ready = s != null && s.optInt("kcalTarget") > 0;
        v.setViewVisibility(R.id.widget_numbers, ready ? View.VISIBLE : View.GONE);
        v.setViewVisibility(R.id.widget_setup, ready ? View.GONE : View.VISIBLE);

        boolean isToday = s != null && today.equals(s.optString("date"));
        int waterGoal = s != null && s.optInt("waterGoalMl") > 0 ? s.optInt("waterGoalMl") : 2500;
        int waterMl = (isToday ? s.optInt("waterMl") : 0) + queued;
        v.setTextViewText(R.id.widget_water, c.getString(R.string.widget_water_value, litres(waterMl), litres(waterGoal)));
        if (!ready) return v;

        int kcal = isToday ? s.optInt("kcal") : 0;
        int target = s.optInt("kcalTarget");
        int protein = isToday ? s.optInt("protein") : 0;
        int proteinTarget = s.optInt("proteinTarget");
        boolean over = kcal > target;

        v.setTextViewText(R.id.widget_kcal_big, n(Math.abs(target - kcal)));
        v.setTextColor(R.id.widget_kcal_big, c.getColor(over ? R.color.over : R.color.accent));
        v.setTextViewText(R.id.widget_kcal_label, c.getString(over ? R.string.widget_kcal_over : R.string.widget_kcal_left));
        v.setTextViewText(R.id.widget_kcal_detail, c.getString(R.string.widget_kcal_detail, n(kcal), n(target)));
        v.setViewVisibility(R.id.widget_bar, over ? View.GONE : View.VISIBLE);
        v.setViewVisibility(R.id.widget_bar_over, over ? View.VISIBLE : View.GONE);
        v.setProgressBar(R.id.widget_bar, 1000, (int) Math.round(1000.0 * kcal / target), false);
        v.setTextViewText(R.id.widget_protein, c.getString(R.string.widget_protein_value, n(protein), n(proteinTarget)));
        return v;
    }
}
