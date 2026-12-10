// Pure FE logic: no DOM, no MQTT. Every function returns new state and never mutates its input,
// so it is tested with `node --test` and app.js only does wiring and rendering.

export const FEED_LIMIT = 50;
const IDENTITY_KEY = 'auction.identity';
const vnd = new Intl.NumberFormat('en-US');

export function createState() {
  return { lots: {}, order: [], feed: [], clockOffset: 0 };
}

/** Replaces all lots from a SNAPSHOT reply; clockOffset = serverTime - local time. */
export function applySnapshot(state, msg, nowMs) {
  const lots = {};
  for (const lot of msg.lots) {
    lots[lot.lotId] = { ...lot };
  }
  return {
    ...state,
    lots,
    order: msg.lots.map((lot) => lot.lotId),
    clockOffset: msg.serverTime - nowMs,
  };
}

/** Applies a broadcast event; events for lots not in the state are ignored until the next snapshot. */
export function applyEvent(state, msg, nowMs) {
  const lot = state.lots[msg.lotId];
  if (!lot) {
    return state;
  }
  if (msg.type === 'LOT_UPDATED') {
    const next = {
      ...lot,
      currentPrice: msg.currentPrice,
      minNextBid: msg.minNextBid,
      leaderId: msg.leaderId,
      leaderName: msg.leaderName,
      endsAt: msg.endsAt,
      bidCount: msg.bidCount,
    };
    const extended = msg.extended ? ' (time extended)' : '';
    return withLot(state, next, {
      at: nowMs, lotId: lot.lotId, kind: 'bid',
      amount: msg.currentPrice, bidderId: msg.leaderId, bidderName: msg.leaderName, extended: Boolean(msg.extended),
      text: `${msg.leaderName} bid ${formatVnd(msg.currentPrice)} on "${lot.name}"${extended}`,
    });
  }
  if (msg.type === 'LOT_CLOSED') {
    const next = {
      ...lot,
      status: 'CLOSED',
      winnerId: msg.winnerId ?? '',
      winnerName: msg.winnerName ?? '',
      winningAmount: msg.amount ?? 0,
    };
    const text = msg.winnerId
      ? `"${lot.name}" closed: ${msg.winnerName} won at ${formatVnd(msg.amount)}`
      : `"${lot.name}" closed with no winner`;
    return withLot(state, next, { at: nowMs, lotId: lot.lotId, kind: 'closed', text });
  }
  return state;
}

function withLot(state, lot, feedEntry) {
  return {
    ...state,
    lots: { ...state.lots, [lot.lotId]: lot },
    feed: [feedEntry, ...state.feed].slice(0, FEED_LIMIT),
  };
}

/** Bids on one lot seen since the page loaded, newest first. */
export function lotTrades(state, lotId) {
  return state.feed.filter((entry) => entry.kind === 'bid' && entry.lotId === lotId);
}

/** Change of the current price against the starting price. */
export function priceChange(lot) {
  if (lot.bidCount === 0 || !lot.startingPrice) {
    return { abs: 0, pct: 0 };
  }
  const abs = lot.currentPrice - lot.startingPrice;
  return { abs, pct: (abs / lot.startingPrice) * 100 };
}

export function formatPct(pct) {
  const fixed = Math.abs(pct).toFixed(2);
  if (Number(fixed) === 0) {
    return '0.00%';
  }
  return `${pct > 0 ? '+' : '-'}${fixed}%`;
}

export function suggestedBid(lot) {
  return lot.minNextBid;
}

export function remainingMs(lot, nowMs, clockOffset) {
  return Math.max(0, lot.endsAt - (nowMs + clockOffset));
}

export function canBid(lot, nowMs, clockOffset) {
  return lot.status === 'OPEN' && remainingMs(lot, nowMs, clockOffset) > 0;
}

export function formatVnd(amount) {
  return `${vnd.format(amount)} ₫`;
}

export function formatRemaining(ms) {
  const total = Math.ceil(ms / 1000);
  const minutes = Math.floor(total / 60);
  const seconds = total % 60;
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
}

/** User-facing message for a BID_REJECTED reason or an ERROR code. */
export function errorMessage(code, extra = {}) {
  switch (code) {
    case 'BID_TOO_LOW':
      return `Bid too low. The minimum bid is now ${formatVnd(extra.minNextBid ?? 0)}.`;
    case 'UNKNOWN_LOT':
      return 'This lot does not exist.';
    case 'LOT_CLOSED':
      return 'This lot has already closed.';
    case 'ALREADY_LEADING':
      return 'You are already the highest bidder.';
    case 'INVALID_AMOUNT':
      return 'Invalid amount.';
    case 'INVALID_REQUEST':
      return 'Invalid request.';
    case 'TIMEOUT':
      return 'The server did not answer in time, please try again.';
    case 'SERVER_UNAVAILABLE':
      return 'The auction server is temporarily unavailable.';
    case 'SERVER_BUSY':
      return 'The system is busy, please try again in a moment.';
    default:
      return 'Something went wrong, please try again.';
  }
}

/**
 * Returns {bidderId, name} from storage, or asks for a name (re-asking on blank) and stores a new one.
 * A cancelled prompt (null) falls back to a generated guest name.
 */
export function loadOrCreateIdentity(storage, promptFn, randomFn) {
  const stored = storage.getItem(IDENTITY_KEY);
  if (stored) {
    try {
      const identity = JSON.parse(stored);
      if (identity?.bidderId && identity?.name) {
        return identity;
      }
    } catch {
      // corrupted entry: create a new identity below
    }
  }
  const suffix = Math.floor(randomFn() * 1e9).toString(36);
  let name = null;
  for (let attempt = 0; attempt < 5 && !name; attempt++) {
    const answer = promptFn('Your display name (up to 32 characters):');
    if (answer === null || answer === undefined) {
      break;
    }
    const trimmed = [...String(answer).trim()].slice(0, 32).join('');
    name = trimmed || null;
  }
  const identity = { bidderId: `b-${suffix}`, name: name ?? `Guest-${suffix.slice(0, 4)}` };
  storage.setItem(IDENTITY_KEY, JSON.stringify(identity));
  return identity;
}
