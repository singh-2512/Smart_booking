import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link, useNavigate } from 'react-router';
import { waitlist } from '../../api/endpoints.ts';
import { countdown, formatRange } from '../../app/time.ts';
import {
  Alert,
  Button,
  EmptyState,
  ProblemAlert,
  Spinner,
  StatusBadge,
} from '../../components/ui.tsx';
import { useNow } from '../../app/useNow.ts';

/** Waitlist entries and offers (Part B3 screen 5, UI-08). */
export function WaitlistPage() {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const query = useQuery({
    queryKey: ['waitlist'],
    queryFn: () => waitlist.mine(),
    refetchInterval: 30_000,
  });
  const hasOffer = query.data?.items.some((e) => e.status === 'OFFERED') ?? false;
  const now = useNow(hasOffer);
  const refresh = () => {
    void queryClient.invalidateQueries({ queryKey: ['waitlist'] });
    void queryClient.invalidateQueries({ queryKey: ['bookings'] });
  };
  const accept = useMutation({
    mutationFn: waitlist.accept,
    onSuccess: (booking) => {
      refresh();
      void navigate(`/bookings/${booking.id}`);
    },
  });
  const decline = useMutation({ mutationFn: waitlist.decline, onSuccess: refresh });
  const leave = useMutation({ mutationFn: waitlist.leave, onSuccess: refresh });

  return (
    <section className="stack" aria-labelledby="waitlist-title">
      <header className="page-header">
        <div>
          <h1 id="waitlist-title">Waitlist</h1>
          <p>
            When a time you are waiting for frees up, it is held for you and offered here first.
          </p>
        </div>
      </header>
      {query.isPending ? <Spinner label="Loading waitlist" /> : null}
      <ProblemAlert error={query.error} title="Could not load the waitlist" />
      <ProblemAlert error={accept.error} title="Could not accept the offer" />
      <ProblemAlert error={decline.error ?? leave.error} />
      {query.data?.items.length === 0 ? (
        <EmptyState title="You are not waiting for anything">
          Open a space and select a taken time to join its waitlist.{' '}
          <Link to="/">Find a space</Link>
        </EmptyState>
      ) : null}
      <ul className="entry-list">
        {query.data?.items.map((e) => (
          <li key={e.id} className="panel entry">
            <div className="row" style={{ justifyContent: 'space-between' }}>
              <div>
                <h2 className="entry-title">{e.resourceName}</h2>
                <p className="muted">{formatRange(e.startAt, e.endAt, e.timezone)}</p>
              </div>
              <StatusBadge status={e.status} />
            </div>
            {e.status === 'OFFERED' && e.offerExpiresAt ? (
              <Alert tone="warning" title="This time is being held for you">
                <p aria-live="polite">
                  Accept within {countdown(e.offerExpiresAt, now)} or it goes to the next person.
                </p>
              </Alert>
            ) : null}
            <div className="row">
              {e.status === 'OFFERED' ? (
                <>
                  <Button
                    busy={accept.isPending && accept.variables === e.id}
                    onClick={() => {
                      accept.mutate(e.id);
                    }}
                  >
                    Accept and book
                  </Button>
                  <Button
                    variant="secondary"
                    busy={decline.isPending && decline.variables === e.id}
                    onClick={() => {
                      decline.mutate(e.id);
                    }}
                  >
                    Decline
                  </Button>
                </>
              ) : null}
              {e.status === 'WAITING' ? (
                <Button
                  variant="secondary"
                  busy={leave.isPending && leave.variables === e.id}
                  onClick={() => {
                    leave.mutate(e.id);
                  }}
                >
                  Leave waitlist
                </Button>
              ) : null}
            </div>
          </li>
        ))}
      </ul>
    </section>
  );
}
