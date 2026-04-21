import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { admin } from '../../api/endpoints.ts';
import type { AdminBookingRow, ResourceDetail } from '../../api/types.ts';
import { formatRange, todayIn } from '../../app/time.ts';
import {
  Alert,
  Button,
  ConfirmDialog,
  EmptyState,
  Field,
  Pagination,
  ProblemAlert,
  Select,
  Spinner,
  StatusBadge,
  TableScroll,
} from '../../components/ui.tsx';
import { TYPE_LABEL } from '../resources/labels.ts';
import { ResourceForm } from './ResourceForm.tsx';
import { emptyResource, fromDetail } from './resourceFormValues.ts';

function AdminNav() {
  return (
    <nav aria-label="Administration" className="tabs">
      <Link className="tab" to="/admin/resources">
        Resources
      </Link>
      <Link className="tab" to="/admin/bookings">
        Bookings
      </Link>
      <Link className="tab" to="/admin/audit">
        Audit log
      </Link>
    </nav>
  );
}

/** Resource management table (Part B3 screen 6, UI-09). */
export function AdminResourcesPage() {
  const [q, setQ] = useState('');
  const [page, setPage] = useState(0);
  const query = useQuery({
    queryKey: ['admin', 'resources', q, page],
    queryFn: () => admin.resources(q, page),
    placeholderData: keepPreviousData,
  });
  return (
    <section className="stack" aria-labelledby="admin-resources-title">
      <AdminNav />
      <header className="page-header">
        <h1 id="admin-resources-title">Resources</h1>
        <Link className="btn btn-primary" to="/admin/resources/new">
          New resource
        </Link>
      </header>
      <div className="row">
        <Field
          label="Search"
          type="search"
          value={q}
          onChange={(e) => {
            setQ(e.target.value);
            setPage(0);
          }}
        />
      </div>
      {query.isPending ? <Spinner /> : null}
      <ProblemAlert error={query.error} />
      {query.data?.items.length === 0 ? <EmptyState title="No resources" /> : null}
      {query.data?.items.length ? (
        <TableScroll label="Resources table">
          <table className="data">
            <thead>
              <tr>
                <th scope="col">Name</th>
                <th scope="col">Type</th>
                <th scope="col">Location</th>
                <th scope="col">Capacity</th>
                <th scope="col">Time zone</th>
                <th scope="col">Status</th>
              </tr>
            </thead>
            <tbody>
              {query.data.items.map((r) => (
                <tr key={r.id}>
                  <td>
                    <Link to={`/admin/resources/${r.id}`}>{r.name}</Link>
                  </td>
                  <td>{TYPE_LABEL[r.type]}</td>
                  <td>{r.location}</td>
                  <td>{r.capacity}</td>
                  <td>{r.timezone}</td>
                  <td>{r.active ? 'Active' : 'Disabled'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableScroll>
      ) : null}
      {query.data ? (
        <Pagination page={query.data.page} totalPages={query.data.totalPages} onChange={setPage} />
      ) : null}
    </section>
  );
}

export function AdminResourceEditPage() {
  const { id } = useParams();
  const isNew = !id;
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: ['admin', 'resource', id],
    queryFn: () => admin.resource(id ?? ''),
    enabled: !isNew,
  });
  const save = useMutation({
    mutationFn: (value: Parameters<typeof admin.createResource>[0]) =>
      isNew ? admin.createResource(value) : admin.updateResource(id, value),
    onSuccess: (saved) => {
      void queryClient.invalidateQueries({ queryKey: ['admin'] });
      void queryClient.invalidateQueries({ queryKey: ['resources'] });
      queryClient.setQueryData(['admin', 'resource', saved.id], saved);
      if (isNew) void navigate(`/admin/resources/${saved.id}`, { replace: true });
    },
  });
  const toggle = useMutation({
    mutationFn: (active: boolean) => admin.setActive(id ?? '', active),
    onSuccess: (saved) => {
      queryClient.setQueryData(['admin', 'resource', saved.id], saved);
    },
  });

  if (!isNew && query.isPending) return <Spinner label="Loading resource" />;
  if (!isNew && query.error) return <ProblemAlert error={query.error} />;
  const detail = query.data;

  return (
    <section className="stack" aria-labelledby="edit-title">
      <AdminNav />
      <header className="page-header">
        <h1 id="edit-title">{isNew ? 'New resource' : detail?.name}</h1>
        {detail ? (
          <Button
            variant={detail.active ? 'secondary' : 'primary'}
            busy={toggle.isPending}
            onClick={() => {
              toggle.mutate(!detail.active);
            }}
          >
            {detail.active ? 'Disable' : 'Enable'}
          </Button>
        ) : null}
      </header>
      {detail && !detail.active ? (
        <Alert tone="warning">
          Disabled: hidden from the catalogue and not bookable. Existing bookings are kept.
        </Alert>
      ) : null}
      {save.isSuccess ? <Alert tone="success">Saved.</Alert> : null}
      <div className="panel">
        <ResourceForm
          key={detail ? `${detail.id}-${String(detail.version)}` : 'new'}
          initial={detail ? fromDetail(detail) : emptyResource()}
          submitLabel={isNew ? 'Create resource' : 'Save changes'}
          busy={save.isPending}
          error={save.error}
          onSubmit={(v) => {
            save.mutate(v);
          }}
        />
      </div>
      {detail ? (
        <PhotoPanel
          detail={detail}
          onChange={(saved) => {
            queryClient.setQueryData(['admin', 'resource', saved.id], saved);
            void queryClient.invalidateQueries({ queryKey: ['resources'] });
            void queryClient.invalidateQueries({ queryKey: ['admin', 'resources'] });
          }}
        />
      ) : null}
      {detail ? <BlackoutsPanel resourceId={detail.id} timezone={detail.timezone} /> : null}
    </section>
  );
}

const PHOTO_TYPES = ['image/jpeg', 'image/png', 'image/webp'];
const MAX_PHOTO_BYTES = 2 * 1024 * 1024;

/**
 * The optional photograph (RES-12). Checked here for a fast answer; the server checks the type
 * from the file's bytes and the size again. Changing the photo does not change the resource's
 * version, so unsaved edits in the form above are kept.
 */
function PhotoPanel({
  detail,
  onChange,
}: {
  detail: ResourceDetail;
  onChange: (saved: ResourceDetail) => void;
}) {
  const [file, setFile] = useState<File | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [inputKey, setInputKey] = useState(0);
  const upload = useMutation({
    mutationFn: (f: File) => admin.uploadPhoto(detail.id, f),
    onSuccess: (saved) => {
      setFile(null);
      setInputKey((k) => k + 1);
      onChange(saved);
    },
  });
  const remove = useMutation({
    mutationFn: () => admin.removePhoto(detail.id),
    onSuccess: onChange,
  });
  return (
    <div className="panel stack">
      <h2>Photograph</h2>
      {detail.photoUrl ? (
        <img
          className="resource-photo-preview"
          src={detail.photoUrl}
          alt={`Current photograph of ${detail.name}`}
          width={320}
          height={180}
        />
      ) : (
        <p className="muted">No photograph. The catalogue shows the details only.</p>
      )}
      <form
        className="row"
        onSubmit={(e) => {
          e.preventDefault();
          if (file) upload.mutate(file);
        }}
      >
        <Field
          key={inputKey}
          label="Photo file"
          type="file"
          accept={PHOTO_TYPES.join(',')}
          hint="JPEG, PNG or WebP, up to 2 MB. Use a freely licensed photo and record its credit in CREDITS.md."
          onChange={(e) => {
            const chosen = e.target.files?.[0] ?? null;
            upload.reset();
            if (chosen && !PHOTO_TYPES.includes(chosen.type)) {
              setProblem('Choose a JPEG, PNG or WebP image.');
              setFile(null);
            } else if (chosen && chosen.size > MAX_PHOTO_BYTES) {
              setProblem('The photo must be 2 MB or smaller.');
              setFile(null);
            } else {
              setProblem(null);
              setFile(chosen);
            }
          }}
        />
        <Button type="submit" busy={upload.isPending} disabled={!file}>
          {detail.photoUrl ? 'Replace photo' : 'Upload photo'}
        </Button>
        {detail.photoUrl ? (
          <Button
            variant="ghost"
            busy={remove.isPending}
            onClick={() => {
              remove.mutate();
            }}
          >
            Remove photo
          </Button>
        ) : null}
      </form>
      {problem ? (
        <Alert tone="warning">{problem}</Alert>
      ) : (
        <ProblemAlert error={upload.error ?? remove.error} />
      )}
      {upload.isSuccess ? <Alert tone="success">Photo updated.</Alert> : null}
    </div>
  );
}

function BlackoutsPanel({ resourceId, timezone }: { resourceId: string; timezone: string }) {
  const queryClient = useQueryClient();
  // Fixed once per mount: a render must not read the clock (React purity rules).
  const [range] = useState(() => ({
    from: new Date().toISOString(),
    to: new Date(Date.now() + 365 * 24 * 3600 * 1000).toISOString(),
  }));
  const query = useQuery({
    queryKey: ['admin', 'blackouts', resourceId],
    queryFn: () => admin.blackouts(resourceId, range.from, range.to),
  });
  const [startsAt, setStartsAt] = useState('');
  const [endsAt, setEndsAt] = useState('');
  const [reason, setReason] = useState('');
  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['admin', 'blackouts', resourceId] });
  };
  const add = useMutation({
    // datetime-local has no zone: it is read in the browser's zone and sent as an instant.
    mutationFn: () =>
      admin.addBlackout(resourceId, {
        startsAt: new Date(startsAt).toISOString(),
        endsAt: new Date(endsAt).toISOString(),
        reason,
      }),
    onSuccess: () => {
      setReason('');
      invalidate();
    },
  });
  const remove = useMutation({
    mutationFn: (bid: string) => admin.deleteBlackout(resourceId, bid),
    onSuccess: invalidate,
  });
  return (
    <div className="panel stack">
      <h2>Closures</h2>
      <p className="muted">
        Enter times in your browser's time zone; they are shown below in the resource's zone (
        {timezone}).
      </p>
      <form
        className="row"
        onSubmit={(e) => {
          e.preventDefault();
          add.mutate();
        }}
      >
        <Field
          label="From"
          type="datetime-local"
          required
          value={startsAt}
          onChange={(e) => {
            setStartsAt(e.target.value);
          }}
        />
        <Field
          label="Until"
          type="datetime-local"
          required
          value={endsAt}
          onChange={(e) => {
            setEndsAt(e.target.value);
          }}
        />
        <Field
          label="Reason"
          value={reason}
          onChange={(e) => {
            setReason(e.target.value);
          }}
        />
        <Button type="submit" busy={add.isPending} disabled={!startsAt || !endsAt}>
          Add closure
        </Button>
      </form>
      <ProblemAlert error={add.error ?? remove.error} />
      {query.data?.length === 0 ? <p className="muted">No upcoming closures.</p> : null}
      <ul className="session-list">
        {query.data?.map((b) => (
          <li key={b.id}>
            <div>
              <strong>{formatRange(b.startsAt, b.endsAt, timezone)}</strong>
              <div className="muted">{b.reason || 'No reason given'}</div>
            </div>
            <Button
              variant="ghost"
              onClick={() => {
                remove.mutate(b.id);
              }}
            >
              Remove
            </Button>
          </li>
        ))}
      </ul>
    </div>
  );
}

