// Keeps the Android home-screen widget (android/.../NutriWidget.java) in step
// with the journal. Only runs inside the Android app.
//
// The widget can't read the app's storage, so the app sends it a small
// summary of today after every change. The widget's "+250 ml" button works
// without opening the app: the shell queues those taps, and the app adds them
// to the journal the next time it runs (then confirms, so a tap is never
// counted twice or lost).
import * as store from './data/store.js';
import * as native from './native.js';
import { sumNutrients } from './core/calc.js';
import { waterOn, WATER_GOAL_ML } from './core/activity.js';
import { today } from './core/dates.js';

const clamp = (v) => (Number.isFinite(v) && v > 0 ? Math.round(v) : 0);

/**
 * What the widget shows. Pure, for tests. goal: target values or null when
 * no targets are set yet (the widget then asks to open the app).
 */
export function widgetSummary({ date, goal, entries, water }) {
  const eaten = sumNutrients(entries);
  return {
    date,
    kcal: clamp(eaten.kcal),
    kcalTarget: goal ? clamp(goal.kcal) : 0,
    protein: clamp(eaten.protein),
    proteinTarget: goal ? clamp(goal.protein) : 0,
    waterMl: waterOn(water, date),
    waterGoalMl: WATER_GOAL_ML,
  };
}

/** Water from widget taps: [{ id, date, ml }] → per-date totals, ignoring bad items. */
export function pendingByDate(items) {
  const out = {};
  for (const it of items || []) {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(it?.date || '') || !Number.isFinite(it.ml) || it.ml <= 0 || it.ml > 1000) continue;
    out[it.date] = (out[it.date] || 0) + it.ml;
  }
  return out;
}

let running = false;
let again = false;

async function sync() {
  if (running) {
    again = true;
    return;
  }
  running = true;
  try {
    do {
      again = false;
      // 1. Water tapped on the widget since the last sync
      const { items = [] } = await native.pendingWater().catch(() => ({}));
      if (items.length) {
        for (const [date, ml] of Object.entries(pendingByDate(items))) await store.addWaterMl(date, ml);
        await native.ackWater(items.map((it) => it.id));
      }
      // 2. Today's numbers for the widget
      const date = today();
      const [targets, entries, water] = await Promise.all([store.getTargets(), store.getEntriesForDate(date), store.getWater()]);
      await native.updateWidget(widgetSummary({ date, goal: store.targetValues(targets), entries, water }));
    } while (again);
  } catch {
    // Older app versions without a widget: nothing to do.
  } finally {
    running = false;
  }
}

let timer = 0;
const soon = () => {
  clearTimeout(timer);
  timer = setTimeout(sync, 300);
};

export function startWidgetSync() {
  if (!native.IN_APP) return;
  store.onChange(soon);
  // The shell calls this when the app comes back to the screen.
  globalThis.__nutriNativeEvent = (what) => {
    if (what === 'resume') soon();
  };
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') soon();
  });
  sync();
}
