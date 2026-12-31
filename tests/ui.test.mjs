import test from 'node:test';
import assert from 'node:assert/strict';
import { count, escapeHtml, formatNumber, formatINR, shortINR, shortDate, weekdayDate } from '../public/ui.js';

test('counted words', () => {
  assert.equal(count(1, 'bill'), '1 bill');
  assert.equal(count(0, 'bill'), '0 bills');
  assert.equal(count(2, 'open deal'), '2 open deals');
});

test('amounts, with .00 only where there is room', () => {
  assert.equal(formatNumber(1234567.891), '12,34,567.89');
  assert.equal(formatINR(5000), '₹5,000.00');
  assert.equal(shortINR(5000), '₹5,000');
  assert.equal(shortINR(5000.5), '₹5,000.50');
});

test('dates', () => {
  assert.equal(shortDate('2027-01-02'), '2 Jan');
  assert.equal(weekdayDate('2027-01-02'), 'Sat 2 Jan');
});

test('names cannot add HTML', () => {
  assert.equal(escapeHtml('<b>"A" & \'B\'</b>'), '&lt;b&gt;&quot;A&quot; &amp; &#039;B&#039;&lt;/b&gt;');
  assert.equal(escapeHtml(undefined), '');
});
