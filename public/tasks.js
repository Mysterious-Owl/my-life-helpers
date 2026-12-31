// To-do rules, mirrored in the Android widget (TodoRows.kt). Keep the two in step.
// A task: { title, notes, date, star, done, doneAt, at }. `date` is "YYYY-MM-DD", the rest is optional too.

const text = (value) => value || '';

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
