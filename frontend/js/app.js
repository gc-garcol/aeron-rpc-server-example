// Wiring only: MQTT.js connection + DOM rendering. All decisions live in auction-state.js.
import mqtt from 'https://unpkg.com/mqtt@5.17.0/dist/mqtt.esm.js';
import {
  createState, applySnapshot, applyEvent, suggestedBid, remainingMs, canBid,
  errorMessage, formatVnd, formatRemaining, loadOrCreateIdentity,
  priceChange, formatPct, lotTrades,
  DURATION_PRESETS, defaultNewLot, validateNewLot, createLotCommand, createReplyOutcome, isOwnLot,
} from './auction-state.js';

const EVENTS_TOPIC = 'auction/events';
const SVG_NS = 'http://www.w3.org/2000/svg';
const params = new URLSearchParams(window.location.search);
const brokerUrl = params.get('broker') ?? `ws://${window.location.hostname || 'localhost'}:8083/mqtt`;

const identity = loadOrCreateIdentity(window.localStorage, (q) => window.prompt(q), Math.random);
const commandTopic = `auction/cmd/${identity.bidderId}`;
const replyTopic = `auction/reply/${identity.bidderId}`;

let state = createState();
let requestSeq = 0;
let selectedId = null;
let lastFilledMin = null;
let filter = '';
// requestId of the CREATE_LOT waiting for an answer, null when none.
let pendingCreateId = null;
const rows = new Map();
// Price of each lot when the snapshot arrived: the left edge of the chart.
const baselines = new Map();

const $ = (id) => document.getElementById(id);
const digits = new Intl.NumberFormat('en-US');
const symbol = (lot) => `LOT${lot.lotId}`;

$('my-name').textContent = identity.name;
$('avatar').textContent = [...identity.name][0]?.toUpperCase() ?? '?';
$('change-name').addEventListener('click', () => {
  window.localStorage.removeItem('auction.identity');
  window.location.reload();
});

$('search').addEventListener('input', (event) => {
  filter = event.target.value.trim().toLowerCase();
  renderMarkets();
});

for (const chip of document.querySelectorAll('.chip')) {
  chip.addEventListener('click', () => {
    const lot = state.lots[selectedId];
    if (lot) {
      $('o-amount').value = String(suggestedBid(lot) + Number(chip.dataset.steps) * lot.minIncrement);
    }
  });
}

$('bid-form').addEventListener('submit', (event) => {
  event.preventDefault();
  if (selectedId !== null) {
    placeBid(selectedId, Number($('o-amount').value));
  }
});

// ---------- new lot dialog ----------

const newLotFields = { name: $('nl-name'), startingPrice: $('nl-start'), minIncrement: $('nl-step'),
  durationSeconds: $('nl-duration') };

for (const seconds of DURATION_PRESETS) {
  const option = document.createElement('option');
  option.value = String(seconds);
  option.textContent = seconds < 3600 ? `${seconds / 60} min` : `${seconds / 3600} h`;
  newLotFields.durationSeconds.append(option);
}

function fillNewLotForm(form) {
  for (const [field, input] of Object.entries(newLotFields)) {
    input.value = String(form[field]);
  }
}

function readNewLotForm() {
  // Empty or non-numeric inputs become NaN, which validateNewLot reports.
  const number = (input) => (input.value.trim() === '' ? NaN : Number(input.value));
  return {
    name: newLotFields.name.value,
    startingPrice: number(newLotFields.startingPrice),
    minIncrement: number(newLotFields.minIncrement),
    durationSeconds: number(newLotFields.durationSeconds),
  };
}

function showNewLotErrors(errors) {
  for (const [field, input] of Object.entries(newLotFields)) {
    input.closest('.field').classList.toggle('invalid', field in errors);
    document.querySelector(`.field-error[data-for="${field}"]`).textContent = errors[field] ?? '';
  }
}

function setCreatePending(requestId) {
  pendingCreateId = requestId;
  $('nl-submit').disabled = requestId !== null;
  $('nl-submit').textContent = requestId !== null ? 'Listing…' : 'List lot';
}

