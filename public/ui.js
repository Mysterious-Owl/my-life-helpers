// What the screens share: building elements, messages, and how dates and amounts are written.

export const $ = (id) => document.getElementById(id);

// Built with textContent, so user-entered names never reach innerHTML.
export function el(tag, props = {}, ...children) {
  const node = Object.assign(document.createElement(tag), props);
  node.append(...children);
  return node;
}

// The drawings are the symbols at the top of index.html.
export const iconHtml = (name) => `<svg class="icon"><use href="#i-${name}"/></svg>`;

export function icon(name) {
  const holder = document.createElement('span');
  holder.innerHTML = iconHtml(name);
  return holder.firstChild;
}

const ESCAPES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#039;' };
export const escapeHtml = (text) => (text ? String(text).replace(/[&<>"']/g, (ch) => ESCAPES[ch]) : '');

let toastTimer = null;

export function showToast(message, onUndo) {
  const toast = $('toast');
  toast.replaceChildren(el('span', { textContent: message }));
  if (onUndo) {
    const undo = el('button', { type: 'button', className: 'text-btn', textContent: 'Undo' });
    undo.addEventListener('click', () => {
      toast.classList.add('hidden');
      onUndo();
    });
    toast.append(undo);
  }
  toast.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toast.classList.add('hidden'), 6000);
}

export const closeDialogs = () => document.querySelectorAll('dialog[open]').forEach((dialog) => dialog.close());

// --- Words, amounts and dates ---
// Formatters are made once: making one takes far longer than using it.

// "1 bill", "2 bills"
export const count = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;

const plain = new Intl.NumberFormat('en-IN', { maximumFractionDigits: 2 });
const rupees = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
export const formatNumber = (n) => plain.format(n);
export const formatINR = (amount) => rupees.format(amount);
// Without ".00", for titles and other tight places
export const shortINR = (amount) => formatINR(amount).replace(/\.00$/, '');

// Writes "YYYY-MM-DD" days. Read and written in UTC, so the time zone of the device cannot move the day.
export function dayFormat(options) {
  const format = new Intl.DateTimeFormat('en-GB', { ...options, timeZone: 'UTC' });
  return (key) => format.format(new Date(`${key}T00:00:00Z`)).replace(',', '');
}
export const shortDate = dayFormat({ day: 'numeric', month: 'short' }); // "2 Jan"
export const weekdayDate = dayFormat({ weekday: 'short', day: 'numeric', month: 'short' }); // "Sat 2 Jan"
