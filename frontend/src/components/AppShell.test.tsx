import { screen, within } from '@testing-library/react';
import { afterEach, vi } from 'vitest';
import { customer, mockApi, renderApp, token } from '../tests/render.tsx';

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('AppShell', () => {
  it('renders landmarks, a skip link and role-aware navigation for a signed-in user', async () => {
    mockApi((url) => {
      if (url.endsWith('/auth/refresh')) return { status: 200, body: token() };
      if (url.includes('/resources'))
        return {
          status: 200,
          body: { items: [], page: 0, size: 10, totalItems: 0, totalPages: 0 },
        };
      return undefined;
    });
    renderApp('/');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Find a space' }),
    ).toBeInTheDocument();
    // The first banner is the application header (page headers inside sections are separate).
    expect(
      within(screen.getAllByRole('banner').at(0) ?? document.body).getByRole('link', {
        name: 'Smart Booking',
      }),
    ).toBeInTheDocument();
    expect(screen.getByRole('main')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveAttribute(
      'href',
      '#main-content',
    );
    const nav = screen.getByRole('navigation', { name: 'Primary' });
    expect(nav).toHaveTextContent('My bookings');
    expect(nav).not.toHaveTextContent('Admin');
    expect(screen.getByRole('link', { name: customer.displayName })).toBeInTheDocument();
    expect(await screen.findByText('No spaces match these filters')).toBeInTheDocument();
  });

  it('shows the admin link only to administrators', async () => {
    mockApi((url) => {
      if (url.endsWith('/auth/refresh'))
        return { status: 200, body: token({ ...customer, role: 'ADMIN' }) };
      if (url.includes('/resources'))
        return {
          status: 200,
          body: { items: [], page: 0, size: 10, totalItems: 0, totalPages: 0 },
        };
      return undefined;
    });
    renderApp('/');

    expect(await screen.findByRole('link', { name: 'Admin' })).toHaveAttribute(
      'href',
      '/admin/resources',
    );
  });

  it('sends anonymous visitors to the sign-in page', async () => {
    mockApi((url) =>
      url.endsWith('/auth/refresh')
        ? { status: 401, body: { type: '/problems/authentication-required' } }
        : undefined,
    );
    renderApp('/bookings');

    expect(await screen.findByRole('heading', { level: 1, name: 'Sign in' })).toBeInTheDocument();
  });

  it('shows the not-found page for unknown routes', async () => {
    mockApi(() => ({ status: 401, body: {} }));
    renderApp('/does-not-exist');

    expect(
      await screen.findByRole('heading', { level: 1, name: 'Page not found' }),
    ).toBeInTheDocument();
  });
});
