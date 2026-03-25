import { Suspense } from 'react';
import { createBrowserRouter, createMemoryRouter, type RouteObject } from 'react-router';
import {
  ForgotPasswordPage,
  LoginPage,
  RegisterPage,
  ResetPasswordPage,
  VerifyEmailPage,
} from '../auth/AuthPages.tsx';
import { RequireAuth } from '../auth/RequireAuth.tsx';
import { AppShell } from '../components/AppShell.tsx';
import { AccountPage } from '../features/account/AccountPage.tsx';
import { ResourceDetailPage } from '../features/availability/ResourceDetailPage.tsx';
import { BookingPage, MyBookingsPage } from '../features/bookings/BookingPages.tsx';
import { ResourcesPage } from '../features/resources/ResourcesPage.tsx';
import { WaitlistPage } from '../features/waitlist/WaitlistPage.tsx';
import { NotFoundPage } from './NotFoundPage.tsx';

import { Spinner } from '../components/ui.tsx';
import {
  AdminAuditPage,
  AdminBookingsPage,
  AdminResourceEditPage,
  AdminResourcesPage,
} from './lazyAdmin.tsx';

const signedIn = (element: React.ReactNode) => <RequireAuth>{element}</RequireAuth>;
const administrator = (element: React.ReactNode) => (
  <RequireAuth admin>
    <Suspense fallback={<Spinner label="Loading administration" />}>{element}</Suspense>
  </RequireAuth>
);

export const routes: RouteObject[] = [
  {
    path: '/',
    element: <AppShell />,
    children: [
      { index: true, element: signedIn(<ResourcesPage />) },
      { path: 'resources/:id', element: signedIn(<ResourceDetailPage />) },
      { path: 'bookings', element: signedIn(<MyBookingsPage />) },
      { path: 'bookings/:id', element: signedIn(<BookingPage />) },
      { path: 'waitlist', element: signedIn(<WaitlistPage />) },
      { path: 'account', element: signedIn(<AccountPage />) },
      { path: 'admin/resources', element: administrator(<AdminResourcesPage />) },
      { path: 'admin/resources/new', element: administrator(<AdminResourceEditPage />) },
      { path: 'admin/resources/:id', element: administrator(<AdminResourceEditPage />) },
      { path: 'admin/bookings', element: administrator(<AdminBookingsPage />) },
      { path: 'admin/audit', element: administrator(<AdminAuditPage />) },
      { path: 'login', element: <LoginPage /> },
      { path: 'register', element: <RegisterPage /> },
      { path: 'verify-email', element: <VerifyEmailPage /> },
      { path: 'forgot-password', element: <ForgotPasswordPage /> },
      { path: 'reset-password', element: <ResetPasswordPage /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
];

export function createAppRouter() {
  return createBrowserRouter(routes);
}

/** Router for component tests, starting at the given path. */
export function createTestRouter(initialPath = '/') {
  return createMemoryRouter(routes, { initialEntries: [initialPath] });
}