$('new-lot-open').addEventListener('click', () => {
  if (pendingCreateId === null && newLotFields.name.value === '') {
    fillNewLotForm(defaultNewLot());
  }
  showNewLotErrors({});
  $('nl-note').textContent = '';
  $('new-lot').showModal();
  newLotFields.name.focus();
});
$('new-lot-close').addEventListener('click', () => $('new-lot').close());

$('new-lot-form').addEventListener('submit', (event) => {
  event.preventDefault();
  if (pendingCreateId !== null) {
    return;
  }
  const form = readNewLotForm();
  const errors = validateNewLot(form);
  showNewLotErrors(errors);
  if (Object.keys(errors).length > 0) {
    return;
  }
  if (!client.connected) {
    showCreateFailure('SERVER_UNAVAILABLE');
    return;
  }
  $('nl-note').textContent = '';
  setCreatePending(send(createLotCommand(form, identity)));
});

function showCreateFailure(code) {
  const note = $('nl-note');
  note.textContent = errorMessage(code);
  note.className = 'note error';
}

const client = mqtt.connect(brokerUrl, {
  clientId: `fe-${identity.bidderId}-${Math.random().toString(36).slice(2, 8)}`,
  clean: true,
  reconnectPeriod: 1000,
  connectTimeout: 5000,
});

// Fires on the first connect and on every reconnect: resubscribe and reload the snapshot.
client.on('connect', () => {
  setConnection(true);
  client.subscribe([EVENTS_TOPIC, replyTopic], { qos: 1 }, (err) => {
    if (err) {
      toast('Could not subscribe to updates.', 'error');
      return;
    }
    send({ type: 'GET_SNAPSHOT' });
  });
});
client.on('offline', () => setConnection(false));
client.on('close', () => setConnection(false));
client.on('reconnect', () => setConnection(false, 'Reconnecting…'));

client.on('message', (topic, payload) => {
  let msg;
  try {
    msg = JSON.parse(payload.toString());
  } catch {
    return;
  }
  if (topic === EVENTS_TOPIC) {
    const known = msg.lotId in state.lots;
    state = applyEvent(state, msg, Date.now());
    if (msg.type === 'LOT_OPENED' && !known) {
      baselines.set(msg.lotId, { at: Date.now(), price: msg.currentPrice });
      if (selectedId === null) {
        selectedId = msg.lotId;
      }
    }
    render();
    if (msg.type === 'LOT_UPDATED' || (msg.type === 'LOT_OPENED' && !known)) {
      flash(msg.lotId);
    }
    return;
  }
  onReply(msg);
});

function onReply(msg) {
  const createOutcome = createReplyOutcome(msg, pendingCreateId);
  if (createOutcome === 'created') {
    setCreatePending(null);
    fillNewLotForm(defaultNewLot());
    $('new-lot').close();
    toast(`Lot listed: LOT${msg.lotId}`, 'ok');
    // LOT_OPENED may arrive before or after this reply; rendering skips the lot until it is in the state.
    selectedId = msg.lotId;
    lastFilledMin = null;
    render();
    return;
  }
  if (createOutcome === 'failed') {
    setCreatePending(null);
    showCreateFailure(msg.reason ?? msg.code);
    return;
  }
  switch (msg.type) {
    case 'SNAPSHOT':
      state = applySnapshot(state, msg, Date.now());
      baselines.clear();
      for (const lotId of state.order) {
        baselines.set(lotId, { at: Date.now(), price: state.lots[lotId].currentPrice });
      }
      if (!(selectedId in state.lots)) {
        selectedId = state.order.find((id) => state.lots[id].status === 'OPEN') ?? state.order[0] ?? null;
      }
      lastFilledMin = null;
      render(true);
      break;
    case 'BID_ACCEPTED':
      toast(`Bid placed: ${formatVnd(msg.amount)}`, 'ok');
      break;
    case 'BID_REJECTED':
      toast(errorMessage(msg.reason, msg), 'error');
      break;
    case 'ERROR':
      toast(errorMessage(msg.code, msg), 'error');
      break;
    default:
      break;
  }
}

/** Publishes a command and returns its requestId. */
function send(command) {
  const requestId = `${identity.bidderId}-${++requestSeq}`;
  client.publish(commandTopic, JSON.stringify({ ...command, requestId }), { qos: 1 });
  return requestId;
}

