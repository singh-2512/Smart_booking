import { createBrowserRouter, createMemoryRouter, type RouteObject } from 'react-router';
import { AppShell } from '../components/AppShell.tsx';
import { NotFoundPage } from './NotFoundPage.tsx';
import { ResourcesPage } from '../features/resources/ResourcesPage.tsx';

export const routes: RouteObject[] = [
  {
    path: '/',
    element: <AppShell />,
    children: [
      { index: true, element: <ResourcesPage /> },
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
