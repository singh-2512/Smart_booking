import { QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { RouterProvider } from 'react-router';
import { createQueryClient } from '../app/queryClient.ts';
import { createTestRouter } from '../routes/router.tsx';

function renderAt(path: string) {
  render(
    <QueryClientProvider client={createQueryClient()}>
      <RouterProvider router={createTestRouter(path)} />
    </QueryClientProvider>,
  );
}

describe('AppShell', () => {
  it('renders landmarks, a skip link and primary navigation', () => {
    renderAt('/');

    expect(screen.getByRole('banner')).toBeInTheDocument();
    expect(screen.getByRole('main')).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Primary' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveAttribute(
      'href',
      '#main-content',
    );
    expect(screen.getByRole('heading', { level: 1, name: 'Find a space' })).toBeInTheDocument();
  });

  it('shows the not-found page for unknown routes', () => {
    renderAt('/does-not-exist');

    expect(screen.getByRole('heading', { level: 1, name: 'Page not found' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Back to spaces' })).toHaveAttribute('href', '/');
  });
});