function placeBid(lotId, amount) {
  if (!Number.isSafeInteger(amount) || amount <= 0) {
    toast(errorMessage('INVALID_AMOUNT'), 'error');
    return;
  }
  if (!client.connected) {
    toast(errorMessage('SERVER_UNAVAILABLE'), 'error');
    return;
  }
  send({ type: 'PLACE_BID', lotId, amount, bidderName: identity.name });
}

function select(lotId) {
  if (selectedId === lotId) {
    return;
  }
  selectedId = lotId;
  lastFilledMin = null;
  render();
}

const isMine = (lot) => lot.bidCount > 0 && lot.leaderId === identity.bidderId;

// ---------- rendering ----------

function render(rebuild = false) {
  if (state.order.length === 0) {
    return;
  }
  renderMarkets(rebuild);
  renderTicker();
  renderOrder();
  renderChart();
  renderTrades();
  renderFeed();
  updateTimers();
}

function renderMarkets(rebuild = false) {
  const body = $('markets-body');
  if (rebuild || rows.size === 0) {
    body.replaceChildren();
    rows.clear();
  }
  for (const lotId of state.order) {
    if (!rows.has(lotId)) {
      const row = createMarketRow(lotId);
      rows.set(lotId, row);
      body.append(row.root);
    }
  }
  for (const lotId of state.order) {
    const lot = state.lots[lotId];
    const row = rows.get(lotId);
    const change = priceChange(lot);
    row.sym.firstChild.textContent = symbol(lot);
    row.name.textContent = lot.name;
    row.last.textContent = digits.format(lot.currentPrice);
    row.last.className = `num ${change.pct > 0 ? 'up' : ''}`;
    row.change.textContent = formatPct(change.pct);
    row.change.className = `num ${change.pct > 0 ? 'up' : ''}`;
    row.root.classList.toggle('selected', lotId === selectedId);
    row.root.classList.toggle('closed', lot.status !== 'OPEN');
    row.root.classList.toggle('mine', isMine(lot) && lot.status === 'OPEN');
    const visible = !filter || lot.name.toLowerCase().includes(filter) || symbol(lot).toLowerCase().includes(filter);
    row.root.hidden = !visible;
  }
}

function createMarketRow(lotId) {
  const root = document.createElement('tr');
  root.className = 'market-row';
  root.tabIndex = 0;
  const first = document.createElement('td');
  const sym = document.createElement('div');
  sym.className = 'sym';
  const quote = document.createElement('small');
  quote.textContent = ' /VND';
  sym.append(document.createTextNode(''), quote);
  const name = document.createElement('div');
  name.className = 'lot-name';
  const left = document.createElement('div');
  left.className = 'left';
  first.append(sym, name, left);
  const last = document.createElement('td');
  const change = document.createElement('td');
  root.append(first, last, change);
  root.addEventListener('click', () => select(lotId));
  root.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      select(lotId);
    }
  });
  return { root, sym, name, left, last, change };
}

function renderTicker() {
  const lot = state.lots[selectedId];
  if (!lot) {
    return;
  }
  const change = priceChange(lot);
  $('t-symbol').textContent = `${symbol(lot)}/VND`;
  $('t-name').textContent = lot.name;
  $('t-price').textContent = digits.format(lot.currentPrice);
  $('t-price').className = `big ${change.pct > 0 ? 'up' : ''}`;
  $('t-change').textContent = `${change.abs > 0 ? '+' : ''}${digits.format(change.abs)} ${formatPct(change.pct)}`;
  $('t-change').className = `sub ${change.pct > 0 ? 'up' : ''}`;
  $('t-start').textContent = formatVnd(lot.startingPrice);
  $('t-step').textContent = formatVnd(lot.minIncrement);
  $('t-bids').textContent = String(lot.bidCount);
  $('t-leader').textContent = lot.bidCount === 0 ? '—' : (isMine(lot) ? 'You' : lot.leaderName);
  $('t-leader').className = isMine(lot) ? 'up' : '';
  $('t-name').textContent = isOwnLot(lot, identity.bidderId) ? `${lot.name} · Your lot` : lot.name;
  $('t-status').textContent = lot.status === 'OPEN' ? 'OPEN' : 'CLOSED';
  $('t-status').className = `tag ${lot.status === 'OPEN' ? 'open' : 'closed'}`;
}

