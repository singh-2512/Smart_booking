import { useState } from 'react';
import type { DayOfWeek, Hours, Policy, ResourceRequest, ResourceType } from '../../api/types.ts';
import { DAYS, DAY_LABEL } from './resourceFormValues.ts';
import { Button, Field, ProblemAlert, Select, TableScroll } from '../../components/ui.tsx';
import { TYPE_LABEL } from '../resources/labels.ts';

/**
 * Create/edit form for a resource (UI-09): details, booking policy and weekly hours. The
 * server validates every rule (grid alignment, overlaps, time zone) and reports field errors.
 */
export function ResourceForm({
  initial,
  submitLabel,
  busy,
  error,
  onSubmit,
}: {
  initial: ResourceRequest;
  submitLabel: string;
  busy: boolean;
  error: unknown;
  onSubmit: (value: ResourceRequest) => void;
}) {
  const [value, setValue] = useState<ResourceRequest>(initial);
  const [amenities, setAmenities] = useState(initial.amenities.join(', '));
  const set = <K extends keyof ResourceRequest>(key: K, v: ResourceRequest[K]) => {
    setValue((prev) => ({ ...prev, [key]: v }));
  };
  const setPolicy = (key: keyof Policy, v: number) => {
    setValue((prev) => ({ ...prev, policy: { ...prev.policy, [key]: v } }));
  };
  const setHours = (index: number, patch: Partial<Hours>) => {
    setValue((prev) => ({
      ...prev,
      operatingHours: prev.operatingHours.map((h, i) => (i === index ? { ...h, ...patch } : h)),
    }));
  };

  return (
    <form
      className="form"
      noValidate
      onSubmit={(e) => {
        e.preventDefault();
        onSubmit({
          ...value,
          amenities: amenities
            .split(',')
            .map((a) => a.trim())
            .filter(Boolean),
        });
      }}
    >
      <fieldset className="form-grid">
        <legend>Details</legend>
        <Field
          label="Name"
          required
          value={value.name}
          onChange={(e) => {
            set('name', e.target.value);
          }}
        />
        <Select
          label="Type"
          value={value.type}
          onChange={(e) => {
            set('type', e.target.value as ResourceType);
          }}
          options={Object.entries(TYPE_LABEL).map(([v, label]) => ({ value: v, label }))}
        />
        <Field
          label="Location"
          required
          value={value.location}
          onChange={(e) => {
            set('location', e.target.value);
          }}
        />
        <Field
          label="Capacity"
          type="number"
          min={1}
          value={value.capacity}
          onChange={(e) => {
            set('capacity', Number(e.target.value));
          }}
        />
        <Field
          label="Time zone"
          hint="IANA zone, e.g. Europe/London"
          value={value.timezone}
          onChange={(e) => {
            set('timezone', e.target.value);
          }}
        />
        <Field
          label="Amenities"
          hint="Comma separated, e.g. display, whiteboard"
          value={amenities}
          onChange={(e) => {
            setAmenities(e.target.value);
          }}
        />
        <div className="field" style={{ gridColumn: '1 / -1' }}>
          <label htmlFor="resource-description">Description</label>
          <textarea
            id="resource-description"
            rows={3}
            value={value.description}
            onChange={(e) => {
              set('description', e.target.value);
            }}
          />
        </div>
      </fieldset>

      <fieldset className="form-grid">
        <legend>Booking policy (minutes unless stated)</legend>
        <Select
          label="Booking grid"
          value={String(value.policy.slotMinutes)}
          onChange={(e) => {
            setPolicy('slotMinutes', Number(e.target.value));
          }}
          options={[5, 10, 15, 20, 30, 60].map((m) => ({
            value: String(m),
            label: `${String(m)} min`,
          }))}
        />
        <Field
          label="Hold duration"
          type="number"
          min={1}
          max={60}
          value={value.policy.holdMinutes}
          onChange={(e) => {
            setPolicy('holdMinutes', Number(e.target.value));
          }}
        />
        <Field
          label="Waitlist offer duration"
          type="number"
          min={5}
          value={value.policy.waitlistOfferMinutes}
          onChange={(e) => {
            setPolicy('waitlistOfferMinutes', Number(e.target.value));
          }}
        />
        <Field
          label="Minimum length"
          type="number"
          value={value.policy.minBookingMinutes}
          onChange={(e) => {
            setPolicy('minBookingMinutes', Number(e.target.value));
          }}
        />
        <Field
          label="Maximum length"
          type="number"
          value={value.policy.maxBookingMinutes}
          onChange={(e) => {
            setPolicy('maxBookingMinutes', Number(e.target.value));
          }}
        />
        <Field
          label="Booking horizon (days)"
          type="number"
          min={1}
          max={365}
          value={value.policy.bookingHorizonDays}
          onChange={(e) => {
            setPolicy('bookingHorizonDays', Number(e.target.value));
          }}
        />
        <Field
          label="Cancellation cut-off"
          type="number"
          min={0}
          value={value.policy.cancellationCutoffMinutes}
          onChange={(e) => {
            setPolicy('cancellationCutoffMinutes', Number(e.target.value));
          }}
        />
      </fieldset>

      <fieldset>
        <legend>Weekly opening hours (local time; 24:00 = midnight)</legend>
        <TableScroll label="Weekly opening hours">
          <table className="data hours-table">
            <thead>
              <tr>
                <th scope="col">Day</th>
                <th scope="col">Opens</th>
                <th scope="col">Closes</th>
                <th scope="col">
                  <span className="visually-hidden">Remove</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {value.operatingHours.map((h, i) => (
                <tr key={`${h.day}-${String(i)}`}>
                  <td>
                    <select
                      aria-label={`Day for interval ${String(i + 1)}`}
                      value={h.day}
                      onChange={(e) => {
                        setHours(i, { day: e.target.value as DayOfWeek });
                      }}
                    >
                      {DAYS.map((d) => (
                        <option key={d} value={d}>
                          {DAY_LABEL[d]}
                        </option>
                      ))}
                    </select>
                  </td>
                  <td>
                    <input
                      aria-label={`Opening time for interval ${String(i + 1)}`}
                      value={h.opens}
                      pattern="\d{2}:\d{2}"
                      onChange={(e) => {
                        setHours(i, { opens: e.target.value });
                      }}
                    />
                  </td>
                  <td>
                    <input
                      aria-label={`Closing time for interval ${String(i + 1)}`}
                      value={h.closes}
                      pattern="\d{2}:\d{2}"
                      onChange={(e) => {
                        setHours(i, { closes: e.target.value });
                      }}
                    />
                  </td>
                  <td>
                    <Button
                      variant="ghost"
                      onClick={() => {
                        set(
                          'operatingHours',
                          value.operatingHours.filter((_, j) => j !== i),
                        );
                      }}
                    >
                      Remove
                    </Button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableScroll>
        <Button
          variant="secondary"
          onClick={() => {
            set('operatingHours', [
              ...value.operatingHours,
              { day: 'MONDAY', opens: '09:00', closes: '17:00' },
            ]);
          }}
        >
          Add interval
        </Button>
      </fieldset>

      <ProblemAlert error={error} title="Could not save" />
      <div>
        <Button type="submit" busy={busy}>
          {submitLabel}
        </Button>
      </div>
    </form>
  );
}
