// Shared helpers for the k6 scenarios (OBS-12). Runs inside the grafana/k6 container on the
// Compose network and enters through the nginx edge, like a browser does.
import http from 'k6/http';
import { check, fail } from 'k6';

export const BASE = __ENV.BASE_URL || 'http://frontend:8080';
export const DATA = JSON.parse(open('/fixtures/fixtures.json'));

const JSON_HEADERS = { 'Content-Type': 'application/json' };

/** Signs every load user in once (setup); returns their access tokens. */
export function signIn(users) {
  return users.map((u) => {
    const res = http.post(`${BASE}/api/v1/auth/login`, JSON.stringify({ email: u.email, password: u.password }),
      { headers: JSON_HEADERS, tags: { name: 'login' } });
    if (res.status !== 200) {
      fail(`login failed for ${u.email}: ${res.status} ${res.body}`);
    }
    return res.json('accessToken');
  });
}

export function auth(token, extra = {}) {
  return { headers: Object.assign({ Authorization: `Bearer ${token}` }, JSON_HEADERS, extra) };
}

/** `params` may add k6 request options, e.g. a responseCallback that accepts 409. */
export function hold(token, resourceId, start, end, tags, params = {}) {
  return http.post(`${BASE}/api/v1/bookings/holds`,
    JSON.stringify({ resourceId, startAt: start.toISOString(), endAt: end.toISOString() }),
    Object.assign(auth(token, { 'Idempotency-Key': `${__VU}-${__ITER}-${Date.now()}-${Math.random()}` }), { tags }, params));
}

export function expectStatus(res, allowed, what) {
  check(res, { [`${what}: ${allowed.join('/')}`]: (r) => allowed.includes(r.status) });
}

/** 08:00 UTC on the day `days` from now — the load rooms are open 24/7 in UTC on a 15-minute grid. */
export function dayStart(days) {
  const d = new Date();
  d.setUTCHours(8, 0, 0, 0);
  d.setUTCDate(d.getUTCDate() + days);
  return d;
}

export function plusHours(date, hours) {
  return new Date(date.getTime() + hours * 3600 * 1000);
}

/** Writes the end-of-test summary for run_load_tests.py to read. */
export function summary(name) {
  return (data) => ({ [`/results/${name}.json`]: JSON.stringify(data, null, 1) });
}
