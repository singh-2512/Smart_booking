import type { TokenResponse } from './types.ts';

/**
 * HTTP client for /api/v1 (same origin; D-02).
 *
 * - The access token is kept in memory only (AUTH-11); it is never written to localStorage.
 * - On a 401, the client refreshes once through the HttpOnly refresh cookie and retries.
 *   Concurrent 401s share a single refresh request: rotating the refresh token twice in
 *   parallel would look like token reuse to the server.
 * - Errors are RFC 9457 Problem Details and are thrown as {@link ApiError}.
 */

const BASE = '/api/v1';

export interface FieldError {
  field: string;
  message: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly type: string;
  readonly title: string;
  readonly correlationId: string | undefined;
  readonly fieldErrors: FieldError[];
  readonly reasons: string[];
  readonly violations: string[];
  readonly raw: Record<string, unknown>;

  constructor(status: number, body: Record<string, unknown>) {
    const detail = typeof body.detail === 'string' ? body.detail : 'Something went wrong.';
    super(detail);
    this.name = 'ApiError';
    this.status = status;
    this.type = typeof body.type === 'string' ? body.type : 'about:blank';
    this.title = typeof body.title === 'string' ? body.title : 'Error';
    this.correlationId = typeof body.correlationId === 'string' ? body.correlationId : undefined;
    this.fieldErrors = Array.isArray(body.errors) ? (body.errors as FieldError[]) : [];
    this.reasons = Array.isArray(body.reasons) ? (body.reasons as string[]) : [];
    this.violations = Array.isArray(body.violations) ? (body.violations as string[]) : [];
    this.raw = body;
  }

  is(problemSlug: string): boolean {
    return this.type === `/problems/${problemSlug}`;
  }
}

type Listener = (token: TokenResponse | null) => void;

let accessToken: string | null = null;
let refreshInFlight: Promise<TokenResponse | null> | null = null;
const listeners = new Set<Listener>();

/** Notified when a refresh succeeds (new user/token) or fails (signed out). */
export function onSessionChange(listener: Listener): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function setAccessToken(token: string | null): void {
  accessToken = token;
}

export function hasAccessToken(): boolean {
  return accessToken !== null;
}

async function parseProblem(response: Response): Promise<ApiError> {
  let body: Record<string, unknown> = {};
  try {
    body = (await response.json()) as Record<string, unknown>;
  } catch {
    body = { detail: response.statusText || 'The server could not be reached.' };
  }
  return new ApiError(response.status, body);
}

/** Exchanges the refresh cookie for a new access token; null if the session has ended. */
export function refreshSession(): Promise<TokenResponse | null> {
  refreshInFlight ??= (async () => {
    try {
      const response = await fetch(`${BASE}/auth/refresh`, {
        method: 'POST',
        credentials: 'same-origin',
        headers: { 'X-Requested-With': 'smart-booking' },
      });
      if (!response.ok) {
        accessToken = null;
        listeners.forEach((l) => {
          l(null);
        });
        return null;
      }
      const token = (await response.json()) as TokenResponse;
      accessToken = token.accessToken;
      listeners.forEach((l) => {
        l(token);
      });
      return token;
    } finally {
      refreshInFlight = null;
    }
  })();
  return refreshInFlight;
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  /** A raw body (a photo upload) sent with its own type instead of JSON. */
  file?: Blob;
  headers?: Record<string, string>;
  /** Skip the automatic refresh-and-retry (used by the auth endpoints themselves). */
  noRetry?: boolean;
  signal?: AbortSignal;
}

export async function api<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const send = () => {
    const headers: Record<string, string> = { Accept: 'application/json', ...options.headers };
    if (options.file) {
      headers['Content-Type'] = options.file.type;
    } else if (options.body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    if (accessToken) {
      headers.Authorization = `Bearer ${accessToken}`;
    }
    const init: RequestInit = {
      method: options.method ?? 'GET',
      headers,
      credentials: 'same-origin',
    };
    if (options.file) {
      init.body = options.file;
    } else if (options.body !== undefined) {
      init.body = JSON.stringify(options.body);
    }
    if (options.signal) {
      init.signal = options.signal;
    }
    return fetch(`${BASE}${path}`, init);
  };

  let response: Response;
  try {
    response = await send();
  } catch {
    throw new ApiError(0, {
      detail: 'The server could not be reached. Check your connection and try again.',
    });
  }
  if (response.status === 401 && !options.noRetry) {
    const refreshed = await refreshSession();
    if (refreshed) {
      response = await send();
    }
  }
  if (!response.ok) {
    throw await parseProblem(response);
  }
  if (response.status === 204) {
    return undefined as T;
  }
  return (await response.json()) as T;
}

/** A fresh Idempotency-Key per user action; reuse the same key when retrying that action. */
export function newIdempotencyKey(): string {
  return crypto.randomUUID();
}
