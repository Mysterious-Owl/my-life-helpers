import test from 'node:test';
import assert from 'node:assert/strict';
import { splitTasks, describeOpen, listNames, tasksIn } from '../public/tasks.js';

const ids = (list) => list.map(([id]) => id).join(' ');
const tasks = {
  old: { title: 'Old', at: '2026-12-01' },
  new: { title: 'New', at: '2026-12-20' },
  late: { title: 'Late', at: '2026-12-01', date: '2026-12-30' },
  soon: { title: 'Soon', at: '2026-12-01', date: '2027-01-02' },
  star: { title: 'Star', at: '2026-12-01', star: true },
  did: { title: 'Did', done: true, doneAt: '2026-12-02' },
  just: { title: 'Just', done: true, doneAt: '2026-12-31' },
  left: { done: true },
};

test('starred, then by date, then newest', () => {
  const { open, done } = splitTasks(tasks);
  assert.equal(ids(open), 'star late soon new old');
  assert.equal(ids(done), 'just did');
});

test('late ones count for today', () => {
  assert.deepEqual(describeOpen(splitTasks(tasks).open, '2026-12-31'), { count: 5, now: 1 });
  assert.deepEqual(describeOpen([], '2026-12-31'), { count: 0, now: 0 });
});

test('to-dos of a deleted list are on the main one', () => {
  const lists = { b: { name: 'Shop', at: '2' }, a: { name: 'Work', at: '1' }, junk: { at: '0' } };
  assert.deepEqual(listNames(lists), [['main', 'To-do'], ['a', 'Work'], ['b', 'Shop']]);
  assert.deepEqual(listNames({ main: { name: 'Mine' } }), [['main', 'Mine']]);
  const all = { x: { title: 'X' }, y: { title: 'Y', list: 'b' }, z: { title: 'Z', list: 'gone' } };
  assert.deepEqual(Object.keys(tasksIn('main', all, lists)), ['x', 'z']);
  assert.deepEqual(Object.keys(tasksIn('b', all, lists)), ['y']);
});
