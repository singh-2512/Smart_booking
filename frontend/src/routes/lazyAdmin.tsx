import { lazy } from 'react';

// Administration is loaded on demand: customers never download it (smaller first load).
export const AdminResourcesPage = lazy(() =>
  import('../features/admin/AdminPages.tsx').then((m) => ({ default: m.AdminResourcesPage })),
);
export const AdminResourceEditPage = lazy(() =>
  import('../features/admin/AdminPages.tsx').then((m) => ({ default: m.AdminResourceEditPage })),
);
export const AdminBookingsPage = lazy(() =>
  import('../features/admin/AdminPages.tsx').then((m) => ({ default: m.AdminBookingsPage })),
);
export const AdminAuditPage = lazy(() =>
  import('../features/admin/AdminPages.tsx').then((m) => ({ default: m.AdminAuditPage })),
);
