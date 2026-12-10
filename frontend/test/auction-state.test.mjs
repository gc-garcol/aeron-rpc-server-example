import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  createState, applySnapshot, applyEvent, suggestedBid, remainingMs, canBid,
  errorMessageVi, formatVnd, loadOrCreateIdentity, FEED_LIMIT,
} from '../js/auction-state.js';

const lot = (over = {}) => ({
  lotId: 1, name: 'Đồng hồ cổ', startingPrice: 1000000, currentPrice: 1000000, minIncrement: 50000,
  minNextBid: 1000000, leaderId: '', leaderName: '', endsAt: 300000, status: 'OPEN', bidCount: 0, ...over,
});

const snapshot = () => ({
  type: 'SNAPSHOT', requestId: 'r1', serverTime: 10000,
  lots: [lot(), lot({ lotId: 2, name: 'Tranh' }), lot({ lotId: 3, name: 'Đàn' })],
});

const updated = (over = {}) => ({
  type: 'LOT_UPDATED', lotId: 1, currentPrice: 1050000, minNextBid: 1100000, leaderId: 'bid-B',
  leaderName: 'Bình', endsAt: 305000, bidCount: 2, extended: true, ...over,
});

test('applySnapshot replaces lots and computes clock offset', () => {
  const state = applySnapshot(createState(), snapshot(), 9000);

  assert.deepEqual(state.order, [1, 2, 3]);
  assert.equal(state.lots[2].name, 'Tranh');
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
  assert.equal(after.lots[1].leaderName, 'Bình');
  assert.equal(after.lots[1].endsAt, 305000);
  assert.deepEqual(after.lots[2], before.lots[2]);
  assert.equal(after.feed.length, 1);
  assert.match(after.feed[0].text, /Bình/);
  assert.match(after.feed[0].text, /1\.050\.000/);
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
  assert.match(state.feed[0].text, /9\.999\.999/);
  assert.doesNotMatch(state.feed[49].text, /1\.000\.000 ₫/, 'oldest entry dropped');
});

test('errorMessageVi maps every code', () => {
  const codes = ['BID_TOO_LOW', 'UNKNOWN_LOT', 'LOT_CLOSED', 'ALREADY_LEADING', 'INVALID_AMOUNT',
    'INVALID_REQUEST', 'TIMEOUT', 'SERVER_UNAVAILABLE', 'SERVER_BUSY'];
  const messages = codes.map((code) => errorMessageVi(code, { minNextBid: 1050000 }));

  assert.equal(new Set(messages).size, codes.length, 'each code has its own message');
  assert.match(errorMessageVi('BID_TOO_LOW', { minNextBid: 1050000 }), /1\.050\.000 ₫/);
  assert.equal(errorMessageVi('SOMETHING_NEW'), 'Có lỗi xảy ra, vui lòng thử lại.');
});

test('applyEvent LOT_CLOSED closes lot and disables bidding', () => {
  const before = applySnapshot(createState(), snapshot(), 10000);

  const withWinner = applyEvent(before,
    { type: 'LOT_CLOSED', lotId: 1, winnerId: 'bid-B', winnerName: 'Bình', amount: 1050000 }, 10000);
  assert.equal(withWinner.lots[1].status, 'CLOSED');
  assert.equal(withWinner.lots[1].winnerName, 'Bình');
  assert.equal(canBid(withWinner.lots[1], 10000, 0), false);
  assert.match(withWinner.feed[0].text, /Bình/);

  const noWinner = applyEvent(before, { type: 'LOT_CLOSED', lotId: 2 }, 10000);
  assert.equal(noWinner.lots[2].status, 'CLOSED');
  assert.match(noWinner.feed[0].text, /Không có người thắng/);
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
  storage.setItem('auction.identity', JSON.stringify({ bidderId: 'b-abc', name: 'Cúc' }));

  const identity = loadOrCreateIdentity(storage, () => { throw new Error('must not prompt'); }, Math.random);

  assert.deepEqual(identity, { bidderId: 'b-abc', name: 'Cúc' });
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

test('formatVnd uses Vietnamese grouping', () => {
  assert.equal(formatVnd(1050000), '1.050.000 ₫');
});

function memoryStorage() {
  const data = new Map();
  return { getItem: (k) => (data.has(k) ? data.get(k) : null), setItem: (k, v) => data.set(k, String(v)) };
}
