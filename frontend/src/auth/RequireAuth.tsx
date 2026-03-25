import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router';
import { Spinner } from '../components/ui.tsx';
import { useAuth } from './useAuth.ts';

/** Renders children for signed-in users (and administrators when {@code admin}); redirects otherwise. */
export function RequireAuth({ children, admin = false }: { children: ReactNode; admin?: boolean }) {
  const { status, user } = useAuth();
  const location = useLocation();

  if (status === 'loading') {
    return <Spinner label="Checking your session" />;
  }
  if (status === 'anonymous' || !user) {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />;
  }
  if (admin && user.role !== 'ADMIN') {
    return (
      <section className="page-narrow">
        <h1>Not available</h1>
        <p>This area is for administrators.</p>
      </section>
    );
  }
  return children;
}
