/**
 * Date and time display (UI-04, Part B3). Every booking time is shown in the resource's own
 * IANA zone with the zone named explicitly; when the viewer's browser zone differs, the
 * viewer's local equivalent is shown as well. All arithmetic uses instants from the API —
 * never local "add 24 hours" maths — so DST days render correctly.
 */

export function viewerZone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone;
}

export function formatTime(iso: string, zone: string): string {
  return new Intl.DateTimeFormat('en-GB', {
    timeZone: zone,
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).format(new Date(iso));
}

export function formatDate(iso: string, zone: string): string {
  return new Intl.DateTimeFormat('en-GB', {
    timeZone: zone,
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
  }).format(new Date(iso));
}

/** Short zone label such as "GMT", "BST", "GMT+5:30" for the given instant. */
export function zoneLabel(iso: string, zone: string): string {
  const part = new Intl.DateTimeFormat('en-GB', { timeZone: zone, timeZoneName: 'short' })
    .formatToParts(new Date(iso))
    .find((p) => p.type === 'timeZoneName');
  return part?.value ?? zone;
}

/** "Mon 2 Nov 2026, 10:00–11:00 GMT+5:30 (Asia/Kolkata)". */
export function formatRange(startIso: string, endIso: string, zone: string): string {
  return `${formatDate(startIso, zone)}, ${formatTime(startIso, zone)}–${formatTime(endIso, zone)} ${zoneLabel(startIso, zone)} (${zone})`;
}

/** The same range in the viewer's zone, or null when it is the resource's zone anyway. */
export function viewerEquivalent(
  startIso: string,
  endIso: string,
  zone: string,
  viewer = viewerZone(),
): string | null {
  const sameOffset = zoneLabel(startIso, zone) === zoneLabel(startIso, viewer);
  if (viewer === zone || sameOffset) return null;
  return `${formatDate(startIso, viewer)}, ${formatTime(startIso, viewer)}–${formatTime(endIso, viewer)} ${zoneLabel(startIso, viewer)} your time`;
}

/** Today's date (YYYY-MM-DD) in a zone. */
export function todayIn(zone: string, now = new Date()): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: zone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(now);
}

/** Adds whole calendar days to a YYYY-MM-DD string (no time-zone arithmetic involved). */
export function addDays(date: string, days: number): string {
  const [y, m, d] = date.split('-').map(Number) as [number, number, number];
  const utc = new Date(Date.UTC(y, m - 1, d + days));
  return utc.toISOString().slice(0, 10);
}

export function minutesBetween(startIso: string, endIso: string): number {
  return Math.round((new Date(endIso).getTime() - new Date(startIso).getTime()) / 60000);
}

/** "9 min 05 s" style countdown text; "expired" at zero. */
export function countdown(untilIso: string, now = Date.now()): string {
  const ms = new Date(untilIso).getTime() - now;
  if (ms <= 0) return 'expired';
  const total = Math.floor(ms / 1000);
  const minutes = Math.floor(total / 60);
  const seconds = String(total % 60).padStart(2, '0');
  return `${String(minutes)} min ${seconds} s`;
}
