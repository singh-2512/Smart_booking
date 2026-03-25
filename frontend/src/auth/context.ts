import { createContext } from 'react';
import type { User } from '../api/types.ts';

export type AuthStatus = 'loading' | 'anonymous' | 'authenticated';

export interface AuthState {
  status: AuthStatus;
  user: User | null;
  login: (email: string, password: string) => Promise<User>;
  logout: () => Promise<void>;
  /** Re-reads the session (e.g. after verifying the email address). */
  reload: () => Promise<void>;
}

export const AuthContext = createContext<AuthState | null>(null);
