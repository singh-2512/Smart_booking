import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { afterEach, vi } from 'vitest';
import { mockApi, renderApp, token } from '../tests/render.tsx';

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('LoginPage', () => {
  it('validates fields before calling the API', async () => {
    const api = mockApi((url) =>
      url.endsWith('/auth/refresh') ? { status: 401, body: {} } : undefined,
    );
    renderApp('/login');
    const user = userEvent.setup();

    await user.click(await screen.findByRole('button', { name: 'Sign in' }));

    expect(await screen.findByText('Enter your email address')).toBeInTheDocument();
    expect(screen.getByText('Enter your password')).toBeInTheDocument();
    expect(api.urls().some((u) => u.endsWith('/auth/login'))).toBe(false);
    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true');
  });

  it('shows the server problem for wrong credentials', async () => {
    mockApi((url) => {
      if (url.endsWith('/auth/refresh')) return { status: 401, body: {} };
      if (url.endsWith('/auth/login')) {
        return {
          status: 401,
          body: {
            type: '/problems/invalid-credentials',
            title: 'Invalid email or password',
            detail: 'The email address or password is incorrect.',
          },
        };
      }
      return undefined;
    });
    renderApp('/login');
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText('Email'), 'ana@example.test');
    await user.type(screen.getByLabelText('Password'), 'wrong password here');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(
      await screen.findByText('The email address or password is incorrect.'),
    ).toBeInTheDocument();
  });

  it('signs in and continues to the catalogue', async () => {
    mockApi((url) => {
      if (url.endsWith('/auth/refresh')) return { status: 401, body: {} };
      if (url.endsWith('/auth/login')) return { status: 200, body: token() };
      if (url.includes('/resources'))
        return {
          status: 200,
          body: { items: [], page: 0, size: 10, totalItems: 0, totalPages: 0 },
        };
      return undefined;
    });
    renderApp('/login');
    const user = userEvent.setup();

    await user.type(await screen.findByLabelText('Email'), 'ana@example.test');
    await user.type(screen.getByLabelText('Password'), 'correct horse battery staple');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Find a space' }),
    ).toBeInTheDocument();
  });
});
