// Dates and sums for the weekly view. Weeks start on Monday, as in the month.
import { addDays } from './bills.js';

export function weekStart(key) {
  const weekday = new Date(`${key}T00:00:00Z`).getUTCDay();
  return addDays(key, -((weekday + 6) % 7));
}

export const weekDays = (start) => Array.from({ length: 7 }, (_, i) => addDays(start, i));

// "21 to 27 December", or "28 December to 3 January"
export function weekLabel(start) {
  const end = addDays(start, 6);
  const text = (key, options) => new Date(`${key}T00:00:00Z`).toLocaleDateString('en-GB', { timeZone: 'UTC', ...options });
  const from = start.slice(0, 7) === end.slice(0, 7) ? { day: 'numeric' } : { day: 'numeric', month: 'long' };
  return `${text(start, from)} to ${text(end, { day: 'numeric', month: 'long' })}`;
}

// Sums of small amounts can end just below the goal (0.1 + 0.2 is not quite 0.3).
const NEARLY = 1e-6;

// Without a goal, logging anything counts.
export const isMet = (total, goal) => (goal ? total >= goal - NEARLY : total > 0);
export const daysMet = (totals, goal) => totals.filter((total) => isMet(total, goal)).length;
export const leftToday = (total, goal) => (goal && !isMet(total, goal) ? Math.round((goal - total) * 100) / 100 : 0);

// How to reach the goal with one-tap buttons: the largest that fits exactly, or else the largest.
export function tapsFor(left, amounts) {
  const sizes = [...amounts].filter((amount) => amount > 0).sort((a, b) => b - a);
  if (!sizes.length || !(left > 0)) return null;
  const exact = sizes.find((size) => Math.abs(left / size - Math.round(left / size)) < NEARLY && left / size > 0.5);
  const amount = exact || sizes[0];
  return { amount, count: Math.ceil(left / amount - NEARLY) };
}

// Up to three things worth saying about a week, from items { goal, totals, before }: the goal met
// most often, one more habit, and the goal nearest to done today. For an earlier week the
// last one is the habit that went worst. `before` has nulls where the week is not known.
export function weekFacts(items, thisWeek) {
  const facts = items.map((item) => ({
    kind: 'met', item, met: daysMet(item.totals, item.goal),
    metBefore: item.before.includes(null) ? null : daysMet(item.before, item.goal),
  })).sort((a, b) => b.met - a.met);
  const first = facts.find(({ item }) => item.goal) || facts[0];
  if (!first) return [];
  const others = facts.filter((fact) => fact !== first);
  const second = others.find(({ item }) => !item.goal && item.totals.every((total) => total > 0)) || others[0];

  let third = others.filter((fact) => fact !== second).at(-1);
  if (thisWeek) {
    const today = ({ totals, goal }) => totals.at(-1) / goal;
    const nearest = items.filter(({ goal, totals }) => leftToday(totals.at(-1), goal)).sort((a, b) => today(b) - today(a))[0];
    if (nearest) third = { kind: 'left', item: nearest, left: leftToday(nearest.totals.at(-1), nearest.goal) };
  }
  return [first, second, third].filter(Boolean);
}