function renderOrder() {
  const lot = state.lots[selectedId];
  if (!lot) {
    return;
  }
  const minNext = suggestedBid(lot);
  $('o-min').textContent = formatVnd(minNext);
  $('o-step').textContent = formatVnd(lot.minIncrement);
  const input = $('o-amount');
  input.min = String(minNext);
  const fillKey = `${lot.lotId}:${minNext}`;
  if (lastFilledMin !== fillKey && document.activeElement !== input) {
    input.value = String(minNext);
    lastFilledMin = fillKey;
  }
  $('o-submit').textContent = `Bid on ${symbol(lot)}`;

  const note = $('o-note');
  note.className = 'note';
  if (lot.status === 'CLOSED') {
    note.textContent = lot.winnerName
      ? `Closed. Winner: ${lot.winnerName} at ${formatVnd(lot.winningAmount)}`
      : 'Closed with no winner.';
  } else if (isOwnLot(lot, identity.bidderId)) {
    note.textContent = 'Your lot. You cannot bid on it.';
    note.className = 'note mine';
  } else if (isMine(lot)) {
    note.textContent = 'You are the highest bidder.';
    note.className = 'note mine';
  } else {
    note.textContent = '';
  }
}

function renderTrades() {
  const trades = lotTrades(state, selectedId).slice(0, 30);
  const body = $('trades-body');
  body.replaceChildren(...trades.map((trade) => {
    const tr = document.createElement('tr');
    const time = document.createElement('td');
    time.textContent = new Date(trade.at).toLocaleTimeString('en-GB');
    const price = document.createElement('td');
    price.className = 'num up';
    price.textContent = digits.format(trade.amount);
    const who = document.createElement('td');
    who.className = 'num';
    const name = document.createElement('span');
    const mine = trade.bidderId === identity.bidderId;
    name.textContent = mine ? 'You' : trade.bidderName;
    name.className = mine ? 'you' : '';
    who.append(name);
    if (trade.extended) {
      const ext = document.createElement('span');
      ext.className = 'ext';
      ext.title = 'Anti-sniping: time extended';
      ext.textContent = '⏱';
      who.append(ext);
    }
    tr.append(time, price, who);
    return tr;
  }));
  $('trades-empty').hidden = trades.length > 0;
}

function renderFeed() {
  const items = state.feed.map((entry) => {
    const li = document.createElement('li');
    li.className = entry.kind;
    const time = document.createElement('time');
    time.textContent = new Date(entry.at).toLocaleTimeString('en-GB');
    const text = document.createElement('span');
    text.textContent = entry.text;
    li.append(time, text);
    return li;
  });
  $('feed').replaceChildren(...items);
}

