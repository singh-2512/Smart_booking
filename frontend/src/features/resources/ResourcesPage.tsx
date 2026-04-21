import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { resources } from '../../api/endpoints.ts';
import type { ResourceType } from '../../api/types.ts';
import { VerifyEmailBanner } from '../../auth/AuthPages.tsx';
import {
  EmptyState,
  Field,
  Pagination,
  ProblemAlert,
  Select,
  Spinner,
} from '../../components/ui.tsx';
import { TYPE_LABEL } from './labels.ts';

/** Resource discovery (Part B3 screen 1, UI-02): search, filters, paginated list. */
export function ResourcesPage() {
  const [q, setQ] = useState('');
  const [type, setType] = useState<ResourceType | ''>('');
  const [minCapacity, setMinCapacity] = useState('');
  const [amenity, setAmenity] = useState('');
  const [page, setPage] = useState(0);

  const search = {
    q: q.trim(),
    type,
    minCapacity: minCapacity ? Number(minCapacity) : undefined,
    amenity: amenity.trim() ? [amenity.trim().toLowerCase()] : [],
    page,
    size: 10,
  };
  const query = useQuery({
    queryKey: ['resources', search],
    queryFn: () => resources.search(search),
    placeholderData: keepPreviousData,
  });

  const reset = (fn: () => void) => {
    fn();
    setPage(0);
  };

  return (
    <section aria-labelledby="resources-title" className="stack">
      <VerifyEmailBanner />
      <header className="page-header">
        <div>
          <h1 id="resources-title">Find a space</h1>
          <p>Meeting rooms, coworking desks and sports facilities you can book.</p>
        </div>
      </header>

      <form
        className="panel row"
        role="search"
        onSubmit={(e) => {
          e.preventDefault();
        }}
      >
        <Field
          label="Search"
          type="search"
          placeholder="Name, location or description"
          value={q}
          onChange={(e) => {
            reset(() => {
              setQ(e.target.value);
            });
          }}
        />
        <Select
          label="Type"
          value={type}
          onChange={(e) => {
            reset(() => {
              setType(e.target.value as ResourceType | '');
            });
          }}
          options={[
            { value: '', label: 'Any type' },
            ...Object.entries(TYPE_LABEL).map(([value, label]) => ({ value, label })),
          ]}
        />
        <Field
          label="Minimum capacity"
          type="number"
          min={1}
          inputMode="numeric"
          value={minCapacity}
          onChange={(e) => {
            reset(() => {
              setMinCapacity(e.target.value);
            });
          }}
        />
        <Field
          label="Amenity"
          placeholder="e.g. display"
          value={amenity}
          onChange={(e) => {
            reset(() => {
              setAmenity(e.target.value);
            });
          }}
        />
      </form>

      {query.isPending ? <Spinner label="Loading spaces" /> : null}
      <ProblemAlert error={query.error} title="Could not load spaces" />
      {query.data?.items.length === 0 ? (
        <EmptyState title="No spaces match these filters">
          Try removing a filter or searching for another name.
        </EmptyState>
      ) : null}
      {query.data?.items.length ? (
        <>
          <p className="muted" aria-live="polite">
            {query.data.totalItems} {query.data.totalItems === 1 ? 'space' : 'spaces'}
          </p>
          <ul className="resource-list">
            {query.data.items.map((r) => (
              <li key={r.id} className="resource-row">
                {r.photoUrl ? (
                  // Decorative here: the name and details next to it say everything the photo would.
                  <img
                    className="resource-thumb"
                    src={r.photoUrl}
                    alt=""
                    width={160}
                    height={107}
                    loading="lazy"
                    decoding="async"
                  />
                ) : null}
                <div className="resource-main">
                  <h2>
                    <Link to={`/resources/${r.id}`}>{r.name}</Link>
                  </h2>
                  <p className="muted">
                    {TYPE_LABEL[r.type]} · {r.location}
                  </p>
                  {r.amenities.length > 0 ? (
                    <ul className="tag-list" aria-label="Amenities">
                      {r.amenities.map((a) => (
                        <li key={a}>{a.replaceAll('-', ' ')}</li>
                      ))}
                    </ul>
                  ) : null}
                </div>
                <dl className="resource-meta">
                  <div>
                    <dt>Capacity</dt>
                    <dd>{r.capacity}</dd>
                  </div>
                  <div>
                    <dt>Time zone</dt>
                    <dd>{r.timezone}</dd>
                  </div>
                  <div>
                    <dt>Slots</dt>
                    <dd>{r.slotMinutes} min</dd>
                  </div>
                </dl>
                <Link
                  className="btn btn-secondary"
                  to={`/resources/${r.id}`}
                  aria-label={`View availability for ${r.name}`}
                >
                  Availability
                </Link>
              </li>
            ))}
          </ul>
          <Pagination
            page={query.data.page}
            totalPages={query.data.totalPages}
            onChange={setPage}
          />
        </>
      ) : null}
    </section>
  );
}
