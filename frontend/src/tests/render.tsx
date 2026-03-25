import { QueryClientProvider } from '@tanstack/react-query';
import { render } from '@testing-library/react';
import { RouterProvider } from 'react-router';
import { vi } from 'vitest';
import type { User } from '../api/types.ts';
import { createQueryClient } from '../app/queryClient.ts';
import { AuthProvider } from '../auth/AuthContext.tsx';
import { createTestRouter } from '../routes/router.tsx';

type Handler = (url: string, init?: RequestInit) => { status: number; body?: unknown } | undefined;

/** Replaces fetch with a small router over (method, path) for component tests. */
export function mockApi(handler: Handler) {
  const fetchMock = vi.fn((input: RequestInfo | URL, init?: RequestInit) => {
    const url =
      typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
    const result = handler(url, init) ?? {
      status: 404,
      body: { type: '/problems/not-found', detail: 'Not mocked' },
    };
    const body = result.body === undefined ? null : JSON.stringify(result.body);
    return Promise.resolve(
      new Response(result.status === 204 ? null : body, {
        status: result.status,
        headers: { 'Content-Type': 'application/json' },
      }),
    );
  });
  vi.stubGlobal('fetch', fetchMock);
  return {
    fetchMock,
    /** URLs requested so far. */
    urls: () =>
      fetchMock.mock.calls.map(([input]) =>
        typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url,
      ),
  };
}

export const customer: User = {
  id: '11111111-1111-7111-8111-111111111111',
  email: 'ana@example.test',
  displayName: 'Ana',
  role: 'CUSTOMER',
  emailVerified: true,
};

export function token(user: User = customer) {
  return { accessToken: 'test-access-token', tokenType: 'Bearer', expiresIn: 900, user };
}

export function renderApp(path: string) {
  return render(
    <QueryClientProvider client={createQueryClient()}>
      <AuthProvider>
        <RouterProvider router={createTestRouter(path)} />
      </AuthProvider>
    </QueryClientProvider>,
  );
}
