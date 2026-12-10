// Wiring only: MQTT.js connection + DOM rendering. All decisions live in auction-state.js.
import mqtt from 'https://unpkg.com/mqtt@5.17.0/dist/mqtt.esm.js';
import {
  createState, applySnapshot, applyEvent, suggestedBid, remainingMs, canBid,
  errorMessageVi, formatVnd, formatRemaining, loadOrCreateIdentity,
} from './auction-state.js';

const EVENTS_TOPIC = 'auction/events';
const params = new URLSearchParams(window.location.search);
const brokerUrl = params.get('broker') ?? `ws://${window.location.hostname || 'localhost'}:8083/mqtt`;

const identity = loadOrCreateIdentity(window.localStorage, (q) => window.prompt(q), Math.random);
const commandTopic = `auction/cmd/${identity.bidderId}`;
const replyTopic = `auction/reply/${identity.bidderId}`;

let state = createState();
let requestSeq = 0;
const cards = new Map();

const $ = (id) => document.getElementById(id);
$('my-name').textContent = identity.name;
$('change-name').addEventListener('click', () => {
  window.localStorage.removeItem('auction.identity');
  window.location.reload();
});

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
      toast('Không đăng ký nhận cập nhật được.', 'error');
      return;
    }
    send({ type: 'GET_SNAPSHOT' });
  });
});
client.on('offline', () => setConnection(false));
client.on('close', () => setConnection(false));
client.on('reconnect', () => setConnection(false, 'Đang kết nối lại…'));

client.on('message', (topic, payload) => {
  let msg;
  try {
    msg = JSON.parse(payload.toString());
  } catch {
    return;
  }
  if (topic === EVENTS_TOPIC) {
    state = applyEvent(state, msg, Date.now());
    if (msg.type === 'LOT_UPDATED') {
      flash(msg.lotId);
    }
    render();
    return;
  }
  onReply(msg);
});

function onReply(msg) {
  switch (msg.type) {
    case 'SNAPSHOT':
      state = applySnapshot(state, msg, Date.now());
      render(true);
      break;
    case 'BID_ACCEPTED':
      toast(`Đặt giá thành công: ${formatVnd(msg.amount)}`, 'ok');
      break;
    case 'BID_REJECTED':
      toast(errorMessageVi(msg.reason, msg), 'error');
      break;
    case 'ERROR':
      toast(errorMessageVi(msg.code, msg), 'error');
      break;
    default:
      break;
  }
}

function send(command) {
  const requestId = `${identity.bidderId}-${++requestSeq}`;
  client.publish(commandTopic, JSON.stringify({ ...command, requestId }), { qos: 1 });
}

function placeBid(lotId, amount) {
  if (!Number.isSafeInteger(amount) || amount <= 0) {
    toast(errorMessageVi('INVALID_AMOUNT'), 'error');
    return;
  }
  if (!client.connected) {
    toast(errorMessageVi('SERVER_UNAVAILABLE'), 'error');
    return;
  }
  send({ type: 'PLACE_BID', lotId, amount, bidderName: identity.name });
}

function render(resetInputs = false) {
  const container = $('lots');
  if (state.order.length === 0) {
    return;
  }
  if (cards.size === 0 || resetInputs) {
    container.replaceChildren();
    cards.clear();
    for (const lotId of state.order) {
      const card = createCard(lotId);
      cards.set(lotId, card);
      container.append(card.root);
    }
  }
  for (const lotId of state.order) {
    updateCard(cards.get(lotId), state.lots[lotId]);
  }
  renderFeed();
}

