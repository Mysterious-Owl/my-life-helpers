// Bill date rules, shared by the Cards page and mirrored in the Android app (Bills.kt).
// Dates are "YYYY-MM-DD" strings, which also compare correctly with < and >.

const pad = (n) => String(n).padStart(2, '0');
export const dayKey = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;

const utc = (key) => new Date(`${key}T00:00:00Z`);
const utcKey = (d) => d.toISOString().slice(0, 10);

export function addDays(key, days) {
  const d = utc(key);
  d.setUTCDate(d.getUTCDate() + days);
  return utcKey(d);
}

export const daysBetween = (from, to) => Math.round((utc(to) - utc(from)) / 86400000);

// The given day of the month, `offset` months from `key`. The 31st becomes the 30th or 28th where needed.
function dayInMonth(key, offset, day) {
  const d = utc(key);
  const y = d.getUTCFullYear();
  const m = d.getUTCMonth() + offset;
  const last = new Date(Date.UTC(y, m + 1, 0)).getUTCDate();
  return utcKey(new Date(Date.UTC(y, m, Math.min(day, last))));
}

// Latest date falling on `day` that is not after `key`.
export function lastOn(day, key) {
  const here = dayInMonth(key, 0, day);
  return here <= key ? here : dayInMonth(key, -1, day);
}

// First date falling on `day` that is after `key`.
export function nextAfter(day, key) {
  const here = dayInMonth(key, 0, day);
  return here > key ? here : dayInMonth(key, 1, day);
}

// A bill's dates. Bills added before dates were stored get them from the card.
export function billDates(bill, card) {
  const dueDate = bill.dueDate || nextAfter(Number(card.dueDay) || 31, addDays(dayKey(new Date(bill.dateAdded)), -1));
  const billDate = bill.billDate || (card.billDay ? lastOn(Number(card.billDay), addDays(dueDate, -1)) : null);
  return { billDate, dueDate };
}

const hasBill = (cardId, card, bills, billDate) =>
  bills.some((bill) => bill.cardId === cardId && billDates(bill, card).billDate === billDate);

// Dates for a bill being added now: the latest statement, or the next one if that is already in.
export function newBillDates(cardId, card, bills, today) {
  if (!card.billDay) return { billDate: null, dueDate: nextAfter(Number(card.dueDay), addDays(today, -1)) };
  let billDate = lastOn(Number(card.billDay), today);
  if (hasBill(cardId, card, bills, billDate)) billDate = nextAfter(Number(card.billDay), billDate);
  return { billDate, dueDate: nextAfter(Number(card.dueDay), billDate) };
}

// Dates of the latest statement if no bill was added for it, otherwise null.
export function expectedBill(cardId, card, bills, today) {
  if (!card.billDay) return null;
  const billDate = lastOn(Number(card.billDay), today);
  if (card.skippedBill === billDate || hasBill(cardId, card, bills, billDate)) return null;
  return { billDate, dueDate: nextAfter(Number(card.dueDay), billDate) };
}

// Days shown on Home, and from how many days ahead a due date is red.
const STRIP_DAYS = 14;
export const URGENT_DAYS = 7;

// Splits what is due into late, on the strip, and after it. One entry a day, today first.
export function dueStrip(due, today) {
  const days = Array.from({ length: STRIP_DAYS }, (_, i) => {
    const key = addDays(today, i);
    return { key, urgent: i <= URGENT_DAYS, bills: due.filter(({ dueDate }) => dueDate === key) };
  });
  return {
    days,
    late: due.filter(({ dueDate }) => dueDate < today),
    soon: days.flatMap(({ bills }) => bills),
    later: due.filter(({ dueDate }) => dueDate > days.at(-1).key),
  };
}