// Step chart of accepted bids since the snapshot, extended to "now" at the current price.
function renderChart() {
  const svg = $('chart');
  const lot = state.lots[selectedId];
  if (!lot) {
    return;
  }
  const now = Date.now();
  const base = baselines.get(lot.lotId) ?? { at: now, price: lot.currentPrice };
  const trades = lotTrades(state, lot.lotId).filter((t) => t.at >= base.at).reverse();
  const points = [{ at: base.at, price: base.price }, ...trades.map((t) => ({ at: t.at, price: t.amount }))];

  const W = 800, H = 280, left = 12, right = 700, top = 20, bottom = 250;
  const t0 = base.at;
  const t1 = Math.max(now, t0 + 60_000);
  const prices = [...points.map((p) => p.price), lot.startingPrice, suggestedBid(lot)];
  let lo = Math.min(...prices);
  let hi = Math.max(...prices);
  const pad = Math.max((hi - lo) * 0.15, lot.minIncrement || 1);
  lo -= pad;
  hi += pad;
  const x = (t) => left + ((t - t0) / (t1 - t0)) * (right - left);
  const y = (p) => bottom - ((p - lo) / (hi - lo)) * (bottom - top);

  const parts = [];
  const lastY = y(lot.currentPrice);
  for (let i = 0; i <= 4; i++) {
    const p = lo + ((hi - lo) * i) / 4;
    const gy = y(p);
    parts.push(`<line class="grid" x1="${left}" x2="${right}" y1="${gy}" y2="${gy}"/>`);
    if (Math.abs(gy - lastY) > 16) {
      parts.push(`<text class="axis" x="${right + 8}" y="${gy + 4}">${digits.format(Math.round(p))}</text>`);
    }
  }
  parts.push(`<text class="axis" x="${left}" y="${H - 8}">${new Date(t0).toLocaleTimeString('en-GB')}</text>`);
  parts.push(`<text class="axis" x="${right}" y="${H - 8}" text-anchor="end">${new Date(t1).toLocaleTimeString('en-GB')}</text>`);

  let d = `M ${x(points[0].at)} ${y(points[0].price)}`;
  for (const p of points.slice(1)) {
    d += ` H ${x(p.at)} V ${y(p.price)}`;
  }
  d += ` H ${x(now)}`;
  const area = `${d} V ${bottom} H ${x(points[0].at)} Z`;
  parts.unshift(`<defs><linearGradient id="area" x1="0" y1="0" x2="0" y2="1">
    <stop offset="0" stop-color="#0ecb81" stop-opacity="0.28"/><stop offset="1" stop-color="#0ecb81" stop-opacity="0"/></linearGradient></defs>`);
  parts.push(`<path d="${area}" fill="url(#area)"/>`);
  parts.push(`<path class="line" d="${d}"/>`);
  for (const p of points.slice(1)) {
    parts.push(`<circle class="dot" cx="${x(p.at)}" cy="${y(p.price)}" r="3.5"/>`);
  }
  parts.push(`<line class="last" x1="${left}" x2="${right}" y1="${lastY}" y2="${lastY}"/>`);
  parts.push(`<rect class="tag-bg" x="${right + 2}" y="${lastY - 9}" width="${W - right - 4}" height="18" rx="2"/>`);
  parts.push(`<text class="tag-text" x="${right + 8}" y="${lastY + 4}">${digits.format(lot.currentPrice)}</text>`);
  svg.innerHTML = parts.join('');
}

function updateTimers() {
  const now = Date.now();
  for (const lotId of state.order) {
    const lot = state.lots[lotId];
    const left = remainingMs(lot, now, state.clockOffset);
    const open = canBid(lot, now, state.clockOffset);
    const biddable = open && !isOwnLot(lot, identity.bidderId);
    const row = rows.get(lotId);
    if (row) {
      row.left.textContent = lot.status === 'OPEN' ? `Ends in ${formatRemaining(left)}` : 'Closed';
      row.left.classList.toggle('urgent', open && left <= 10_000);
    }
    if (lotId === selectedId) {
      $('t-ends').textContent = lot.status === 'OPEN' ? formatRemaining(left) : '--:--';
      $('t-ends').classList.toggle('urgent', open && left <= 10_000);
      $('o-submit').disabled = !biddable;
      $('o-amount').disabled = !biddable;
      for (const chip of document.querySelectorAll('.chip')) {
        chip.disabled = !biddable;
      }
    }
  }
}

function flash(lotId) {
  const targets = [rows.get(lotId)?.root];
  if (lotId === selectedId) {
    targets.push($('t-price'));
  }
  for (const element of targets) {
    if (!element) {
      continue;
    }
    element.classList.remove('flash-up');
    void element.getBoundingClientRect();
    element.classList.add('flash-up');
  }
}

function setConnection(online, text) {
  const badge = $('connection');
  badge.querySelector('.conn-text').textContent = online ? 'Connected' : (text ?? 'Disconnected');
  badge.className = `conn ${online ? 'online' : 'offline'}`;
}

function toast(text, kind) {
  const element = document.createElement('div');
  element.className = `toast ${kind}`;
  element.textContent = text;
  $('toasts').append(element);
  setTimeout(() => element.remove(), 4000);
}

let ticks = 0;
setInterval(() => {
  updateTimers();
  if (++ticks % 4 === 0) {
    renderChart();
  }
}, 250);
