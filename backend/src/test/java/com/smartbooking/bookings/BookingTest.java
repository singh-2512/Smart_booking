package com.smartbooking.bookings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Lifecycle rules of {@link Booking} and {@link BookingStatus} without a database. */
class BookingTest {

    private static final Instant NOW = Instant.parse("2026-11-02T04:00:00Z");
    private static final UUID USER = UUID.randomUUID();

    private static Booking hold() {
        return Booking.hold(UUID.randomUUID(), USER, NOW.plus(Duration.ofHours(1)), NOW.plus(Duration.ofHours(2)), NOW,
                Duration.ofMinutes(10));
    }

    @ParameterizedTest
    @CsvSource({
        "HELD, CONFIRMED, true", "HELD, CANCELLED, true", "HELD, EXPIRED, true", "HELD, HELD, false",
        "CONFIRMED, CANCELLED, true", "CONFIRMED, HELD, false", "CONFIRMED, EXPIRED, false",
        "CANCELLED, HELD, false", "CANCELLED, CONFIRMED, false", "EXPIRED, CONFIRMED, false", "EXPIRED, CANCELLED, false"
    })
    void transitionTableMatchesTheDatabaseTrigger(BookingStatus from, BookingStatus to, boolean allowed) {
        assertThat(from.canTransitionTo(to)).isEqualTo(allowed);
    }

    @Test
    void newHoldExpiresAfterTheHoldDuration() {
        Booking booking = hold();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.HELD);
        assertThat(booking.getHoldExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(10)));
    }

    @Test
    void confirmBeforeExpiryAndConfirmingAgainIsHarmless() {
        Booking booking = hold();

        booking.confirm(NOW.plus(Duration.ofMinutes(9)));
        booking.confirm(NOW.plus(Duration.ofMinutes(30)));

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(booking.getConfirmedAt()).isEqualTo(NOW.plus(Duration.ofMinutes(9)));
    }

    @Test
    void confirmAtOrAfterExpiryFailsEvenIfTheWorkerHasNotRunYet() {
        Booking booking = hold();

        assertThatThrownBy(() -> booking.confirm(NOW.plus(Duration.ofMinutes(10))))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.problemType()).isEqualTo(ProblemType.HOLD_EXPIRED));
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.HELD);
    }

    @Test
    void cancelledBookingCannotBeConfirmed() {
        Booking booking = hold();
        booking.cancel(NOW, USER);

        assertThatThrownBy(() -> booking.confirm(NOW))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.problemType()).isEqualTo(ProblemType.BOOKING_STATE_CONFLICT));
        assertThat(booking.getCancelledBy()).isEqualTo(USER);
    }

    @Test
    void expireRequiresAPassedExpiryAndAHold() {
        Booking booking = hold();
        assertThatThrownBy(() -> booking.expire(NOW)).isInstanceOf(IllegalStateException.class);

        booking.expire(NOW.plus(Duration.ofMinutes(10)));
        assertThat(booking.getStatus()).isEqualTo(BookingStatus.EXPIRED);

        Booking confirmed = hold();
        confirmed.confirm(NOW);
        assertThatThrownBy(() -> confirmed.expire(NOW.plus(Duration.ofHours(1)))).isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsEmptyInterval() {
        assertThatThrownBy(() -> Booking.hold(UUID.randomUUID(), USER, NOW, NOW, NOW, Duration.ofMinutes(10)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
