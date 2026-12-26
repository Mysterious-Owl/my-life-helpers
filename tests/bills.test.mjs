import test from 'node:test';
import assert from 'node:assert/strict';
import { addDays, daysBetween, lastOn, nextAfter, billDates, newBillDates, expectedBill, dueStrip } from '../public/bills.js';

test('month ends and year change', () => {
  assert.equal(addDays('2026-12-31', 1), '2027-01-01');
  assert.equal(addDays('2028-02-28', 1), '2028-02-29');
  assert.equal(daysBetween('2026-12-25', '2027-01-05'), 11);
  assert.equal(lastOn(31, '2027-03-01'), '2027-02-28');
  assert.equal(nextAfter(31, '2027-01-31'), '2027-02-28');
  assert.equal(nextAfter(5, '2026-12-05'), '2027-01-05');
});

test('bill dates, stored or from the card', () => {
  const card = { billDay: 16, dueDay: 5 };
  assert.deepEqual(expectedBill('a', card, [], '2026-12-25'), { billDate: '2026-12-16', dueDate: '2027-01-05' });
  assert.equal(expectedBill('a', { ...card, skippedBill: '2026-12-16' }, [], '2026-12-25'), null);
  const bill = { cardId: 'a', billDate: '2026-12-16', dueDate: '2027-01-05' };
  assert.equal(expectedBill('a', card, [bill], '2026-12-25'), null);
  assert.deepEqual(newBillDates('a', card, [bill], '2026-12-25'), { billDate: '2027-01-16', dueDate: '2027-02-05' });
  assert.deepEqual(billDates({ dateAdded: '2026-12-20T10:00:00Z' }, card), { billDate: '2026-12-16', dueDate: '2027-01-05' });
});

test('the 14-day strip', () => {
  const due = ['2026-12-24', '2026-12-25', '2026-12-26', '2027-01-01', '2027-01-02', '2027-01-07', '2027-01-08'].map((dueDate) => ({ dueDate }));
  const { late, soon, later, days } = dueStrip(due, '2026-12-25');
  const dates = (list) => list.map(({ dueDate }) => dueDate);
  assert.deepEqual(dates(late), ['2026-12-24']);
  assert.deepEqual(dates(soon), ['2026-12-25', '2026-12-26', '2027-01-01', '2027-01-02', '2027-01-07']);
  assert.deepEqual(dates(later), ['2027-01-08']);
  assert.equal(days.length, 14);
  assert.deepEqual([days[0].key, days[13].key], ['2026-12-25', '2027-01-07']);
  assert.deepEqual(days.filter((d) => d.bills.length).map((d) => d.key), dates(soon));
});
