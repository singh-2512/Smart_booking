import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { newIdempotencyKey } from '../../api/client.ts';
import { bookings, resources, waitlist } from '../../api/endpoints.ts';
import type { Slot } from '../../api/types.ts';
import {
  addDays,
  formatDate,
  formatRange,
  formatTime,
  minutesBetween,
  todayIn,
  viewerEquivalent,
  zoneLabel,
} from '../../app/time.ts';
import { useAuth } from '../../auth/useAuth.ts';
import { VerifyEmailBanner } from '../../auth/AuthPages.tsx';
import { slotLabel } from '../../components/statusLabels.ts';
import { Alert, Button, EmptyState, ProblemAlert, Spinner } from '../../components/ui.tsx';
import { TYPE_LABEL } from '../resources/labels.ts';
import { classify, nextSelection, rangeOf, type Selection } from './selection.ts';

/**
 * Availability and booking (Part B3 screen 2, UI-03/04/05). The timeline shows one local day
 * of the resource; times are in the resource's zone with the zone named. Availability is
 * refetched on focus and every 30 s and never trusted: the hold request decides (UI-14).
 */
export function ResourceDetailPage() {
  const { id = '' } = useParams();
  const { user } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const resourceQuery = useQuery({ queryKey: ['resource', id], queryFn: () => resources.get(id) });
  const zone = resourceQuery.data?.timezone;
  const [date, setDate] = useState<string | null>(null);
  const day = date ?? (zone ? todayIn(zone) : null);
  const [selection, setSelection] = useState<Selection | null>(null);
  // One key per hold attempt, reused if the user retries the same attempt after a network error.
  const holdKey = useRef<{ range: string; key: string } | null>(null);

  const availability = useQuery({
    queryKey: ['availability', id, day],
    queryFn: () => resources.availability(id, day ?? ''),
    enabled: Boolean(day),
    staleTime: 0,
    refetchInterval: 30_000,
    refetchOnWindowFocus: true,
  });
  const slots: Slot[] = useMemo(() => availability.data?.days[0]?.slots ?? [], [availability.data]);
  const kind = classify(slots, selection);
  const range = selection ? rangeOf(slots, selection) : null;

  const hold = useMutation({
    mutationFn: () => {
      if (!range) throw new Error('No range selected');
      const rangeId = `${range.start}/${range.end}`;
      if (holdKey.current?.range !== rangeId)
        holdKey.current = { range: rangeId, key: newIdempotencyKey() };
      return bookings.hold(
        { resourceId: id, startAt: range.start, endAt: range.end },
        holdKey.current.key,
      );
    },
    onSuccess: (booking) => {
      holdKey.current = null;
      void queryClient.invalidateQueries({ queryKey: ['bookings'] });
      void navigate(`/bookings/${booking.id}`);
    },
    onError: () => {
      void availability.refetch();
    },
  });
  const join = useMutation({
    mutationFn: () => {
      if (!range) throw new Error('No range selected');
      return waitlist.join({ resourceId: id, startAt: range.start, endAt: range.end });
    },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ['waitlist'] });
      void navigate('/waitlist');
    },
  });

  if (resourceQuery.isPending) return <Spinner label="Loading space" />;
  if (resourceQuery.error)
    return <ProblemAlert error={resourceQuery.error} title="Space not available" />;
  const resource = resourceQuery.data;

  const changeDay = (next: string) => {
    setDate(next);
    setSelection(null);
    hold.reset();
    join.reset();
  };
  const today = todayIn(resource.timezone);
  const firstSlot = slots[0];
  const lengthMinutes = range ? minutesBetween(range.start, range.end) : 0;
  const tooShort = range !== null && lengthMinutes < resource.policy.minBookingMinutes;
  const tooLong = range !== null && lengthMinutes > resource.policy.maxBookingMinutes;
  const verified = user?.emailVerified === true;

  return (
    <section className="stack" aria-labelledby="resource-title">
      <VerifyEmailBanner />
      <p className="muted">
        <Link to="/">← All spaces</Link>
      </p>
      <header className="page-header">
        <div>
          <h1 id="resource-title">{resource.name}</h1>
          <p>
            {TYPE_LABEL[resource.type]} · {resource.location} · up to {resource.capacity} people
          </p>
        </div>
      </header>
      {resource.photoUrl ? (
        <img
          className="resource-photo"
          src={resource.photoUrl}
          alt={`${resource.name}, ${resource.location}`}
          width={960}
          height={540}
          decoding="async"
        />
      ) : null}

      <div className="split">
        <div className="panel stack">
          <div className="day-nav" role="group" aria-label="Choose a day">
            <Button
              variant="secondary"
              disabled={day === today}
              onClick={() => {
                changeDay(addDays(day ?? today, -1));
              }}
              aria-label="Previous day"
            >
              ←
            </Button>
            <input
              type="date"
              aria-label="Date"
              value={day ?? ''}
              min={today}
              max={addDays(today, resource.policy.bookingHorizonDays)}
              onChange={(e) => {
                if (e.target.value) changeDay(e.target.value);
              }}
            />
            <Button
              variant="secondary"
              onClick={() => {
                changeDay(addDays(day ?? today, 1));
              }}
              aria-label="Next day"
            >
              →
            </Button>
            {day !== today ? (
              <Button
                variant="ghost"
                onClick={() => {
                  changeDay(today);
                }}
              >
                Today
              </Button>
            ) : null}
          </div>
          <p className="muted">
            Times in {resource.timezone}
            {firstSlot ? ` (${zoneLabel(firstSlot.start, resource.timezone)})` : ''}. Select a start
            slot, then an end slot.
          </p>
          <ul className="legend" aria-label="Legend">
            {(['AVAILABLE', 'HELD', 'BOOKED', 'BLACKOUT', 'UNAVAILABLE'] as const).map((s) => (
              <li key={s}>
                <span className={`slot-swatch slot-${s.toLowerCase()}`} aria-hidden="true" />{' '}
                {slotLabel(s)}
              </li>
            ))}
          </ul>

          {availability.isPending ? <Spinner label="Loading availability" /> : null}
          <ProblemAlert error={availability.error} title="Could not load availability" />
          {availability.data && slots.length === 0 ? (
            <EmptyState title="Closed on this day">
              {day ? formatDateOnly(day) : ''} has no opening hours.
            </EmptyState>
          ) : null}
          {slots.length > 0 ? (
            <ol className="timeline" aria-label={`Slots on ${day ?? ''}`}>
              {slots.map((slot, index) => {
                const selected =
                  selection !== null &&
                  index >= selection.startIndex &&
                  index <= selection.endIndex;
                const selectable = slot.status !== 'UNAVAILABLE' && slot.status !== 'BLACKOUT';
                return (
                  <li key={slot.start}>
                    <button
                      type="button"
                      className={`slot slot-${slot.status.toLowerCase()}${selected ? ' slot-selected' : ''}`}
                      disabled={!selectable}
                      aria-pressed={selected}
                      aria-label={`${formatTime(slot.start, resource.timezone)} to ${formatTime(slot.end, resource.timezone)}, ${slotLabel(slot.status)}`}
                      onClick={() => {
                        setSelection(nextSelection(selection, index));
                        hold.reset();
                        join.reset();
                      }}
                    >
                      <span className="slot-time">{formatTime(slot.start, resource.timezone)}</span>
                      <span className="slot-state">{slotLabel(slot.status)}</span>
                    </button>
                  </li>
                );
              })}
            </ol>
          ) : null}
        </div>

        <aside className="panel stack booking-panel" aria-labelledby="booking-panel-title">
          <h2 id="booking-panel-title">Your selection</h2>
          {!range ? <p className="muted">No time selected yet.</p> : null}
          {range ? (
            <>
              <p className="selection-range">
                {formatRange(range.start, range.end, resource.timezone)}
              </p>
              {viewerEquivalent(range.start, range.end, resource.timezone) ? (
                <p className="muted">
                  {viewerEquivalent(range.start, range.end, resource.timezone)}
                </p>
              ) : null}
              <p className="muted">{lengthMinutes} minutes</p>
            </>
          ) : null}
          {tooShort ? (
            <Alert tone="warning">
              The minimum booking is {resource.policy.minBookingMinutes} minutes. Select a later end
              slot.
            </Alert>
          ) : null}
          {tooLong ? (
            <Alert tone="warning">
              The maximum booking is {resource.policy.maxBookingMinutes} minutes.
            </Alert>
          ) : null}
          {range && kind === 'invalid' ? (
            <Alert tone="warning">
              This range includes closed or past time. Choose consecutive open slots.
            </Alert>
          ) : null}

          {kind === 'bookable' && !tooShort && !tooLong ? (
            <Button
              busy={hold.isPending}
              disabled={!verified}
              onClick={() => {
                hold.mutate();
              }}
            >
              Hold this time for {resource.policy.holdMinutes} minutes
            </Button>
          ) : null}
          {kind === 'waitlist' && !tooShort && !tooLong ? (
            <>
              <p className="muted">Part of this time is held or booked by someone else.</p>
              <Button
                variant="secondary"
                busy={join.isPending}
                disabled={!verified}
                onClick={() => {
                  join.mutate();
                }}
              >
                Join the waitlist for this time
              </Button>
            </>
          ) : null}
          <ProblemAlert error={hold.error} title={holdErrorTitle(hold.error)} />
          <ProblemAlert error={join.error} title="Could not join the waitlist" />

          <dl className="policy-list">
            <div>
              <dt>Booking grid</dt>
              <dd>{resource.policy.slotMinutes} minutes</dd>
            </div>
            <div>
              <dt>Length</dt>
              <dd>
                {resource.policy.minBookingMinutes}–{resource.policy.maxBookingMinutes} minutes
              </dd>
            </div>
            <div>
              <dt>Cancellation</dt>
              <dd>
                {resource.policy.cancellationCutoffMinutes === 0
                  ? 'Any time before the start'
                  : `Up to ${String(resource.policy.cancellationCutoffMinutes)} minutes before the start`}
              </dd>
            </div>
          </dl>
          {resource.description ? <p>{resource.description}</p> : null}
        </aside>
      </div>
    </section>
  );
}

function formatDateOnly(date: string): string {
  return formatDate(`${date}T12:00:00Z`, 'UTC');
}

function holdErrorTitle(error: unknown): string {
  if (
    error &&
    typeof error === 'object' &&
    'type' in error &&
    error.type === '/problems/booking-conflict'
  ) {
    return 'Someone else just took this time';
  }
  return 'Could not hold this time';
}
