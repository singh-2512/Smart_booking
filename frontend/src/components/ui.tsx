import {
  useEffect,
  useId,
  useRef,
  type ButtonHTMLAttributes,
  type InputHTMLAttributes,
  type ReactNode,
  type SelectHTMLAttributes,
} from 'react';
import { ApiError } from '../api/client.ts';
import type { BookingStatus, SlotStatus, WaitlistStatus } from '../api/types.ts';
import { BOOKING_LABEL, SLOT_LABEL, WAITLIST_LABEL } from './statusLabels.ts';

// ------------------------------------------------------------------ buttons & fields

type ButtonVariant = 'primary' | 'secondary' | 'danger' | 'ghost';

export function Button({
  variant = 'primary',
  busy = false,
  className,
  children,
  disabled,
  ...rest
}: ButtonHTMLAttributes<HTMLButtonElement> & { variant?: ButtonVariant; busy?: boolean }) {
  return (
    <button
      type="button"
      {...rest}
      className={`btn btn-${variant}${className ? ` ${className}` : ''}`}
      disabled={disabled === true || busy}
      aria-busy={busy || undefined}
    >
      {busy ? <span className="btn-spinner" aria-hidden="true" /> : null}
      {children}
    </button>
  );
}

interface FieldProps extends InputHTMLAttributes<HTMLInputElement> {
  label: string;
  hint?: string;
  error?: string | undefined;
}

export function Field({ label, hint, error, id, ...input }: FieldProps) {
  const generated = useId();
  const inputId = id ?? generated;
  const hintId = hint ? `${inputId}-hint` : undefined;
  const errorId = error ? `${inputId}-error` : undefined;
  const describedBy = [hintId, errorId].filter(Boolean).join(' ') || undefined;
  return (
    <div className={`field${error ? ' field-invalid' : ''}`}>
      <label htmlFor={inputId}>{label}</label>
      <input
        id={inputId}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy}
        {...input}
      />
      {hint ? (
        <p id={hintId} className="field-hint">
          {hint}
        </p>
      ) : null}
      {error ? (
        <p id={errorId} className="field-error">
          {error}
        </p>
      ) : null}
    </div>
  );
}

interface SelectProps extends SelectHTMLAttributes<HTMLSelectElement> {
  label: string;
  options: { value: string; label: string }[];
  error?: string | undefined;
}

export function Select({ label, options, error, id, ...select }: SelectProps) {
  const generated = useId();
  const selectId = id ?? generated;
  return (
    <div className={`field${error ? ' field-invalid' : ''}`}>
      <label htmlFor={selectId}>{label}</label>
      <select id={selectId} aria-invalid={error ? true : undefined} {...select}>
        {options.map((o) => (
          <option key={o.value} value={o.value}>
            {o.label}
          </option>
        ))}
      </select>
      {error ? <p className="field-error">{error}</p> : null}
    </div>
  );
}

// ------------------------------------------------------------------ feedback

type Tone = 'info' | 'success' | 'warning' | 'danger';

export function Alert({
  tone = 'info',
  title,
  children,
}: {
  tone?: Tone;
  title?: string;
  children?: ReactNode;
}) {
  return (
    <div
      className={`alert alert-${tone}`}
      role={tone === 'danger' || tone === 'warning' ? 'alert' : 'status'}
    >
      {title ? <p className="alert-title">{title}</p> : null}
      {children}
    </div>
  );
}

const REASON_TEXT: Record<string, string> = {
  INVALID_INTERVAL: 'The end time must be after the start time.',
  RESOURCE_INACTIVE: 'This space is currently not bookable.',
  IN_PAST: 'That time has already started.',
  BEYOND_HORIZON: 'That date is further ahead than bookings are open.',
  OFF_GRID: 'Times must line up with the booking grid.',
  TOO_SHORT: 'The booking is shorter than the minimum length.',
  TOO_LONG: 'The booking is longer than the maximum length.',
  OUTSIDE_OPERATING_HOURS: 'The space is not open for the whole of that time.',
  BLACKOUT: 'The space is closed during that time.',
};

