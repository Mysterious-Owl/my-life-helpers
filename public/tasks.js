// To-do rules, mirrored in the Android widget (WidgetRows.kt). Keep the two in step.
// A task: { title, notes, date, star, done, doneAt, at, list }. `date` is "YYYY-MM-DD", the rest is optional too.

const text = (value) => value || '';

// The list that is always there. Tasks without a list are on it, and so are those of a deleted list.
export const MAIN = 'main';

// [id, name] of every list: the main one, then the others as they were made. lists: { id: { name, at } }
export function listNames(lists) {
  const others = Object.entries(lists).filter(([id, list]) => id !== MAIN && list?.name)
    .sort(([, a], [, b]) => text(a.at).localeCompare(text(b.at)));
  return [[MAIN, lists[MAIN]?.name || 'To-do'], ...others.map(([id, { name }]) => [id, name])];
}

export const listOf = (task, lists) => (lists[task.list]?.name ? task.list : MAIN);

export const tasksIn = (list, tasks, lists) =>
  Object.fromEntries(Object.entries(tasks).filter(([, task]) => task && listOf(task, lists) === list));

// Starred first, then by date with undated ones after, then the newest.
function compare([, a], [, b]) {
  return Boolean(b.star) - Boolean(a.star)
    || (a.date || '9999').localeCompare(b.date || '9999')
    || text(b.at).localeCompare(text(a.at));
}

export function splitTasks(tasks) {
  // One without a title is what is left if a task was deleted while another device changed it.
  const all = Object.entries(tasks).filter(([, task]) => task?.title);
  return {
    open: all.filter(([, task]) => !task.done).sort(compare),
    done: all.filter(([, task]) => task.done).sort(([, a], [, b]) => text(b.doneAt).localeCompare(text(a.doneAt))),
  };
}

// "2 for today" counts late ones too.
export function describeOpen(open, today) {
  const now = open.filter(([, task]) => task.date && task.date <= today).length;
  return { count: open.length, now };
}
