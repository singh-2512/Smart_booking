import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { bookings } from '../../api/endpoints.ts';
import type { Booking } from '../../api/types.ts';
import { countdown, formatRange, viewerEquivalent } from '../../app/time.ts';
import { useNow } from '../../app/useNow.ts';
import {
  Alert,
  Button,
  ConfirmDialog,
  EmptyState,
  Pagination,
  ProblemAlert,
  Spinner,
  StatusBadge,
  TableScroll,
} from '../../components/ui.tsx';

/** Booking confirmation and details (Part B3 screen 3, UI-05/06). */
export function BookingPage() {
  const { id = '' } = useParams();
  const queryClient = useQueryClient();
  const query = useQuery({ queryKey: ['bookings', id], queryFn: () => bookings.get(id) });
  const held = query.data?.status === 'HELD';
  const now = useNow(held);
  const [confirmCancel, setConfirmCancel] = useState(false);

  const onChange = (booking: Booking) => {
    queryClient.setQueryData(['bookings', id], booking);
    void queryClient.invalidateQueries({ queryKey: ['bookings'] });
  };
  const confirm = useMutation({ mutationFn: () => bookings.confirm(id), onSuccess: onChange });
  const cancel = useMutation({
    mutationFn: () => bookings.cancel(id),
    onSuccess: (b) => {
      onChange(b);
      setConfirmCancel(false);
    },
  });

  if (query.isPending) return <Spinner label="Loading booking" />;
  if (query.error) return <ProblemAlert error={query.error} title="Booking not found" />;
  const booking = query.data;
  const zone = booking.resource.timezone;
  const expired =
    held && booking.holdExpiresAt !== null && countdown(booking.holdExpiresAt, now) === 'expired';
  const local = viewerEquivalent(booking.startAt, booking.endAt, zone);

  return (
    <section className="page-narrow panel stack" aria-labelledby="booking-title">
      <p className="muted">
        <Link to="/bookings">← My bookings</Link>
      </p>
      <header className="row" style={{ justifyContent: 'space-between' }}>
        <h1 id="booking-title">{booking.resource.name}</h1>
        <StatusBadge status={booking.status} />
      </header>
      <dl className="summary">
        <div>
          <dt>When</dt>
          <dd>
            {formatRange(booking.startAt, booking.endAt, zone)}
            {local ? <span className="muted"> · {local}</span> : null}
          </dd>
        </div>
        <div>
          <dt>Where</dt>
          <dd>{booking.resource.location}</dd>
        </div>
        <div>
          <dt>Reference</dt>
          <dd className="mono">{booking.id}</dd>
        </div>
      </dl>

      {held && booking.holdExpiresAt && !expired ? (
        <Alert tone="warning" title="Held for you — not booked yet">
          <p aria-live="polite">
            Confirm within {countdown(booking.holdExpiresAt, now)} or the time is released.
          </p>
        </Alert>
      ) : null}
      {expired ? (
        <Alert tone="danger" title="This hold has expired">
          The time was released. Choose a slot again.
        </Alert>
      ) : null}
      {booking.status === 'CONFIRMED' ? (
        <Alert tone="success" title="Booked">
          A confirmation email is on its way.
        </Alert>
      ) : null}
      {booking.status === 'CANCELLED' ? (
        <Alert tone="info" title="Cancelled">
          This booking was cancelled.
        </Alert>
      ) : null}
      {booking.status === 'EXPIRED' ? (
        <Alert tone="info" title="Expired">
          This hold expired before it was confirmed.
        </Alert>
      ) : null}
      <ProblemAlert error={confirm.error} title="Could not confirm" />
      <ProblemAlert error={cancel.error} title="Could not cancel" />

      <div className="row">
        {held && !expired ? (
          <Button
            busy={confirm.isPending}
            onClick={() => {
              confirm.mutate();
            }}
          >
            Confirm booking
          </Button>
        ) : null}
        {booking.status === 'HELD' || booking.status === 'CONFIRMED' ? (
          <Button
            variant="secondary"
            onClick={() => {
              setConfirmCancel(true);
            }}
          >
            {held ? 'Release hold' : 'Cancel booking'}
          </Button>
        ) : null}
        {expired || booking.status === 'CANCELLED' || booking.status === 'EXPIRED' ? (
          <Link className="btn btn-secondary" to={`/resources/${booking.resource.id}`}>
            Choose another time
          </Link>
        ) : null}
      </div>

      <ConfirmDialog
        open={confirmCancel}
        title={held ? 'Release this hold?' : 'Cancel this booking?'}
        confirmLabel={held ? 'Release' : 'Cancel booking'}
        busy={cancel.isPending}
        onConfirm={() => {
          cancel.mutate();
        }}
        onClose={() => {
          setConfirmCancel(false);
        }}
      >
        <p>{formatRange(booking.startAt, booking.endAt, zone)}</p>
        <p className="muted">The time becomes available to others immediately.</p>
      </ConfirmDialog>
    </section>
  );
}

