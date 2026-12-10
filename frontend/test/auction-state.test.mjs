import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  createState, applySnapshot, applyEvent, suggestedBid, remainingMs, canBid,
  errorMessage, formatVnd, loadOrCreateIdentity, FEED_LIMIT,
  priceChange, formatPct, lotTrades,
} from '../js/auction-state.js';

const lot = (over = {}) => ({
  lotId: 1, name: 'Antique watch', startingPrice: 1000000, currentPrice: 1000000, minIncrement: 50000,
  minNextBid: 1000000, leaderId: '', leaderName: '', endsAt: 300000, status: 'OPEN', bidCount: 0, ...over,
});

const snapshot = () => ({
  type: 'SNAPSHOT', requestId: 'r1', serverTime: 10000,
  lots: [lot(), lot({ lotId: 2, name: 'Oil painting' }), lot({ lotId: 3, name: 'Signed guitar' })],
});

const updated = (over = {}) => ({
  type: 'LOT_UPDATED', lotId: 1, currentPrice: 1050000, minNextBid: 1100000, leaderId: 'bid-B',
  leaderName: 'Ben', endsAt: 305000, bidCount: 2, extended: true, ...over,
});

test('applySnapshot replaces lots and computes clock offset', () => {
  const state = applySnapshot(createState(), snapshot(), 9000);

  assert.deepEqual(state.order, [1, 2, 3]);
  assert.equal(state.lots[2].name, 'Oil painting');
  assert.equal(state.clockOffset, 1000);
});

test('suggestedBid uses minNextBid', () => {
  assert.equal(suggestedBid(lot()), 1000000);
  assert.equal(suggestedBid(lot({ currentPrice: 1050000, minNextBid: 1100000, bidCount: 1 })), 1100000);
});

test('remainingMs applies offset and clamps at zero', () => {
  assert.equal(remainingMs(lot({ endsAt: 10000 }), 4000, 1000), 5000);
  assert.equal(remainingMs(lot({ endsAt: 10000 }), 20000, 0), 0);
});

test('applyEvent LOT_UPDATED updates lot and prepends feed', () => {
  const before = applySnapshot(createState(), snapshot(), 10000);

  const after = applyEvent(before, updated(), 10000);

  assert.equal(after.lots[1].currentPrice, 1050000);
  assert.equal(after.lots[1].minNextBid, 1100000);
  assert.equal(after.lots[1].leaderName, 'Ben');
  assert.equal(after.lots[1].endsAt, 305000);
  assert.deepEqual(after.lots[2], before.lots[2]);
  assert.equal(after.feed.length, 1);
  assert.equal(after.feed[0].text, 'Ben bid 1,050,000 ₫ on "Antique watch" (time extended)');
  assert.equal(before.lots[1].currentPrice, 1000000, 'previous state must not be mutated');
});

test('feed is capped at 50 entries', () => {
  let state = applySnapshot(createState(), snapshot(), 10000);
  for (let i = 0; i < FEED_LIMIT; i++) {
    state = applyEvent(state, updated({ currentPrice: 1000000 + i }), 10000);
  }
  assert.equal(state.feed.length, 50);

  state = applyEvent(state, updated({ currentPrice: 9999999 }), 10000);

  assert.equal(state.feed.length, 50);
  assert.match(state.feed[0].text, /9,999,999/);
  assert.doesNotMatch(state.feed[49].text, /1,000,000 ₫/, 'oldest entry dropped');
});

test('errorMessage maps every code', () => {
  const codes = ['BID_TOO_LOW', 'UNKNOWN_LOT', 'LOT_CLOSED', 'ALREADY_LEADING', 'INVALID_AMOUNT',
    'INVALID_REQUEST', 'TIMEOUT', 'SERVER_UNAVAILABLE', 'SERVER_BUSY'];
  const messages = codes.map((code) => errorMessage(code, { minNextBid: 1050000 }));

  assert.equal(new Set(messages).size, codes.length, 'each code has its own message');
  assert.equal(errorMessage('BID_TOO_LOW', { minNextBid: 1050000 }), 'Bid too low. The minimum bid is now 1,050,000 ₫.');
  assert.equal(errorMessage('ALREADY_LEADING'), 'You are already the highest bidder.');
  assert.equal(errorMessage('SOMETHING_NEW'), 'Something went wrong, please try again.');
});

