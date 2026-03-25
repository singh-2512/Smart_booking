import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useForm } from 'react-hook-form';
import { z } from 'zod';
import { account } from '../../api/endpoints.ts';
import { formatDate, formatTime, viewerZone } from '../../app/time.ts';
import { useAuth } from '../../auth/useAuth.ts';
import { Alert, Button, Field, ProblemAlert, Spinner } from '../../components/ui.tsx';

const profileSchema = z.object({
  displayName: z.string().trim().min(1, 'Enter your name').max(100),
});
const passwordSchema = z
  .object({
    currentPassword: z.string().min(1, 'Enter your current password'),
    newPassword: z.string().min(12, 'Use at least 12 characters').max(128),
    confirm: z.string(),
  })
  .refine((v) => v.newPassword === v.confirm, {
    message: 'Passwords do not match',
    path: ['confirm'],
  });

/** Profile, password and sessions (Part B3 screen 7, UI-01, AUTH-09). */
export function AccountPage() {
  const { user, reload, logout } = useAuth();
  const queryClient = useQueryClient();
  const zone = viewerZone();

  const profile = useForm<z.infer<typeof profileSchema>>({
    resolver: zodResolver(profileSchema),
    values: { displayName: user?.displayName ?? '' },
  });
  const rename = useMutation({
    mutationFn: (v: z.infer<typeof profileSchema>) => account.rename(v.displayName),
    onSuccess: () => {
      void reload();
    },
  });

  const password = useForm<z.infer<typeof passwordSchema>>({
    resolver: zodResolver(passwordSchema),
  });
  const change = useMutation({
    mutationFn: (v: z.infer<typeof passwordSchema>) =>
      account.changePassword(v.currentPassword, v.newPassword),
    onSuccess: () => {
      password.reset();
      void queryClient.invalidateQueries({ queryKey: ['sessions'] });
    },
  });

  const sessions = useQuery({ queryKey: ['sessions'], queryFn: account.sessions });
  const revoke = useMutation({
    mutationFn: account.revokeSession,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['sessions'] });
    },
  });
  const revokeAll = useMutation({
    mutationFn: account.revokeAllSessions,
    onSuccess: () => {
      void logout();
    },
  });

  return (
    <section className="stack" aria-labelledby="account-title">
      <header className="page-header">
        <div>
          <h1 id="account-title">Account</h1>
          <p>{user?.email}</p>
        </div>
      </header>
      <div className="split">
        <div className="stack">
          <form
            className="panel form"
            noValidate
            onSubmit={(e) => {
              void profile.handleSubmit((v) => {
                rename.mutate(v);
              })(e);
            }}
          >
            <h2>Profile</h2>
            <Field
              label="Name"
              autoComplete="name"
              {...profile.register('displayName')}
              error={profile.formState.errors.displayName?.message}
            />
            {rename.isSuccess ? <Alert tone="success">Saved.</Alert> : null}
            <ProblemAlert error={rename.error} />
            <div>
              <Button type="submit" busy={rename.isPending}>
                Save
              </Button>
            </div>
          </form>
          <form
            className="panel form"
            noValidate
            onSubmit={(e) => {
              void password.handleSubmit((v) => {
                change.mutate(v);
              })(e);
            }}
          >
            <h2>Password</h2>
            <Field
              label="Current password"
              type="password"
              autoComplete="current-password"
              {...password.register('currentPassword')}
              error={password.formState.errors.currentPassword?.message}
            />
            <Field
              label="New password"
              type="password"
              autoComplete="new-password"
              {...password.register('newPassword')}
              error={password.formState.errors.newPassword?.message}
            />
            <Field
              label="Repeat new password"
              type="password"
              autoComplete="new-password"
              {...password.register('confirm')}
              error={password.formState.errors.confirm?.message}
            />
            {change.isSuccess ? (
              <Alert tone="success">Password changed. Your other sessions were signed out.</Alert>
            ) : null}
            <ProblemAlert error={change.error} title="Could not change the password" />
            <div>
              <Button type="submit" busy={change.isPending}>
                Change password
              </Button>
            </div>
          </form>
        </div>
        <div className="panel stack">
          <h2>Signed-in sessions</h2>
          {sessions.isPending ? <Spinner label="Loading sessions" /> : null}
          <ProblemAlert error={sessions.error ?? revoke.error ?? revokeAll.error} />
          <ul className="session-list">
            {sessions.data?.map((s) => (
              <li key={s.id}>
                <div>
                  <strong>{s.current ? 'This device' : summariseAgent(s.userAgent)}</strong>
                  <div className="muted">
                    Signed in {formatDate(s.startedAt, zone)} · last active{' '}
                    {formatTime(s.lastUsedAt, zone)}
                  </div>
                </div>
                {!s.current ? (
                  <Button
                    variant="ghost"
                    busy={revoke.isPending && revoke.variables === s.id}
                    onClick={() => {
                      revoke.mutate(s.id);
                    }}
                  >
                    Sign out
                  </Button>
                ) : null}
              </li>
            ))}
          </ul>
          <Button
            variant="secondary"
            busy={revokeAll.isPending}
            onClick={() => {
              revokeAll.mutate();
            }}
          >
            Sign out everywhere
          </Button>
        </div>
      </div>
    </section>
  );
}

function summariseAgent(agent: string | null): string {
  if (!agent) return 'Unknown device';
  if (/firefox/i.test(agent)) return 'Firefox';
  if (/edg/i.test(agent)) return 'Edge';
  if (/chrome/i.test(agent)) return 'Chrome';
  if (/safari/i.test(agent)) return 'Safari';
  return agent.slice(0, 40);
}
