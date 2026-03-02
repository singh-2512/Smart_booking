import { QueryClient } from '@tanstack/react-query';

/**
 * Server-state cache (UI-14). Availability is never treated as authoritative:
 * it is refetched on focus and its staleTime is overridden per query in the
 * availability feature; the backend decides every booking outcome.
 */
export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        refetchOnWindowFocus: true,
        retry: 1,
      },
      mutations: {
        retry: false,
      },
    },
  });
}
