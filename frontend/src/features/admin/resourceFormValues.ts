import type { DayOfWeek, Policy, ResourceDetail, ResourceRequest } from '../../api/types.ts';

export const DAYS: DayOfWeek[] = [
  'MONDAY',
  'TUESDAY',
  'WEDNESDAY',
  'THURSDAY',
  'FRIDAY',
  'SATURDAY',
  'SUNDAY',
];
export const DAY_LABEL: Record<DayOfWeek, string> = {
  MONDAY: 'Mon',
  TUESDAY: 'Tue',
  WEDNESDAY: 'Wed',
  THURSDAY: 'Thu',
  FRIDAY: 'Fri',
  SATURDAY: 'Sat',
  SUNDAY: 'Sun',
};

export const DEFAULT_POLICY: Policy = {
  holdMinutes: 10,
  waitlistOfferMinutes: 30,
  slotMinutes: 15,
  minBookingMinutes: 30,
  maxBookingMinutes: 240,
  bookingHorizonDays: 60,
  cancellationCutoffMinutes: 0,
};

export function emptyResource(): ResourceRequest {
  return {
    name: '',
    description: '',
    type: 'MEETING_ROOM',
    location: '',
    capacity: 4,
    amenities: [],
    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone,
    policy: DEFAULT_POLICY,
    operatingHours: DAYS.slice(0, 5).map((day) => ({ day, opens: '08:00', closes: '18:00' })),
  };
}

export function fromDetail(r: ResourceDetail): ResourceRequest {
  return {
    name: r.name,
    description: r.description,
    type: r.type,
    location: r.location,
    capacity: r.capacity,
    amenities: r.amenities,
    timezone: r.timezone,
    policy: r.policy,
    operatingHours: r.operatingHours,
    version: r.version,
  };
}
