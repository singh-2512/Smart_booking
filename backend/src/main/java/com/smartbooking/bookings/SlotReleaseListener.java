package com.smartbooking.bookings;

import java.time.Instant;

/**
 * Notified inside the transaction that frees capacity — a hold expiring or a booking being
 * cancelled — after the booking's new status has been flushed. The waitlist implements it to
 * offer the freed interval to the first eligible waiter in that same transaction (D-04), so
 * the slot is never observable as free to other bookers while a waiter exists.
 */
public interface SlotReleaseListener {

    void onSlotReleased(Booking released, Instant now);
}
