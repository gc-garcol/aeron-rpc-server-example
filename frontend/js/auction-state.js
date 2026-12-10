// Pure FE logic: no DOM, no MQTT. Every function returns new state and never mutates its input,
// so it is tested with `node --test` and app.js only does wiring and rendering.

export const FEED_LIMIT = 50;
const IDENTITY_KEY = 'auction.identity';
const vnd = new Intl.NumberFormat('vi-VN');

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
    const extended = msg.extended ? ' (gia hạn thêm thời gian)' : '';
    return withLot(state, next, {
      at: nowMs, lotId: lot.lotId, kind: 'bid',
      text: `${msg.leaderName} đặt ${formatVnd(msg.currentPrice)} cho "${lot.name}"${extended}`,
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
      ? `"${lot.name}" đã kết thúc: ${msg.winnerName} thắng với ${formatVnd(msg.amount)}`
      : `"${lot.name}" đã kết thúc: Không có người thắng`;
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

/** Vietnamese message for a BID_REJECTED reason or an ERROR code. */
export function errorMessageVi(code, extra = {}) {
  switch (code) {
    case 'BID_TOO_LOW':
      return `Giá quá thấp. Mức tối thiểu hiện tại là ${formatVnd(extra.minNextBid ?? 0)}.`;
    case 'UNKNOWN_LOT':
      return 'Không tìm thấy món hàng này.';
    case 'LOT_CLOSED':
      return 'Phiên đấu giá của món này đã kết thúc.';
    case 'ALREADY_LEADING':
      return 'Bạn đang dẫn đầu rồi, chờ người khác trả giá nhé.';
    case 'INVALID_AMOUNT':
      return 'Số tiền không hợp lệ.';
    case 'INVALID_REQUEST':
      return 'Yêu cầu không hợp lệ.';
    case 'TIMEOUT':
      return 'Máy chủ không phản hồi kịp, vui lòng thử lại.';
    case 'SERVER_UNAVAILABLE':
      return 'Máy chủ đấu giá đang tạm thời không kết nối được.';
    case 'SERVER_BUSY':
      return 'Hệ thống đang quá tải, vui lòng thử lại sau giây lát.';
    default:
      return 'Có lỗi xảy ra, vui lòng thử lại.';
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
    const answer = promptFn('Tên hiển thị của bạn (tối đa 32 ký tự):');
    if (answer === null || answer === undefined) {
      break;
    }
    const trimmed = [...String(answer).trim()].slice(0, 32).join('');
    name = trimmed || null;
  }
  const identity = { bidderId: `b-${suffix}`, name: name ?? `Khách-${suffix.slice(0, 4)}` };
  storage.setItem(IDENTITY_KEY, JSON.stringify(identity));
  return identity;
}
