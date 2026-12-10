// Load test for the payment gateway. Run through load/run.sh, which picks the scenario.
//
// Every request is tagged with its type and the statuses that are correct for it: a 400, 502 or
// 409 is the right answer for some types. `unexpected_responses` is therefore the error metric
// that matters, not k6's built-in http_req_failed.

import http from 'k6/http';
import { check } from 'k6';
import { Rate } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8090';
const SCENARIO = __ENV.SCENARIO || 'steady';
const EXPIRY_YEAR = new Date().getUTCFullYear() + 1;

const unexpected = new Rate('unexpected_responses');

// Open model: requests arrive at a fixed rate whether or not earlier ones have finished, as real
// Merchants do. A closed model (fixed VUs) would quietly send less when the gateway slows down.
const SCENARIOS = {
  steady: {
    executor: 'constant-arrival-rate',
    rate: 50, timeUnit: '1s', duration: '2m',
    preAllocatedVUs: 50, maxVUs: 500,
  },
  spike: {
    executor: 'ramping-arrival-rate',
    startRate: 10, timeUnit: '1s',
    stages: [
      { target: 300, duration: '10s' },
      { target: 300, duration: '30s' },
      { target: 10, duration: '10s' },
    ],
    preAllocatedVUs: 100, maxVUs: 1000,
  },
  // The bank sits behind a proxy adding 2-8s per call; requests pile up while they wait. About
  // 75% of iterations call the bank for ~5s each, so Tomcat's 200 threads run out at roughly
  // 55 iterations/s: RATE=100 shows what happens past that point.
  'slow-bank': {
    executor: 'constant-arrival-rate',
    rate: Number(__ENV.RATE || 50), timeUnit: '1s', duration: '1m',
    preAllocatedVUs: 200, maxVUs: 2000,
  },
};

// Thresholds that always pass ('max>=0') are only there so k6 prints per-type latency.
const PER_TYPE_LATENCY = Object.fromEntries(
  ['payment', 'rejected', 'get', 'retry', 'concurrent_duplicate', 'bank_503']
    .map((type) => [`http_req_duration{type:${type}}`, ['max>=0']]));

const THRESHOLDS = {
  steady: { http_req_duration: ['p(95)<300'], unexpected_responses: ['rate<0.01'] },
  spike: { http_req_duration: ['p(95)<1000'], unexpected_responses: ['rate<0.01'] },
  // Exploratory: expected to degrade. The question is whether GETs, which never touch the bank,
  // slow down too.
  'slow-bank': {},
};

if (!SCENARIOS[SCENARIO]) {
  throw new Error(`Unknown SCENARIO "${SCENARIO}": use one of ${Object.keys(SCENARIOS)}`);
}

export const options = {
  scenarios: { [SCENARIO]: SCENARIOS[SCENARIO] },
  thresholds: { ...THRESHOLDS[SCENARIO], ...PER_TYPE_LATENCY },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
};

// 4xx/5xx are often correct here, so http_req_failed only counts transport errors.
http.setResponseCallback(http.expectedStatuses({ min: 200, max: 599 }));

const JSON_HEADERS = { 'Content-Type': 'application/json' };

// Per VU: the last payment this VU created, so GETs fetch something that exists.
let lastPaymentId = null;

function uuid() {
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
}

// The simulator decides by the last digit: odd authorizes, even (not 0) declines, 0 returns 503.
function cardEndingIn(lastDigit) {
  let digits = '4';
  for (let i = 0; i < 14; i++) {
    digits += Math.floor(Math.random() * 10);
  }
  return digits + lastDigit;
}

function paymentBody(cardNumber, amount = 1050) {
  return JSON.stringify({
    card_number: cardNumber,
    expiry_month: 4,
    expiry_year: EXPIRY_YEAR,
    currency: 'GBP',
    amount: amount,
    cvv: '123',
  });
}

function params(type, idempotencyKey) {
  const headers = idempotencyKey
    ? { ...JSON_HEADERS, 'Idempotency-Key': idempotencyKey }
    : JSON_HEADERS;
  return { headers, tags: { type } };
}

function expect(res, type, expectedStatuses) {
  const ok = expectedStatuses.includes(res.status);
  unexpected.add(!ok, { type });
  check(res, { [`${type}: status in ${expectedStatuses}`]: () => ok });
  return ok;
}

function idOf(res) {
  try {
    return res.json('id');
  } catch (e) {
    return null;
  }
}

function newPayment() {
  const roll = Math.random();
  if (roll < 0.05) {
    const res = http.post(`${BASE_URL}/payments`, paymentBody(cardEndingIn(0)),
      params('bank_503'));
    expect(res, 'bank_503', [502]);
    return;
  }
  const lastDigit = roll < 0.25 ? 2 + 2 * Math.floor(Math.random() * 4) // declined: 2,4,6,8
    : 1 + 2 * Math.floor(Math.random() * 5);                           // authorized: 1,3,5,7,9
  const res = http.post(`${BASE_URL}/payments`, paymentBody(cardEndingIn(lastDigit)),
    params('payment'));
  if (expect(res, 'payment', [201])) {
    lastPaymentId = idOf(res);
  }
}

function rejected() {
  const res = http.post(`${BASE_URL}/payments`, paymentBody(cardEndingIn(1), 0),
    params('rejected'));
  expect(res, 'rejected', [400]);
}

function getPayment() {
  if (!lastPaymentId) {
    newPayment();
    return;
  }
  const res = http.get(`${BASE_URL}/payments/${lastPaymentId}`, { tags: { type: 'get' } });
  expect(res, 'get', [200]);
}

// The Merchant never saw our reply and sends the same request again with the same key.
function sequentialRetry() {
  const key = uuid();
  const body = paymentBody(cardEndingIn(1));
  const first = http.post(`${BASE_URL}/payments`, body, params('retry', key));
  if (!expect(first, 'retry', [201])) {
    return;
  }
  const second = http.post(`${BASE_URL}/payments`, body, params('retry', key));
  const replayed = second.status === 201
    && second.headers['Idempotent-Replayed'] === 'true'
    && idOf(second) === idOf(first);
  unexpected.add(!replayed, { type: 'retry' });
  check(second, { 'retry: replayed with the same id': () => replayed });
}

// Two identical requests with one key, in flight at once. At most one may reach the bank: the
// other is a 409 or, if the first already finished, a replay of the same Payment.
function concurrentDuplicate() {
  const key = uuid();
  const body = paymentBody(cardEndingIn(3));
  const request = ['POST', `${BASE_URL}/payments`, body, params('concurrent_duplicate', key)];
  const [a, b] = http.batch([request, request]);

  const okA = expect(a, 'concurrent_duplicate', [201, 409]);
  const okB = expect(b, 'concurrent_duplicate', [201, 409]);
  const created = [a, b].filter((r) => r.status === 201);
  const consistent = okA && okB && created.length >= 1
    && (created.length === 1 || idOf(created[0]) === idOf(created[1]));
  unexpected.add(!consistent, { type: 'concurrent_duplicate' });
  check(a, { 'concurrent_duplicate: one Payment, never two': () => consistent });
}

export default function () {
  const roll = Math.random();
  if (roll < 0.60) {
    newPayment();
  } else if (roll < 0.70) {
    rejected();
  } else if (roll < 0.85) {
    getPayment();
  } else if (roll < 0.95) {
    sequentialRetry();
  } else {
    concurrentDuplicate();
  }
}
