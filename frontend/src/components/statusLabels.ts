import type { BookingStatus, SlotStatus, WaitlistStatus } from '../api/types.ts';

/** Human-readable status names; colour is never the only signal (Part B2). */
export const SLOT_LABEL: Record<SlotStatus, string> = {
  AVAILABLE: 'Available',
  HELD: 'Held',
  BOOKED: 'Booked',
  BLACKOUT: 'Closed',
  UNAVAILABLE: 'Unavailable',
};

export const BOOKING_LABEL: Record<BookingStatus, string> = {
  HELD: 'Held',
  CONFIRMED: 'Confirmed',
  CANCELLED: 'Cancelled',
  EXPIRED: 'Expired',
};

export const WAITLIST_LABEL: Record<WaitlistStatus, string> = {
  WAITING: 'Waiting',
  OFFERED: 'Offer ready',
  ACCEPTED: 'Accepted',
  DECLINED: 'Declined',
  EXPIRED: 'Expired',
  CANCELLED: 'Left',
};

export function slotLabel(status: SlotStatus): string {
  return SLOT_LABEL[status];
}
