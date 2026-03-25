import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router';
import { z } from 'zod';
import { auth } from '../api/endpoints.ts';
import { Alert, Button, Field, ProblemAlert, Spinner } from '../components/ui.tsx';
import { useAuth } from './useAuth.ts';

const email = z
  .string()
  .trim()
  .min(1, 'Enter your email address')
  .pipe(z.email('Enter a valid email address'));
// Mirrors the server policy's length rules; the server remains authoritative (PasswordPolicy).
const newPassword = z
  .string()
  .min(12, 'Use at least 12 characters')
  .max(128, 'Use at most 128 characters')
  .refine((p) => new TextEncoder().encode(p).length <= 72, 'Use at most 72 bytes');

const loginSchema = z.object({ email, password: z.string().min(1, 'Enter your password') });
const registerSchema = z.object({
  displayName: z.string().trim().min(1, 'Enter your name').max(100),
  email,
  password: newPassword,
});
const emailSchema = z.object({ email });
const resetSchema = z
  .object({ password: newPassword, confirm: z.string() })
  .refine((v) => v.password === v.confirm, {
    message: 'Passwords do not match',
    path: ['confirm'],
  });

export function LoginPage() {
  const { login } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const from = (location.state as { from?: string } | null)?.from ?? '/';
  const form = useForm<z.infer<typeof loginSchema>>({ resolver: zodResolver(loginSchema) });
  const mutation = useMutation({
    mutationFn: (v: z.infer<typeof loginSchema>) => login(v.email, v.password),
    onSuccess: () => {
      void navigate(from, { replace: true });
    },
  });
  return (
    <section className="page-narrow panel stack" aria-labelledby="login-title">
      <h1 id="login-title">Sign in</h1>
      <form
        className="form"
        noValidate
        onSubmit={(e) => {
          void form.handleSubmit((v) => {
            mutation.mutate(v);
          })(e);
        }}
      >
        <Field
          label="Email"
          type="email"
          autoComplete="email"
          {...form.register('email')}
          error={form.formState.errors.email?.message}
        />
        <Field
          label="Password"
          type="password"
          autoComplete="current-password"
          {...form.register('password')}
          error={form.formState.errors.password?.message}
        />
        <ProblemAlert error={mutation.error} title="Sign-in failed" />
        <Button type="submit" busy={mutation.isPending}>
          Sign in
        </Button>
      </form>
      <p className="muted">
        <Link to="/forgot-password">Forgot your password?</Link> · New here?{' '}
        <Link to="/register">Create an account</Link>
      </p>
    </section>
  );
}

export function RegisterPage() {
  const form = useForm<z.infer<typeof registerSchema>>({ resolver: zodResolver(registerSchema) });
  const mutation = useMutation({ mutationFn: auth.register });
  if (mutation.isSuccess) {
    return (
      <section className="page-narrow panel stack">
        <h1>Check your inbox</h1>
        <Alert tone="success">{mutation.data.message}</Alert>
        <Link className="btn btn-primary" to="/login">
          Go to sign in
        </Link>
      </section>
    );
  }
  return (
    <section className="page-narrow panel stack" aria-labelledby="register-title">
      <h1 id="register-title">Create an account</h1>
      <form
        className="form"
        noValidate
        onSubmit={(e) => {
          void form.handleSubmit((v) => {
            mutation.mutate(v);
          })(e);
        }}
      >
        <Field
          label="Name"
          autoComplete="name"
          {...form.register('displayName')}
          error={form.formState.errors.displayName?.message}
        />
        <Field
          label="Email"
          type="email"
          autoComplete="email"
          {...form.register('email')}
          error={form.formState.errors.email?.message}
        />
        <Field
          label="Password"
          type="password"
          autoComplete="new-password"
          hint="At least 12 characters. A short phrase works well."
          {...form.register('password')}
          error={form.formState.errors.password?.message}
        />
        <ProblemAlert error={mutation.error} title="Could not create the account" />
        <Button type="submit" busy={mutation.isPending}>
          Create account
        </Button>
      </form>
      <p className="muted">
        Already registered? <Link to="/login">Sign in</Link>
      </p>
    </section>
  );
}

