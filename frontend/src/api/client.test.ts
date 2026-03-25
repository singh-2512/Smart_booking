import { afterEach, vi } from 'vitest';
import { ApiError, api, refreshSession, setAccessToken } from './client.ts';

afterEach(() => {
  vi.unstubAllGlobals();
  setAccessToken(null);
});

function respond(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('api client', () => {
  it('sends the in-memory access token as a bearer header', async () => {
    const fetchMock = vi.fn(() => Promise.resolve(respond(200, { ok: true })));
    vi.stubGlobal('fetch', fetchMock);
    setAccessToken('abc');

    await api('/users/me');

    const [, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect((init.headers as Record<string, string>).Authorization).toBe('Bearer abc');
  });

  it('refreshes once on 401 and retries the request with the new token', async () => {
    const fetchMock = vi.fn((url: string, init?: RequestInit) => {
      if (url.endsWith('/auth/refresh')) {
        return Promise.resolve(
          respond(200, { accessToken: 'new', tokenType: 'Bearer', expiresIn: 900, user: {} }),
        );
      }
      const auth = (init?.headers as Record<string, string> | undefined)?.Authorization;
      return Promise.resolve(
        auth === 'Bearer new'
          ? respond(200, { ok: true })
          : respond(401, { type: '/problems/authentication-required' }),
      );
    });
    vi.stubGlobal('fetch', fetchMock);
    setAccessToken('expired');

    await expect(api('/users/me')).resolves.toEqual({ ok: true });
    expect(fetchMock.mock.calls.filter(([u]) => u.endsWith('/auth/refresh'))).toHaveLength(1);
  });

  it('shares a single refresh between concurrent callers (no accidental token reuse)', async () => {
    let refreshes = 0;
    vi.stubGlobal(
      'fetch',
      vi.fn(() => {
        refreshes++;
        return Promise.resolve(
          respond(200, { accessToken: 't', tokenType: 'Bearer', expiresIn: 900, user: {} }),
        );
      }),
    );

    await Promise.all([refreshSession(), refreshSession(), refreshSession()]);

    expect(refreshes).toBe(1);
  });

  it('turns Problem Details into ApiError with reasons and field errors', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() =>
        Promise.resolve(
          respond(422, {
            type: '/problems/booking-window-invalid',
            title: 'Requested time cannot be booked',
            detail: 'The requested time cannot be booked for this resource.',
            reasons: ['OFF_GRID'],
            correlationId: 'req-12345678',
          }),
        ),
      ),
    );

    const error = await api('/bookings/holds', { method: 'POST', body: {}, noRetry: true }).catch(
      (e: unknown) => e,
    );

    expect(error).toBeInstanceOf(ApiError);
    const apiError = error as ApiError;
    expect(apiError.is('booking-window-invalid')).toBe(true);
    expect(apiError.reasons).toEqual(['OFF_GRID']);
    expect(apiError.correlationId).toBe('req-12345678');
  });

  it('reports an unreachable server as a status-0 ApiError', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(() => Promise.reject(new TypeError('Failed to fetch'))),
    );

    await expect(api('/resources')).rejects.toMatchObject({ status: 0 });
  });
});
