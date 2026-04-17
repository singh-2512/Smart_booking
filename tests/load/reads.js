// Ordinary reads at a fixed arrival rate: catalogue pages, resource details, availability.
// Also used for the Redis-failure run (run_load_tests.py stops Redis in the middle).
import http from 'k6/http';
import { BASE, DATA, auth, dayStart, expectStatus, signIn, summary } from './lib/common.js';

const RATE = Number(__ENV.RATE || 100);
const DURATION = __ENV.DURATION || '60s';

export const options = {
  summaryTrendStats: ['avg', 'min', 'med', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    reads: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 40,
      maxVUs: 120,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    'http_req_duration{name:catalogue}': ['p(95)<500'],
    'http_req_duration{name:detail}': ['p(95)<500'],
    'http_req_duration{name:availability}': ['p(95)<800'],
  },
};

export function setup() {
  return { tokens: signIn(DATA.users.slice(0, 20)) };
}

export default function (data) {
  const token = data.tokens[__VU % data.tokens.length];
  const roll = Math.random();
  const resource = DATA.readResources[Math.floor(Math.random() * DATA.readResources.length)];
  if (roll < 0.5) {
    const res = http.get(`${BASE}/api/v1/resources?page=${Math.floor(Math.random() * 2)}`,
      Object.assign(auth(token), { tags: { name: 'catalogue' } }));
    expectStatus(res, [200], 'catalogue');
  } else if (roll < 0.8) {
    const res = http.get(`${BASE}/api/v1/resources/${resource}`, Object.assign(auth(token), { tags: { name: 'detail' } }));
    expectStatus(res, [200], 'detail');
  } else {
    const date = dayStart(1 + Math.floor(Math.random() * 14)).toISOString().slice(0, 10);
    const res = http.get(`${BASE}/api/v1/resources/${resource}/availability?date=${date}`,
      Object.assign(auth(token), { tags: { name: 'availability' } }));
    expectStatus(res, [200], 'availability');
  }
}

export const handleSummary = summary(__ENV.SUMMARY_NAME || 'reads');