export function VerifyEmailPage() {
  const [params] = useSearchParams();
  const token = params.get('token') ?? '';
  const { status, reload } = useAuth();
  const mutation = useMutation({
    mutationFn: auth.verifyEmail,
    onSuccess: () => {
      if (status === 'authenticated') void reload();
    },
  });
  const started = useRef(false);
  useEffect(() => {
    // Exactly one attempt per page load (StrictMode runs effects twice in development).
    if (token && !started.current) {
      started.current = true;
      mutation.mutate(token);
    }
  }, [token, mutation]);
  return (
    <section className="page-narrow panel stack">
      <h1>Email verification</h1>
      {!token ? (
        <Alert tone="warning">This link is incomplete. Open the link from your email again.</Alert>
      ) : null}
      {mutation.isPending ? <Spinner label="Verifying" /> : null}
      {mutation.isSuccess ? (
        <>
          <Alert tone="success" title="Your email address is verified">
            You can now book spaces.
          </Alert>
          <Link className="btn btn-primary" to="/">
            Find a space
          </Link>
        </>
      ) : null}
      <ProblemAlert error={mutation.error} title="Verification failed" />
    </section>
  );
}

export function ForgotPasswordPage() {
  const form = useForm<z.infer<typeof emailSchema>>({ resolver: zodResolver(emailSchema) });
  const mutation = useMutation({
    mutationFn: (v: z.infer<typeof emailSchema>) => auth.forgotPassword(v.email),
  });
  return (
    <section className="page-narrow panel stack" aria-labelledby="forgot-title">
      <h1 id="forgot-title">Reset your password</h1>
      {mutation.isSuccess ? (
        <Alert tone="success">
          If an account exists for that address, a reset link is on its way. It expires in one hour.
        </Alert>
      ) : (
        <form
          className="form"
          noValidate
          onSubmit={(e) => {
            void form.handleSubmit((v) => {
              mutation.mutate(v);
            })(e);
          }}
        >
          <Field
            label="Email"
            type="email"
            autoComplete="email"
            {...form.register('email')}
            error={form.formState.errors.email?.message}
          />
          <ProblemAlert error={mutation.error} />
          <Button type="submit" busy={mutation.isPending}>
            Send reset link
          </Button>
        </form>
      )}
      <p className="muted">
        <Link to="/login">Back to sign in</Link>
      </p>
    </section>
  );
}

export function ResetPasswordPage() {
  const [params] = useSearchParams();
  const token = params.get('token') ?? '';
  const form = useForm<z.infer<typeof resetSchema>>({ resolver: zodResolver(resetSchema) });
  const mutation = useMutation({
    mutationFn: (v: z.infer<typeof resetSchema>) => auth.resetPassword(token, v.password),
  });
  return (
    <section className="page-narrow panel stack" aria-labelledby="reset-title">
      <h1 id="reset-title">Choose a new password</h1>
      {mutation.isSuccess ? (
        <>
          <Alert tone="success" title="Password changed">
            You were signed out everywhere. Sign in with the new password.
          </Alert>
          <Link className="btn btn-primary" to="/login">
            Sign in
          </Link>
        </>
      ) : (
        <form
          className="form"
          noValidate
          onSubmit={(e) => {
            void form.handleSubmit((v) => {
              mutation.mutate(v);
            })(e);
          }}
        >
          <Field
            label="New password"
            type="password"
            autoComplete="new-password"
            {...form.register('password')}
            error={form.formState.errors.password?.message}
          />
          <Field
            label="Repeat new password"
            type="password"
            autoComplete="new-password"
            {...form.register('confirm')}
            error={form.formState.errors.confirm?.message}
          />
          <ProblemAlert error={mutation.error} title="Could not reset the password" />
          <Button type="submit" busy={mutation.isPending} disabled={!token}>
            Set password
          </Button>
        </form>
      )}
    </section>
  );
}

/** Shown to signed-in users who have not verified their email yet (D-05). */
export function VerifyEmailBanner() {
  const { user } = useAuth();
  const [sent, setSent] = useState(false);
  const mutation = useMutation({
    mutationFn: auth.resendVerification,
    onSuccess: () => {
      setSent(true);
    },
  });
  if (!user || user.emailVerified) return null;
  return (
    <Alert tone="warning" title="Verify your email address to book">
      <p>
        We sent a link to {user.email}.{' '}
        {sent ? (
          'A new link is on its way.'
        ) : (
          <Button
            variant="ghost"
            busy={mutation.isPending}
            onClick={() => {
              mutation.mutate();
            }}
          >
            Send a new link
          </Button>
        )}
      </p>
    </Alert>
  );
}
