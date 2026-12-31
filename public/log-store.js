// On-device copy of the logs and the to-dos, in localStorage. The to-dos use "{uid}:tasks" and
// "{uid}:taskLists" as the uid, which keeps their queues apart (see todo.js).
//   logs:{uid}:cache:{name}  last data seen from the server ("series" or "YYYY-MM")
//   logs:{uid}:queue:{path}  a write the server has not confirmed yet (null = delete)
// One key per queued write, so two open tabs cannot overwrite each other's queue.

const cacheKey = (uid, name) => `logs:${uid}:cache:${name}`;
const queuePrefix = (uid) => `logs:${uid}:queue:`;
const keysStartingWith = (prefix) => Object.keys(localStorage).filter((key) => key.startsWith(prefix));

export function readCache(uid, name) {
  return JSON.parse(localStorage.getItem(cacheKey(uid, name)));
}

export function writeCache(uid, name, data) {
  try {
    localStorage.setItem(cacheKey(uid, name), JSON.stringify(data));
  } catch (error) {
    console.warn('Could not cache logs on this device', error);
  }
}

export function clearCache(uid) {
  keysStartingWith(cacheKey(uid, '')).forEach((key) => localStorage.removeItem(key));
}

// Throws if the device is out of storage, so the caller can tell the user.
export function enqueue(uid, path, value) {
  localStorage.setItem(queuePrefix(uid) + path, JSON.stringify(value));
}

// Only drops the write that was confirmed, not a newer one to the same path.
export function dequeue(uid, path, value) {
  const key = queuePrefix(uid) + path;
  if (localStorage.getItem(key) === JSON.stringify(value)) localStorage.removeItem(key);
}

export function queuedWrites(uid) {
  const prefix = queuePrefix(uid);
  return keysStartingWith(prefix).map((key) => [key.slice(prefix.length), JSON.parse(localStorage.getItem(key))]);
}