/** Reservation oversight (UI-10). */
export function AdminBookingsPage() {
  const [status, setStatus] = useState('');
  const [page, setPage] = useState(0);
  const [toCancel, setToCancel] = useState<AdminBookingRow | null>(null);
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey: ['admin', 'bookings', status, page],
    queryFn: () => admin.bookings({ status, page }),
    placeholderData: keepPreviousData,
  });
  const cancel = useMutation({
    mutationFn: (id: string) => admin.cancelBooking(id),
    onSuccess: () => {
      setToCancel(null);
      void queryClient.invalidateQueries({ queryKey: ['admin', 'bookings'] });
    },
  });
  return (
    <section className="stack" aria-labelledby="admin-bookings-title">
      <AdminNav />
      <header className="page-header">
        <h1 id="admin-bookings-title">Bookings</h1>
      </header>
      <div className="row">
        <Select
          label="Status"
          value={status}
          onChange={(e) => {
            setStatus(e.target.value);
            setPage(0);
          }}
          options={[
            { value: '', label: 'All' },
            ...['HELD', 'CONFIRMED', 'CANCELLED', 'EXPIRED'].map((s) => ({
              value: s,
              label: s.toLowerCase(),
            })),
          ]}
        />
      </div>
      {query.isPending ? <Spinner /> : null}
      <ProblemAlert error={query.error ?? cancel.error} />
      {query.data?.items.length === 0 ? <EmptyState title="No bookings match" /> : null}
      {query.data?.items.length ? (
        <TableScroll label="Bookings table">
          <table className="data">
            <thead>
              <tr>
                <th scope="col">Resource</th>
                <th scope="col">When</th>
                <th scope="col">Booked by</th>
                <th scope="col">Status</th>
                <th scope="col">
                  <span className="visually-hidden">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {query.data.items.map((b) => (
                <tr key={b.id}>
                  <td>{b.resourceName}</td>
                  <td>{formatRange(b.startAt, b.endAt, b.resourceTimezone)}</td>
                  <td>
                    {b.userName}
                    <div className="muted">{b.userEmail}</div>
                  </td>
                  <td>
                    <StatusBadge status={b.status} />
                  </td>
                  <td>
                    {b.status === 'HELD' || b.status === 'CONFIRMED' ? (
                      <Button
                        variant="ghost"
                        onClick={() => {
                          setToCancel(b);
                        }}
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
      <ConfirmDialog
        open={toCancel !== null}
        title="Cancel this booking as an administrator?"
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
            {toCancel.resourceName} ·{' '}
            {formatRange(toCancel.startAt, toCancel.endAt, toCancel.resourceTimezone)} ·{' '}
            {toCancel.userEmail}
          </p>
        ) : null}
        <p className="muted">
          The cancellation cut-off does not apply to administrators. The action is audited.
        </p>
      </ConfirmDialog>
    </section>
  );
}

/** Audit log (UI-10, AUDIT). */
export function AdminAuditPage() {
  const [entityType, setEntityType] = useState('');
  const [action, setAction] = useState('');
  const [page, setPage] = useState(0);
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const query = useQuery({
    queryKey: ['admin', 'audit', entityType, action, page],
    queryFn: () => admin.audit({ entityType, action: action.trim().toUpperCase(), page }),
    placeholderData: keepPreviousData,
  });
  return (
    <section className="stack" aria-labelledby="audit-title">
      <AdminNav />
      <header className="page-header">
        <div>
          <h1 id="audit-title">Audit log</h1>
          <p>
            Times in your zone ({zone}). Today: {todayIn(zone)}.
          </p>
        </div>
      </header>
      <div className="row">
        <Select
          label="Entity"
          value={entityType}
          onChange={(e) => {
            setEntityType(e.target.value);
            setPage(0);
          }}
          options={[
            { value: '', label: 'All' },
            ...['booking', 'resource', 'waitlist', 'user', 'session'].map((t) => ({
              value: t,
              label: t,
            })),
          ]}
        />
        <Field
          label="Action"
          placeholder="e.g. BOOKING_CANCELLED"
          value={action}
          onChange={(e) => {
            setAction(e.target.value);
            setPage(0);
          }}
        />
      </div>
      {query.isPending ? <Spinner /> : null}
      <ProblemAlert error={query.error} />
      {query.data?.items.length === 0 ? <EmptyState title="No audit events match" /> : null}
      {query.data?.items.length ? (
        <TableScroll label="Audit events table">
          <table className="data">
            <thead>
              <tr>
                <th scope="col">Time</th>
                <th scope="col">Action</th>
                <th scope="col">Entity</th>
                <th scope="col">Actor</th>
                <th scope="col">Details</th>
              </tr>
            </thead>
            <tbody>
              {query.data.items.map((a) => (
                <tr key={a.id}>
                  <td className="nowrap">
                    {new Date(a.occurredAt).toLocaleString('en-GB', { timeZone: zone })}
                  </td>
                  <td className="mono">{a.action}</td>
                  <td>
                    {a.entityType}
                    <div className="muted mono">{a.entityId?.slice(0, 8)}</div>
                  </td>
                  <td>{a.actorEmail ?? 'system'}</td>
                  <td className="mono small">
                    {Object.keys(a.metadata).length > 0 ? JSON.stringify(a.metadata) : '—'}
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
    </section>
  );
}
