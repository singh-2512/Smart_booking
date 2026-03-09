package com.smartbooking.resources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smartbooking.support.IntegrationTest;
import com.smartbooking.web.ApiException;
import com.smartbooking.web.ProblemType;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** The validator against the seeded Harbour Room and its stored blackout (24–26 Dec 2026). */
class BookingWindowValidatorIntegrationTest extends IntegrationTest {

    private static final UUID HARBOUR_ROOM = UUID.fromString("00000000-0000-7000-8000-000000000001");

    @Autowired
    ResourceRepository resources;

    @Autowired
    BlackoutRepository blackouts;

    @Autowired
    TransactionTemplate tx;

    private final Clock firstOfDecember = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void acceptsAnOpenSlotOnTheDayBeforeTheBlackout() {
        BookingWindowValidator validator = new BookingWindowValidator(blackouts, firstOfDecember);

        tx.executeWithoutResult(status -> assertThatCode(() -> validator.requireBookable(
                resources.findWithHoursById(HARBOUR_ROOM).orElseThrow(),
                Instant.parse("2026-12-23T04:30:00Z"), Instant.parse("2026-12-23T05:30:00Z"))) // Wed 10:00-11:00 IST
                .doesNotThrowAnyException());
    }

    @Test
    void rejectsASlotInsideTheStoredBlackoutWithProblemDetails() {
        BookingWindowValidator validator = new BookingWindowValidator(blackouts, firstOfDecember);

        tx.executeWithoutResult(status -> assertThatThrownBy(() -> validator.requireBookable(
                resources.findWithHoursById(HARBOUR_ROOM).orElseThrow(),
                Instant.parse("2026-12-24T04:30:00Z"), Instant.parse("2026-12-24T05:30:00Z"))) // Thu 10:00-11:00 IST
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.problemType()).isEqualTo(ProblemType.BOOKING_WINDOW_INVALID);
                    assertThat(ProblemType.BOOKING_WINDOW_INVALID.status().value()).isEqualTo(422);
                    assertThat(ex.properties()).containsEntry("reasons", java.util.List.of("BLACKOUT"));
                }));
    }
}
