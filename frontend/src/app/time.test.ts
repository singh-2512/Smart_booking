import {
  addDays,
  countdown,
  formatRange,
  formatTime,
  minutesBetween,
  todayIn,
  viewerEquivalent,
  zoneLabel,
} from './time.ts';

describe('time display', () => {
  it('formats times in the resource zone, not the viewer zone', () => {
    expect(formatTime('2026-11-02T04:30:00Z', 'Asia/Kolkata')).toBe('10:00');
    expect(formatTime('2026-11-02T04:30:00Z', 'Europe/London')).toBe('04:30');
  });

  it('names the zone and its offset at that instant, so DST is explicit', () => {
    expect(zoneLabel('2026-07-01T12:00:00Z', 'Europe/London')).toBe('BST');
    expect(zoneLabel('2026-12-01T12:00:00Z', 'Europe/London')).toBe('GMT');
    expect(formatRange('2026-11-02T04:30:00Z', '2026-11-02T05:30:00Z', 'Asia/Kolkata')).toContain(
      '(Asia/Kolkata)',
    );
  });

  it('adds the viewer equivalent only when the offset differs', () => {
    expect(
      viewerEquivalent(
        '2026-11-02T04:30:00Z',
        '2026-11-02T05:30:00Z',
        'Asia/Kolkata',
        'Asia/Kolkata',
      ),
    ).toBeNull();
    expect(
      viewerEquivalent(
        '2026-11-02T04:30:00Z',
        '2026-11-02T05:30:00Z',
        'Asia/Kolkata',
        'Europe/London',
      ),
    ).toContain('your time');
  });

  it('measures real elapsed minutes across a spring-forward change', () => {
    // 00:30 GMT -> 02:30 BST on 28 March 2027 is one real hour.
    expect(minutesBetween('2027-03-28T00:30:00Z', '2027-03-28T01:30:00Z')).toBe(60);
  });

  it('computes calendar dates without time-zone arithmetic', () => {
    expect(addDays('2026-10-25', 1)).toBe('2026-10-26');
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
    expect(addDays('2026-03-01', -1)).toBe('2026-02-28');
    expect(todayIn('Asia/Kolkata', new Date('2026-11-01T20:00:00Z'))).toBe('2026-11-02');
  });

  it('counts down to a deadline', () => {
    const now = Date.parse('2026-11-02T04:00:00Z');
    expect(countdown('2026-11-02T04:09:05Z', now)).toBe('9 min 05 s');
    expect(countdown('2026-11-02T03:59:59Z', now)).toBe('expired');
  });
});
