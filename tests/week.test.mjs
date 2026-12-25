import test from 'node:test';
import assert from 'node:assert/strict';
import { weekStart, weekDays, weekLabel, daysMet, isMet, leftToday, tapsFor, weekFacts } from '../public/week.js';

test('weeks start on Monday, over month and year ends', () => {
  assert.equal(weekStart('2026-12-25'), '2026-12-21');
  assert.equal(weekStart('2026-12-21'), '2026-12-21');
  assert.equal(weekStart('2026-12-27'), '2026-12-21');
  assert.equal(weekStart('2027-01-01'), '2026-12-28');
  assert.deepEqual(weekDays('2026-12-28').slice(3, 5), ['2026-12-31', '2027-01-01']);
  assert.equal(weekLabel('2026-12-21'), '21 to 27 December');
  assert.equal(weekLabel('2026-12-28'), '28 December to 3 January');
});

test('goals met, or logged where there is no goal', () => {
  assert.equal(daysMet([2500, 2499, 3000, 0], 2500), 2);
  assert.equal(daysMet([1, 0, 2], null), 2);
  assert.ok(isMet(0.1 + 0.2, 0.3));
  assert.ok(isMet(0.7 + 0.1, 0.8));
});

test('what is left today', () => {
  assert.equal(leftToday(1500, 2500), 1000);
  assert.equal(leftToday(2600, 2500), 0);
  assert.equal(leftToday(0, null), 0);
  assert.equal(leftToday(1.1, 5), 3.9);
  assert.deepEqual(tapsFor(1000, [250, 500]), { amount: 500, count: 2 });
  assert.deepEqual(tapsFor(250, [250, 500]), { amount: 250, count: 1 });
  assert.deepEqual(tapsFor(600, [250, 500]), { amount: 500, count: 2 });
  assert.equal(tapsFor(0, [1]), null);
});

test('three facts about a week', () => {
  const all = (n) => Array(7).fill(n);
  const water = { goal: 10, totals: [10, 10, 10, 10, 6], before: [10, 10, 10, 0, 0, 0, 0] };
  const walk = { goal: 5, totals: [2, 5, 0, 5, 2], before: all(null) };
  const vitamin = { goal: null, totals: [1, 1, 1, 1, 1], before: all(1) };
  const reading = { goal: null, totals: [0, 1, 0, 0, 0], before: all(0) };
  const now = weekFacts([reading, walk, vitamin, water], true);
  assert.deepEqual(now.map(({ item }) => item), [water, vitamin, water]);
  assert.deepEqual([now[0].met, now[0].metBefore, now[1].met, now[2].kind, now[2].left], [4, 3, 5, 'left', 4]);
  assert.equal(weekFacts([walk], true)[0].metBefore, null);

  const earlier = weekFacts([reading, walk, vitamin, water], false);
  assert.deepEqual(earlier.map(({ item }) => item), [water, vitamin, reading]);
  assert.deepEqual(weekFacts([], true), []);
  assert.equal(weekFacts([reading], false).length, 1);
});
