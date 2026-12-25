import test from 'node:test';
import assert from 'node:assert/strict';
import { addMoney, groupDeals, netOf, originalAmount, splitPayment } from '../public/deals.js';

const deal = (personId, type, amount, day, more = {}) => ({ personId, type, amount, dateAdded: `2026-12-${day}T10:00:00.000Z`, isPaid: false, ...more });
const deals = {
  dinner: deal('rahul', 'given', 1200, '18'),
  cab: deal('rahul', 'given', 800, '12'),
  movie: deal('rahul', 'given', 400, '06'),
  old: deal('rahul', 'given', 999, '01', { isPaid: true }),
  priya: deal('priya', 'taken', 650, '10'),
};
const rahul = groupDeals(deals)[0].open;

test('one group a person, open deals only', () => {
  const groups = groupDeals(deals);
  assert.deepEqual(groups.map(({ personId, net }) => [personId, net]), [['rahul', 2400], ['priya', -650]]);
  assert.deepEqual(rahul.map(([id]) => id), ['dinner', 'cab', 'movie']);
});

test('money adds up in paise', () => {
  assert.equal(addMoney(0.1, 0.2), 0.3);
  assert.equal(netOf([{ type: 'given', amount: 1.1 }, { type: 'taken', amount: 1 }]), 0.1);
});

test('a part payment goes to the oldest deal first', () => {
  assert.deepEqual(splitPayment(rahul, 100), { settled: [], part: { id: 'movie', paid: 100, left: 300 } });
  assert.deepEqual(splitPayment(rahul, 400), { settled: ['movie'], part: null });
  assert.deepEqual(splitPayment(rahul, 1000.55), { settled: ['movie'], part: { id: 'cab', paid: 600.55, left: 199.45 } });
});

test('paying all of it settles every deal, more than that is refused', () => {
  assert.deepEqual(splitPayment(rahul, 2400), { settled: ['dinner', 'cab', 'movie'], part: null });
  for (const amount of [2400.01, 0, 0.001, -5, NaN]) assert.equal(splitPayment(rahul, amount), null);
});

test('deals in both directions: only the side that owes more goes down', () => {
  const mixed = [['g', deal('x', 'given', 1000, '02')], ['t', deal('x', 'taken', 300, '01')]];
  assert.deepEqual(splitPayment(mixed, 500), { settled: [], part: { id: 'g', paid: 500, left: 500 } });
  assert.deepEqual(splitPayment(mixed, 700), { settled: ['g', 't'], part: null });
  assert.deepEqual(splitPayment([['t', deal('x', 'taken', 300, '01')]], 299.99), { settled: [], part: { id: 't', paid: 299.99, left: 0.01 } });
});

test('the original amount counts settled parts only', () => {
  const after = {
    a: deal('x', 'given', 700, '01'),
    p1: deal('x', 'given', 300, '01', { isPaid: true, partOf: 'a' }),
    p2: deal('x', 'given', 200, '01', { isPaid: true, partOf: 'a' }),
    reopened: deal('x', 'given', 50, '01', { partOf: 'a' }),
  };
  assert.equal(originalAmount(after, 'a'), 1200);
  assert.equal(groupDeals(after)[0].net, 750);
});
