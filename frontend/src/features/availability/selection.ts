import type { Slot } from '../../api/types.ts';

/**
 * Slot-range selection for the availability timeline. Pure functions so the rules are unit
 * tested without rendering. The server re-checks everything when the hold is placed.
 */

export interface Selection {
  startIndex: number;
  endIndex: number; // inclusive
}

export type SelectionKind = 'bookable' | 'waitlist' | 'invalid';

/** Extends or restarts the selection when a slot is clicked. */
export function nextSelection(current: Selection | null, clicked: number): Selection {
  if (!current || current.startIndex !== current.endIndex) {
    return { startIndex: clicked, endIndex: clicked };
  }
  const anchor = current.startIndex;
  return clicked >= anchor
    ? { startIndex: anchor, endIndex: clicked }
    : { startIndex: clicked, endIndex: anchor };
}

/** Slots must be contiguous in time (no gap such as a lunch closure between them). */
function contiguous(slots: Slot[], selection: Selection): boolean {
  for (let i = selection.startIndex; i < selection.endIndex; i++) {
    if (slots[i]?.end !== slots[i + 1]?.start) return false;
  }
  return true;
}

/**
 * 'bookable' when every slot is available; 'waitlist' when the range is taken by others' holds
 * or bookings (and nothing closed); 'invalid' otherwise (closed, past, or a gap in the range).
 */
export function classify(slots: Slot[], selection: Selection | null): SelectionKind {
  if (!selection) return 'invalid';
  const chosen = slots.slice(selection.startIndex, selection.endIndex + 1);
  if (chosen.length === 0 || !contiguous(slots, selection)) return 'invalid';
  if (chosen.every((s) => s.status === 'AVAILABLE')) return 'bookable';
  if (
    chosen.every((s) => s.status === 'AVAILABLE' || s.status === 'HELD' || s.status === 'BOOKED')
  ) {
    return 'waitlist';
  }
  return 'invalid';
}

export function rangeOf(
  slots: Slot[],
  selection: Selection,
): { start: string; end: string } | null {
  const first = slots[selection.startIndex];
  const last = slots[selection.endIndex];
  return first && last ? { start: first.start, end: last.end } : null;
}
