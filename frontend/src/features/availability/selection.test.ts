import type { Slot } from '../../api/types.ts';
import { classify, nextSelection, rangeOf } from './selection.ts';

const slot = (start: string, end: string, status: Slot['status'] = 'AVAILABLE'): Slot => ({
  start,
  end,
  status,
});

const day: Slot[] = [
  slot('2026-11-02T04:30:00Z', '2026-11-02T04:45:00Z'),
  slot('2026-11-02T04:45:00Z', '2026-11-02T05:00:00Z'),
  slot('2026-11-02T05:00:00Z', '2026-11-02T05:15:00Z', 'HELD'),
  slot('2026-11-02T05:15:00Z', '2026-11-02T05:30:00Z', 'BOOKED'),
  slot('2026-11-02T05:30:00Z', '2026-11-02T05:45:00Z', 'BLACKOUT'),
  // a gap (lunch closure) before the next slot
  slot('2026-11-02T08:30:00Z', '2026-11-02T08:45:00Z'),
];

describe('slot selection', () => {
  it('starts on the first click and extends to a range on the second, in either direction', () => {
    const first = nextSelection(null, 1);
    expect(first).toEqual({ startIndex: 1, endIndex: 1 });
    expect(nextSelection(first, 3)).toEqual({ startIndex: 1, endIndex: 3 });
    expect(nextSelection(first, 0)).toEqual({ startIndex: 0, endIndex: 1 });
    expect(nextSelection({ startIndex: 0, endIndex: 2 }, 4)).toEqual({
      startIndex: 4,
      endIndex: 4,
    });
  });

  it('classifies all-available ranges as bookable', () => {
    expect(classify(day, { startIndex: 0, endIndex: 1 })).toBe('bookable');
  });

  it('offers the waitlist when others hold or booked part of the range', () => {
    expect(classify(day, { startIndex: 1, endIndex: 3 })).toBe('waitlist');
  });

  it('rejects ranges with closed time or a gap between slots', () => {
    expect(classify(day, { startIndex: 3, endIndex: 4 })).toBe('invalid');
    expect(classify(day, { startIndex: 4, endIndex: 5 })).toBe('invalid');
    expect(classify(day, null)).toBe('invalid');
  });

  it('turns a selection into the instant range sent to the API', () => {
    expect(rangeOf(day, { startIndex: 0, endIndex: 1 })).toEqual({
      start: '2026-11-02T04:30:00Z',
      end: '2026-11-02T05:00:00Z',
    });
  });
});