test('applyEvent LOT_CLOSED closes lot and disables bidding', () => {
  const before = applySnapshot(createState(), snapshot(), 10000);

  const withWinner = applyEvent(before,
    { type: 'LOT_CLOSED', lotId: 1, winnerId: 'bid-B', winnerName: 'Ben', amount: 1050000 }, 10000);
  assert.equal(withWinner.lots[1].status, 'CLOSED');
  assert.equal(withWinner.lots[1].winnerName, 'Ben');
  assert.equal(canBid(withWinner.lots[1], 10000, 0), false);
  assert.equal(withWinner.feed[0].text, '"Antique watch" closed: Ben won at 1,050,000 ₫');

  const noWinner = applyEvent(before, { type: 'LOT_CLOSED', lotId: 2 }, 10000);
  assert.equal(noWinner.lots[2].status, 'CLOSED');
  assert.equal(noWinner.feed[0].text, '"Oil painting" closed with no winner');
  assert.equal(canBid(before.lots[2], 10000, 0), true);
});

test('creates and stores identity on first visit', () => {
  const storage = memoryStorage();
  let prompts = 0;

  const identity = loadOrCreateIdentity(storage, () => { prompts++; return '  An  '; }, () => 0.123456789);

  assert.equal(prompts, 1);
  assert.equal(identity.name, 'An');
  assert.match(identity.bidderId, /^[A-Za-z0-9_-]{1,64}$/);
  assert.deepEqual(JSON.parse(storage.getItem('auction.identity')), identity);
});

test('reuses stored identity', () => {
  const storage = memoryStorage();
  storage.setItem('auction.identity', JSON.stringify({ bidderId: 'b-abc', name: 'Cara' }));

  const identity = loadOrCreateIdentity(storage, () => { throw new Error('must not prompt'); }, Math.random);

  assert.deepEqual(identity, { bidderId: 'b-abc', name: 'Cara' });
});

test('falls back to a guest name when the prompt is cancelled', () => {
  const identity = loadOrCreateIdentity(memoryStorage(), () => null, () => 0.5);

  assert.match(identity.name, /^Guest-/);
});

test('re-prompts on blank name', () => {
  const answers = ['  ', 'An'];

  const identity = loadOrCreateIdentity(memoryStorage(), () => answers.shift(), () => 0.5);

  assert.equal(identity.name, 'An');
  assert.equal(answers.length, 0);
});

test('ignores events for unknown lots', () => {
  const before = applySnapshot(createState(), snapshot(), 10000);

  const after = applyEvent(before, updated({ lotId: 99 }), 10000);

  assert.equal(after, before);
});

test('formatVnd uses English digit grouping', () => {
  assert.equal(formatVnd(1050000), '1,050,000 ₫');
});

function memoryStorage() {
  const data = new Map();
  return { getItem: (k) => (data.has(k) ? data.get(k) : null), setItem: (k, v) => data.set(k, String(v)) };
}

test('priceChange compares current price with starting price', () => {
  assert.deepEqual(priceChange(lot()), { abs: 0, pct: 0 });
  assert.deepEqual(priceChange(lot({ currentPrice: 1050000, bidCount: 1 })), { abs: 50000, pct: 5 });
});

test('formatPct always shows a sign and two decimals', () => {
  assert.equal(formatPct(5), '+5.00%');
  assert.equal(formatPct(0), '0.00%');
  assert.equal(formatPct(12.345), '+12.35%');
});

test('bid feed entries carry amount and bidder for the trade list', () => {
  const state = applyEvent(applySnapshot(createState(), snapshot(), 10000), updated(), 12000);

  assert.equal(state.feed[0].amount, 1050000);
  assert.equal(state.feed[0].bidderId, 'bid-B');
  assert.equal(state.feed[0].bidderName, 'Ben');
  assert.equal(state.feed[0].extended, true);
});

test('lotTrades returns only bids on that lot, newest first', () => {
  let state = applySnapshot(createState(), snapshot(), 10000);
  state = applyEvent(state, updated({ currentPrice: 1050000 }), 11000);
  state = applyEvent(state, updated({ lotId: 2, currentPrice: 600000 }), 12000);
  state = applyEvent(state, updated({ currentPrice: 1100000 }), 13000);
  state = applyEvent(state, { type: 'LOT_CLOSED', lotId: 1, winnerId: 'bid-B', winnerName: 'Ben', amount: 1100000 }, 14000);

  assert.deepEqual(lotTrades(state, 1).map((t) => t.amount), [1100000, 1050000]);
  assert.deepEqual(lotTrades(state, 2).map((t) => t.amount), [600000]);
  assert.deepEqual(lotTrades(state, 3), []);
});
