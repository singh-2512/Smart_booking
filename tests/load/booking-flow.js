// Concurrent clients doing the full booking flow on distinct slots: hold → confirm → cancel.
// Each VU has its own room, so requests do not conflict: this measures throughput and latency
// of the write path, not contention (see contention.js).
import http from 'k6/http';
import exec from 'k6/execution';
import { BASE, DATA, auth, dayStart, expectStatus, hold, plusHours, signIn, summary } from './lib/common.js';

const VUS = Number(__ENV.VUS || 30);

export const options = {
  summaryTrendStats: ['avg', 'min', 'med', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    flow: { executor: 'constant-vus', vus: VUS, duration: __ENV.DURATION || '60s' },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    'http_req_duration{name:hold}': ['p(95)<800'],
    'http_req_duration{name:confirm}': ['p(95)<800'],
    'http_req_duration{name:cancel}': ['p(95)<800'],
  },
};

export function setup() {
  return { tokens: signIn(DATA.users.slice(0, VUS)) };
}

export default function (data) {
  const token = data.tokens[__VU - 1];
  const room = DATA.flowResources[(__VU - 1) % DATA.flowResources.length];
  const i = exec.vu.iterationInScenario;
  const start = plusHours(dayStart(60 + Math.floor(i / 12)), i % 12);

  const held = hold(token, room, start, plusHours(start, 1), { name: 'hold' });
  expectStatus(held, [201], 'hold');
  if (held.status !== 201) return;
  const id = held.json('id');

  const confirmed = http.post(`${BASE}/api/v1/bookings/${id}/confirm`, null, Object.assign(auth(token), { tags: { name: 'confirm' } }));
  expectStatus(confirmed, [200], 'confirm');
  const cancelled = http.post(`${BASE}/api/v1/bookings/${id}/cancel`, null, Object.assign(auth(token), { tags: { name: 'cancel' } }));
  expectStatus(cancelled, [200], 'cancel');
}

export const handleSummary = summary('booking-flow');