/** Upcoming and past bookings with cancellation (Part B3 screen 4, UI-06/07). */
export function MyBookingsPage() {
  const [when, setWhen] = useState<'upcoming' | 'past'>('upcoming');
  const [page, setPage] = useState(0);
  const [toCancel, setToCancel] = useState<Booking | null>(null);
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: ['bookings', 'mine', when, page],
    queryFn: () => bookings.mine(when, page),
    placeholderData: keepPreviousData,
  });
  const cancel = useMutation({
    mutationFn: (id: string) => bookings.cancel(id),
    onSuccess: () => {
      setToCancel(null);
      void queryClient.invalidateQueries({ queryKey: ['bookings'] });
    },
  });

  return (
    <section className="stack" aria-labelledby="mine-title">
      <header className="page-header">
        <h1 id="mine-title">My bookings</h1>
      </header>
      <div className="tabs" role="tablist" aria-label="Booking period">
        {(['upcoming', 'past'] as const).map((w) => (
          <button
            key={w}
            type="button"
            role="tab"
            aria-selected={when === w}
            className={`tab${when === w ? ' tab-active' : ''}`}
            onClick={() => {
              setWhen(w);
              setPage(0);
            }}
          >
            {w === 'upcoming' ? 'Upcoming' : 'Past'}
          </button>
        ))}
      </div>
      {query.isPending ? <Spinner label="Loading bookings" /> : null}
      <ProblemAlert error={query.error} title="Could not load bookings" />
      {query.data?.items.length === 0 ? (
        <EmptyState title={when === 'upcoming' ? 'No upcoming bookings' : 'No past bookings'}>
          {when === 'upcoming' ? <Link to="/">Find a space to book</Link> : null}
        </EmptyState>
      ) : null}
      {query.data?.items.length ? (
        <TableScroll label="My bookings table">
          <table className="data">
            <thead>
              <tr>
                <th scope="col">Space</th>
                <th scope="col">When</th>
                <th scope="col">Status</th>
                <th scope="col">
                  <span className="visually-hidden">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {query.data.items.map((b) => (
                <tr key={b.id}>
                  <td>
                    <Link to={`/bookings/${b.id}`}>{b.resource.name}</Link>
                    <div className="muted">{b.resource.location}</div>
                  </td>
                  <td>{formatRange(b.startAt, b.endAt, b.resource.timezone)}</td>
                  <td>
                    <StatusBadge status={b.status} />
                  </td>
                  <td>
                    {when === 'upcoming' && (b.status === 'HELD' || b.status === 'CONFIRMED') ? (
                      <Button
                        variant="ghost"
                        onClick={() => {
                          setToCancel(b);
                        }}
                        aria-label={`Cancel ${b.resource.name}`}
                      >
                        Cancel
                      </Button>
                    ) : null}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableScroll>
      ) : null}
      {query.data ? (
        <Pagination page={query.data.page} totalPages={query.data.totalPages} onChange={setPage} />
      ) : null}
      <ProblemAlert error={cancel.error} title="Could not cancel" />
      <ConfirmDialog
        open={toCancel !== null}
        title="Cancel this booking?"
        confirmLabel="Cancel booking"
        busy={cancel.isPending}
        onConfirm={() => {
          if (toCancel) cancel.mutate(toCancel.id);
        }}
        onClose={() => {
          setToCancel(null);
        }}
      >
        {toCancel ? (
          <p>
            {toCancel.resource.name} ·{' '}
            {formatRange(toCancel.startAt, toCancel.endAt, toCancel.resource.timezone)}
          </p>
        ) : null}
      </ConfirmDialog>
    </section>
  );
}