function createCard(lotId) {
  const root = $('lot-template').content.firstElementChild.cloneNode(true);
  const card = {
    root,
    name: root.querySelector('.lot-name'),
    status: root.querySelector('.status'),
    price: root.querySelector('.price'),
    countdown: root.querySelector('.countdown'),
    leader: root.querySelector('.leader'),
    form: root.querySelector('.bid-form'),
    input: root.querySelector('.bid-input'),
    button: root.querySelector('.bid-button'),
    quick: root.querySelectorAll('.quick-btn'),
    hint: root.querySelector('.hint'),
    lastMin: null,
  };
  card.form.addEventListener('submit', (event) => {
    event.preventDefault();
    placeBid(lotId, Number(card.input.value));
  });
  for (const button of card.quick) {
    button.addEventListener('click', () => {
      const lot = state.lots[lotId];
      const steps = Number(button.dataset.steps) - 1;
      placeBid(lotId, suggestedBid(lot) + steps * lot.minIncrement);
    });
  }
  return card;
}

function updateCard(card, lot) {
  const mine = lot.leaderId === identity.bidderId && lot.bidCount > 0;
  card.name.textContent = lot.name;
  card.price.textContent = formatVnd(lot.currentPrice);
  card.status.textContent = lot.status === 'OPEN' ? 'Đang mở' : 'Đã kết thúc';
  card.status.className = `status ${lot.status === 'OPEN' ? 'open' : 'closed'}`;
  card.root.classList.toggle('closed', lot.status !== 'OPEN');
  card.root.classList.toggle('leading', mine && lot.status === 'OPEN');

  card.leader.replaceChildren();
  if (lot.status === 'CLOSED') {
    card.leader.textContent = lot.winnerName
      ? `🏆 Người thắng: ${lot.winnerName} (${formatVnd(lot.winningAmount)})`
      : 'Không có người thắng';
  } else if (lot.bidCount === 0) {
    card.leader.textContent = 'Chưa có ai trả giá';
  } else {
    const who = document.createElement('span');
    who.textContent = mine ? 'Bạn' : lot.leaderName;
    who.className = mine ? 'you' : '';
    card.leader.append('Dẫn đầu: ', who, ` · ${lot.bidCount} lượt`);
  }

  const minNext = suggestedBid(lot);
  if (card.lastMin !== minNext && document.activeElement !== card.input) {
    card.input.value = String(minNext);
  }
  card.input.min = String(minNext);
  card.lastMin = minNext;
  card.hint.textContent = `Tối thiểu ${formatVnd(minNext)} · bước ${formatVnd(lot.minIncrement)}`;
  updateTimer(card, lot);
}

function updateTimer(card, lot) {
  const now = Date.now();
  const left = remainingMs(lot, now, state.clockOffset);
  const open = canBid(lot, now, state.clockOffset);
  card.countdown.textContent = lot.status === 'OPEN' ? formatRemaining(left) : '--:--';
  card.countdown.classList.toggle('urgent', open && left <= 10_000);
  card.button.disabled = !open;
  card.input.disabled = !open;
  for (const button of card.quick) {
    button.disabled = !open;
  }
}

function renderFeed() {
  const items = state.feed.map((entry) => {
    const li = document.createElement('li');
    li.className = entry.kind;
    const time = document.createElement('time');
    time.textContent = new Date(entry.at).toLocaleTimeString('vi-VN');
    li.append(time, entry.text);
    return li;
  });
  $('feed').replaceChildren(...items);
}

function flash(lotId) {
  const card = cards.get(lotId);
  if (!card) {
    return;
  }
  card.root.classList.add('flash');
  setTimeout(() => card.root.classList.remove('flash'), 600);
}

function setConnection(online, text) {
  const badge = $('connection');
  badge.textContent = online ? 'Đã kết nối' : (text ?? 'Mất kết nối');
  badge.className = `badge ${online ? 'badge-online' : 'badge-offline'}`;
}

function toast(text, kind) {
  const element = document.createElement('div');
  element.className = `toast ${kind}`;
  element.textContent = text;
  $('toasts').append(element);
  setTimeout(() => element.remove(), 4000);
}

setInterval(() => {
  for (const lotId of state.order) {
    const card = cards.get(lotId);
    if (card) {
      updateTimer(card, state.lots[lotId]);
    }
  }
}, 250);
