import { test } from 'node:test';
import assert from 'node:assert/strict';
import { widgetSummary, pendingByDate } from '../js/widget.js';

test('widget summary: today\'s totals and targets, rounded, never negative', () => {
  const s = widgetSummary({
    date: '2026-12-28',
    goal: { kcal: 2170, protein: 156, carbs: 10, fat: 167 },
    entries: [{ kcal: 520.4, protein: 40.6 }, { kcal: 310, protein: 25 }, { kcal: -5 }],
    water: { '2026-12-28': 1250, '2026-12-27': 2000 },
  });
  assert.deepEqual(s, { date: '2026-12-28', kcal: 825, kcalTarget: 2170, protein: 66, proteinTarget: 156, waterMl: 1250, waterGoalMl: 2500 });
});

test('widget summary without targets asks for set-up (target 0)', () => {
  const s = widgetSummary({ date: '2026-12-28', goal: null, entries: [], water: {} });
  assert.equal(s.kcalTarget, 0);
  assert.equal(s.waterMl, 0);
});

test('widget water taps are grouped per day; bad items are ignored', () => {
  assert.deepEqual(pendingByDate([
    { id: 1, date: '2026-12-28', ml: 250 },
    { id: 2, date: '2026-12-28', ml: 250 },
    { id: 3, date: '2026-12-27', ml: 250 },
    { id: 4, date: 'yesterday', ml: 250 },
    { id: 5, date: '2026-12-28', ml: 99999 },
    { id: 6, date: '2026-12-28', ml: -250 },
    null,
  ]), { '2026-12-28': 500, '2026-12-27': 250 });
});