/** Renders an API error: detail, field errors, booking-window reasons and the reference id. */
export function ProblemAlert({ error, title }: { error: unknown; title?: string }) {
  if (!error) return null;
  if (!(error instanceof ApiError)) {
    return (
      <Alert tone="danger" title={title ?? 'Something went wrong'}>
        Please try again.
      </Alert>
    );
  }
  return (
    <Alert
      tone={error.status >= 500 || error.status === 0 ? 'danger' : 'warning'}
      title={title ?? error.title}
    >
      <p>{error.message}</p>
      {error.reasons.length > 0 ? (
        <ul>
          {error.reasons.map((r) => (
            <li key={r}>{REASON_TEXT[r] ?? r}</li>
          ))}
        </ul>
      ) : null}
      {error.violations.length > 0 ? (
        <ul>
          {error.violations.map((v) => (
            <li key={v}>{v}</li>
          ))}
        </ul>
      ) : null}
      {error.fieldErrors.length > 0 ? (
        <ul>
          {error.fieldErrors.map((f) => (
            <li key={`${f.field}-${f.message}`}>
              <strong>{f.field}</strong> {f.message}
            </li>
          ))}
        </ul>
      ) : null}
      {error.correlationId && error.status >= 500 ? (
        <p className="alert-meta">Reference: {error.correlationId}</p>
      ) : null}
    </Alert>
  );
}

export function Spinner({ label = 'Loading' }: { label?: string }) {
  return (
    <div className="spinner" role="status">
      <span className="spinner-mark" aria-hidden="true" />
      <span>{label}…</span>
    </div>
  );
}

export function EmptyState({ title, children }: { title: string; children?: ReactNode }) {
  return (
    <div className="empty-state">
      <p className="empty-state-title">{title}</p>
      {children}
    </div>
  );
}

/**
 * Horizontally scrollable wrapper for wide tables on narrow screens. It is a labelled, focusable
 * region so keyboard users can scroll it too (WCAG 2.1.1).
 */
export function TableScroll({ label, children }: { label: string; children: ReactNode }) {
  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- scrollable region must be focusable
    <div className="table-wrap" role="region" aria-label={label} tabIndex={0}>
      {children}
    </div>
  );
}

// ------------------------------------------------------------------ status badges

/** Status is always conveyed by text as well as colour (Part B2, WCAG 1.4.1). */
export function StatusBadge({ status }: { status: BookingStatus | WaitlistStatus | SlotStatus }) {
  const label =
    (BOOKING_LABEL as Record<string, string>)[status] ??
    (WAITLIST_LABEL as Record<string, string>)[status] ??
    SLOT_LABEL[status as SlotStatus];
  return <span className={`badge badge-${status.toLowerCase()}`}>{label}</span>;
}

// ------------------------------------------------------------------ dialog & pagination

/** Native <dialog>: focus trapping, Escape to close and inert background come from the browser. */
export function ConfirmDialog({
  open,
  title,
  children,
  confirmLabel,
  tone = 'danger',
  busy = false,
  onConfirm,
  onClose,
}: {
  open: boolean;
  title: string;
  children: ReactNode;
  confirmLabel: string;
  tone?: 'danger' | 'primary';
  busy?: boolean;
  onConfirm: () => void;
  onClose: () => void;
}) {
  const ref = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  useEffect(() => {
    const dialog = ref.current;
    if (!dialog) return;
    if (open && !dialog.open) dialog.showModal();
    if (!open && dialog.open) dialog.close();
  }, [open]);
  return (
    <dialog ref={ref} className="dialog" aria-labelledby={titleId} onClose={onClose}>
      <h2 id={titleId}>{title}</h2>
      <div className="dialog-body">{children}</div>
      <div className="dialog-actions">
        <Button variant="secondary" onClick={onClose}>
          Keep it
        </Button>
        <Button variant={tone} busy={busy} onClick={onConfirm}>
          {confirmLabel}
        </Button>
      </div>
    </dialog>
  );
}

export function Pagination({
  page,
  totalPages,
  onChange,
}: {
  page: number;
  totalPages: number;
  onChange: (page: number) => void;
}) {
  if (totalPages <= 1) return null;
  return (
    <nav className="pagination" aria-label="Pagination">
      <Button
        variant="secondary"
        disabled={page === 0}
        onClick={() => {
          onChange(page - 1);
        }}
      >
        Previous
      </Button>
      <span>
        Page {page + 1} of {totalPages}
      </span>
      <Button
        variant="secondary"
        disabled={page + 1 >= totalPages}
        onClick={() => {
          onChange(page + 1);
        }}
      >
        Next
      </Button>
    </nav>
  );
}
