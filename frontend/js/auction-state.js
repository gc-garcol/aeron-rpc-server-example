// Pure FE logic: no DOM, no MQTT. Every function returns new state and never mutates its input,
// so it is tested with `node --test` and app.js only does wiring and rendering.

export const FEED_LIMIT = 50;

/** Copy of auction-protocol LotLimits: the gateway and server enforce the same rules. */
export const LOT_LIMITS = Object.freeze({
  maxNameCodePoints: 64,
  maxPrice: 1_000_000_000_000_000,
  minDurationSeconds: 10,
  maxDurationSeconds: 86_400,
});
export const DURATION_PRESETS = Object.freeze([60, 300, 600, 1800, 3600]);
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

/**
 * Applies a broadcast event. LOT_OPENED adds a lot unless it is already known (e.g. from the snapshot);
 * other events for lots not in the state are ignored until the next snapshot.
 */
export function applyEvent(state, msg, nowMs) {
  if (msg.type === 'LOT_OPENED') {
    return applyLotOpened(state, msg, nowMs);
  }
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

function applyLotOpened(state, msg, nowMs) {
  if (state.lots[msg.lotId]) {
    return state;
  }
  const { type, ...lot } = msg;
  return {
    ...withLot(state, lot, {
      at: nowMs, lotId: lot.lotId, kind: 'opened',
      text: `${lot.sellerName} listed "${lot.name}" at ${formatVnd(lot.startingPrice)}`,
    }),
    order: [...state.order, lot.lotId],
  };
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

/** True when the lot was listed by this bidder; lots from configuration have no seller. */
export function isOwnLot(lot, bidderId) {
  return Boolean(lot.sellerId) && lot.sellerId === bidderId;
}

export function defaultNewLot() {
  return { name: '', startingPrice: 1000000, minIncrement: 50000, durationSeconds: 300 };
}

/** Same rules as the gateway (LotLimits). Returns {} when valid, else {field: message}. */
export function validateNewLot(form) {
  const errors = {};
  const name = String(form.name ?? '').trim();
  const nameLength = [...name].length;
  if (nameLength < 1 || nameLength > LOT_LIMITS.maxNameCodePoints) {
    errors.name = `Name must have 1 to ${LOT_LIMITS.maxNameCodePoints} characters.`;
  }
  for (const field of ['startingPrice', 'minIncrement']) {
    const value = form[field];
    if (!Number.isInteger(value) || value < 1 || value > LOT_LIMITS.maxPrice) {
      errors[field] = `Enter a whole amount from 1 to ${formatVnd(LOT_LIMITS.maxPrice)}.`;
    }
  }
  const duration = form.durationSeconds;
  if (!Number.isInteger(duration) || duration < LOT_LIMITS.minDurationSeconds ||
      duration > LOT_LIMITS.maxDurationSeconds) {
    errors.durationSeconds = 'Duration must be between 10 seconds and 24 hours.';
  }
  return errors;
}

/** CREATE_LOT payload without requestId (send() adds it). */
export function createLotCommand(form, identity) {
  return {
    type: 'CREATE_LOT',
    name: String(form.name).trim(),
    startingPrice: form.startingPrice,
    minIncrement: form.minIncrement,
    durationSeconds: form.durationSeconds,
    sellerName: identity.name,
  };
}

/** 'created' / 'failed' for replies to the pending CREATE_LOT, null for anything else. */
export function createReplyOutcome(msg, pendingRequestId) {
  if (!pendingRequestId || msg.requestId !== pendingRequestId) {
    return null;
  }
  if (msg.type === 'LOT_CREATED') {
    return 'created';
  }
  if (msg.type === 'LOT_REJECTED' || msg.type === 'ERROR') {
    return 'failed';
  }
  return null;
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
    case 'OWN_LOT':
      return 'You cannot bid on a lot you listed.';
    case 'INVALID_LOT':
      return 'The lot details are not valid.';
    case 'TOO_MANY_LOTS':
      return 'Too many lots are open right now. Try again when one closes.';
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
