import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { onSessionChange, refreshSession, setAccessToken } from '../api/client.ts';
import { auth } from '../api/endpoints.ts';
import type { TokenResponse } from '../api/types.ts';
import { AuthContext, type AuthState, type AuthStatus } from './context.ts';

/**
 * Session state for the SPA. On start-up it asks the server for a new access token using the
 * HttpOnly refresh cookie (AUTH-11): a returning user is signed in without the app ever having
 * stored a token. The access token is refreshed a minute before it expires.
 */
export function AuthProvider({ children }: { children: ReactNode }) {
  const [status, setStatus] = useState<AuthStatus>('loading');
  const [user, setUser] = useState<AuthState['user']>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);

  const apply = useCallback((token: TokenResponse | null) => {
    clearTimeout(timer.current);
    if (!token) {
      setAccessToken(null);
      setUser(null);
      setStatus('anonymous');
      return;
    }
    setAccessToken(token.accessToken);
    setUser(token.user);
    setStatus('authenticated');
    const refreshInMs = Math.max(10_000, (token.expiresIn - 60) * 1000);
    timer.current = setTimeout(() => {
      void refreshSession();
    }, refreshInMs);
  }, []);

  useEffect(() => {
    const unsubscribe = onSessionChange(apply);
    void refreshSession();
    return () => {
      unsubscribe();
      clearTimeout(timer.current);
    };
  }, [apply]);

  const login = useCallback(
    async (email: string, password: string) => {
      const token = await auth.login({ email, password });
      apply(token);
      return token.user;
    },
    [apply],
  );

  const logout = useCallback(async () => {
    try {
      await auth.logout();
    } finally {
      apply(null);
    }
  }, [apply]);

  const reload = useCallback(async () => {
    await refreshSession();
  }, []);

  const value = useMemo(
    () => ({ status, user, login, logout, reload }),
    [status, user, login, logout, reload],
  );
  return <AuthContext value={value}>{children}</AuthContext>;
}
