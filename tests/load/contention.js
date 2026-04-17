// Booking creation under contention: every VU races for the same slot, round after round.
// Correct behaviour: exactly one 201 per slot, every other request a clean 409, no 5xx.
// run_load_tests.py then checks the database directly (one active booking per slot, no overlaps).
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
import http from 'k6/http';
import { DATA, dayStart, expectStatus, hold, plusHours, signIn, summary } from './lib/common.js';

const VUS = Number(__ENV.VUS || 50);
const ROUNDS = Number(__ENV.ROUNDS || 24);
const won = new Counter('holds_won');
const refused = new Counter('holds_refused');
const unexpected = new Counter('holds_unexpected_status');

// A 409 is the correct answer for every loser; only other statuses count as failed requests.
const holdOutcome = { responseCallback: http.expectedStatuses(201, 409) };

export const options = {
  summaryTrendStats: ['avg', 'min', 'med', 'p(95)', 'p(99)', 'max'],
  scenarios: {
    contention: { executor: 'per-vu-iterations', vus: VUS, iterations: ROUNDS, maxDuration: '5m' },
  },
  thresholds: {
    holds_unexpected_status: ['count==0'],
    http_req_failed: ['rate==0'],
    'http_req_duration{name:hold}': ['p(95)<1500'],
  },
};

export function setup() {
  return { tokens: signIn(DATA.users.slice(0, VUS)) };
}

export default function (data) {
  const round = exec.vu.iterationInScenario; // every VU's n-th iteration targets slot n
  const start = plusHours(dayStart(30 + Math.floor(round / 12)), round % 12);
  const res = hold(data.tokens[__VU - 1], DATA.contentionResource, start, plusHours(start, 1), { name: 'hold' },
    holdOutcome);
  expectStatus(res, [201, 409], 'hold');
  if (res.status === 201) won.add(1);
  else if (res.status === 409) refused.add(1);
  else unexpected.add(1);
}

export const handleSummary = summary('contention');
