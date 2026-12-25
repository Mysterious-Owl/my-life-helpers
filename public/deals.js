// Deals with people: what each person owes, and part payments.
// The amount of an open deal is always what is still left. A part payment is a settled
// deal of its own, with `partOf` pointing at the open one, so the original amount can be
// worked out and every version of the app adds up the same totals.

// Money is added in paise, so 0.1 + 0.2 stays 0.3.
export const paise = (amount) => Math.round((Number(amount) || 0) * 100);
export const addMoney = (...amounts) => amounts.reduce((sum, amount) => sum + paise(amount), 0) / 100;

const signed = (deal) => (deal.type === 'given' ? deal.amount : -deal.amount);
export const netOf = (deals) => addMoney(...deals.map(signed));

const byDate = ([aId, a], [bId, b]) =>
  (a.dateAdded || '').localeCompare(b.dateAdded || '') || aId.localeCompare(bId);

// One group for each person with open deals: [{ personId, net, open: [[id, deal]] }],
// the largest amount first, the newest deal first inside it.
export function groupDeals(deals) {
  const groups = {};
  for (const [id, deal] of Object.entries(deals)) {
    if (!deal.isPaid) (groups[deal.personId] ||= []).push([id, deal]);
  }
  return Object.entries(groups)
    .map(([personId, open]) => ({ personId, open: open.sort(byDate).reverse(), net: netOf(open.map(([, deal]) => deal)) }))
    .sort((a, b) => Math.abs(b.net) - Math.abs(a.net));
}

// The amount before any part of it was paid back.
export function originalAmount(deals, id) {
  const parts = Object.values(deals).filter((deal) => deal.partOf === id && deal.isPaid);
  return addMoney(deals[id].amount, ...parts.map((deal) => deal.amount));
}

// Shares a payment over a person's open deals, the oldest first.
// Returns the ids to settle and the deal that is paid only in part, or null if the
// amount is not between 0 and the net amount.
export function splitPayment(open, amount) {
  const net = netOf(open.map(([, deal]) => deal));
  let rest = paise(amount);
  if (rest <= 0 || rest > Math.abs(paise(net))) return null;
  if (rest === Math.abs(paise(net))) return { settled: open.map(([id]) => id), part: null };

  const type = net > 0 ? 'given' : 'taken';
  const settled = [];
  for (const [id, deal] of open.filter(([, deal]) => deal.type === type).sort(byDate)) {
    const owed = paise(deal.amount);
    if (rest < owed) return { settled, part: rest > 0 ? { id, paid: rest / 100, left: (owed - rest) / 100 } : null };
    settled.push(id);
    rest -= owed;
  }
  return { settled, part: null };
}
