package com.smartbooking.resources;

import static com.smartbooking.resources.BookingWindowReason.BEYOND_HORIZON;
import static com.smartbooking.resources.BookingWindowReason.BLACKOUT;
import static com.smartbooking.resources.BookingWindowReason.INVALID_INTERVAL;
import static com.smartbooking.resources.BookingWindowReason.IN_PAST;
import static com.smartbooking.resources.BookingWindowReason.OFF_GRID;
import static com.smartbooking.resources.BookingWindowReason.OUTSIDE_OPERATING_HOURS;
import static com.smartbooking.resources.BookingWindowReason.RESOURCE_INACTIVE;
import static com.smartbooking.resources.BookingWindowReason.TOO_LONG;
import static com.smartbooking.resources.BookingWindowReason.TOO_SHORT;
import static com.smartbooking.resources.ResourceFixtures.everyDay;
import static com.smartbooking.resources.ResourceFixtures.resource;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Every booking-window rule, with fixed instants so the tests never depend on today's date. */
class BookingWindowValidatorTest {

    private static List<BookingWindowReason> check(Resource resource, String start, String end) {
        Instant from = Instant.parse(start);
        return BookingWindowValidator.violations(resource, from, Instant.parse(end), List.of(),
                from.minus(Duration.ofDays(1)));
    }

    /** Asia/Kolkata (UTC+05:30, no DST); Monday 2026-11-02 08:00–13:00 and 14:00–21:00. */
    @Nested
    class OrdinaryDay {

        private final Resource desk = resource("Asia/Kolkata", List.of(
                OperatingHours.of(DayOfWeek.MONDAY, "08:00", "13:00"),
                OperatingHours.of(DayOfWeek.MONDAY, "14:00", "21:00")));

        @Test
        void acceptsIntervalInsideOpeningHours() {
            assertThat(check(desk, "2026-11-02T04:30:00Z", "2026-11-02T05:30:00Z")).isEmpty(); // 10:00-11:00 IST
        }

        @Test
        void acceptsIntervalsTouchingOpeningAndClosing() {
            assertThat(check(desk, "2026-11-02T02:30:00Z", "2026-11-02T03:30:00Z")).isEmpty(); // 08:00-09:00
            assertThat(check(desk, "2026-11-02T14:30:00Z", "2026-11-02T15:30:00Z")).isEmpty(); // 20:00-21:00
        }

        @Test
        void rejectsIntervalStartingBeforeOpening() {
            assertThat(check(desk, "2026-11-02T02:00:00Z", "2026-11-02T03:00:00Z")) // 07:30-08:30
                    .containsExactly(OUTSIDE_OPERATING_HOURS);
        }

        @Test
        void rejectsIntervalSpanningTheLunchClosure() {
            assertThat(check(desk, "2026-11-02T06:30:00Z", "2026-11-02T09:30:00Z")) // 12:00-15:00
                    .containsExactly(OUTSIDE_OPERATING_HOURS);
        }

        @Test
        void rejectsClosedDay() {
            assertThat(check(desk, "2026-11-03T04:30:00Z", "2026-11-03T05:30:00Z")) // Tuesday
                    .containsExactly(OUTSIDE_OPERATING_HOURS);
        }

        @Test
        void gridIsJudgedOnLocalWallClockForHalfHourOffsets() {
            // 10:15 IST is on the 15-minute grid although 04:45 UTC would also be; 10:10 is not.
            assertThat(check(desk, "2026-11-02T04:45:00Z", "2026-11-02T05:45:00Z")).isEmpty();
            assertThat(check(desk, "2026-11-02T04:40:00Z", "2026-11-02T05:40:00Z")).containsExactly(OFF_GRID);
        }

        @Test
        void rejectsSecondsOffTheMinute() {
            assertThat(check(desk, "2026-11-02T04:30:01Z", "2026-11-02T05:30:00Z")).containsExactly(OFF_GRID);
        }
    }

    @Nested
    class Policy {

        private final Resource room = resource("Asia/Kolkata", everyDay("00:00", "24:00"));

        @Test
        void enforcesMinimumAndMaximumLength() {
            assertThat(check(room, "2026-11-02T04:30:00Z", "2026-11-02T04:45:00Z")).containsExactly(TOO_SHORT);
            assertThat(check(room, "2026-11-02T04:30:00Z", "2026-11-02T08:30:00Z")).isEmpty();              // 240 min
            assertThat(check(room, "2026-11-02T04:30:00Z", "2026-11-02T08:45:00Z")).containsExactly(TOO_LONG); // 255 min
        }

        @Test
        void rejectsPastStartAndStartsBeyondTheHorizon() {
            Instant now = Instant.parse("2026-11-02T06:00:00Z");
            assertThat(BookingWindowValidator.violations(room, Instant.parse("2026-11-02T05:30:00Z"),
                    Instant.parse("2026-11-02T06:30:00Z"), List.of(), now)).containsExactly(IN_PAST);

            Instant withinHorizon = now.plus(Duration.ofDays(60)).minus(Duration.ofMinutes(30));
            assertThat(BookingWindowValidator.violations(room, withinHorizon, withinHorizon.plus(Duration.ofHours(1)),
                    List.of(), now)).isEmpty();
            Instant beyond = now.plus(Duration.ofDays(60)).plus(Duration.ofMinutes(30));
            assertThat(BookingWindowValidator.violations(room, beyond, beyond.plus(Duration.ofHours(1)), List.of(), now))
                    .containsExactly(BEYOND_HORIZON);
        }

        @Test
        void rejectsInactiveResource() {
            room.deactivate();
            assertThat(check(room, "2026-11-02T04:30:00Z", "2026-11-02T05:30:00Z")).containsExactly(RESOURCE_INACTIVE);
        }

        @Test
        void rejectsOverlappingBlackout() {
            Instant start = Instant.parse("2026-11-02T04:30:00Z");
            Instant end = Instant.parse("2026-11-02T05:30:00Z");
            Blackout closure = new Blackout(UUID.randomUUID(), start.minusSeconds(600), start.plusSeconds(600), "Cleaning");

            assertThat(BookingWindowValidator.violations(room, start, end, List.of(closure), start.minusSeconds(3600)))
                    .containsExactly(BLACKOUT);
        }

        @Test
        void emptyOrReversedIntervalIsOnlyReportedAsInvalid() {
            assertThat(check(room, "2026-11-02T04:30:00Z", "2026-11-02T04:30:00Z")).containsExactly(INVALID_INTERVAL);
            assertThat(check(room, "2026-11-02T05:30:00Z", "2026-11-02T04:30:00Z")).containsExactly(INVALID_INTERVAL);
            assertThat(BookingWindowValidator.violations(room, null, Instant.now(), List.of(), Instant.now()))
                    .containsExactly(INVALID_INTERVAL);
        }

        @Test
        void reportsEveryViolationTogether() {
            Instant now = Instant.parse("2026-11-02T06:00:00Z");
            List<BookingWindowReason> reasons = BookingWindowValidator.violations(room,
                    Instant.parse("2026-11-02T05:10:00Z"), Instant.parse("2026-11-02T05:20:00Z"), List.of(), now);

            assertThat(reasons).containsExactly(IN_PAST, OFF_GRID, TOO_SHORT);
        }

        @Test
        void acceptsBookingThatEndsAtMidnightClose() {
            Resource studio = resource("America/New_York", everyDay("07:00", "24:00"));
            // 23:00-24:00 EST on Monday 2026-11-02
            assertThat(check(studio, "2026-11-03T04:00:00Z", "2026-11-03T05:00:00Z")).isEmpty();
        }
    }

    /** Europe/London and America/New_York transitions (see OperatingScheduleTest for dates). */
    @Nested
    class DaylightSaving {

        @Test
        void lengthIsRealElapsedTimeAcrossSpringForward() {
            // 00:30 GMT -> 02:30 BST looks like two hours on the wall clock but is one hour.
            BookingPolicy maxOneHour = new BookingPolicy(10, 30, 15, 30, 60, 60, 0);
            Resource london = resource("Europe/London", maxOneHour, everyDay("00:00", "24:00"));

            assertThat(check(london, "2027-03-28T00:30:00Z", "2027-03-28T01:30:00Z")).isEmpty();
        }

        @Test
        void intervalThroughTheRepeatedHourOfFallBackIsAccepted() {
            // 01:30 BST (first occurrence) -> 01:15 GMT (second occurrence): 45 minutes.
            Resource london = resource("Europe/London", everyDay("00:00", "24:00"));

            assertThat(check(london, "2026-10-25T00:30:00Z", "2026-10-25T01:15:00Z")).isEmpty();
        }

        @Test
        void lastHourOfTheTwentyFiveHourDayIsStillInsideThatDay() {
            Resource london = resource("Europe/London", everyDay("00:00", "24:00"));
            // 23:00-24:00 GMT on 2026-10-25
            assertThat(check(london, "2026-10-25T23:00:00Z", "2026-10-26T00:00:00Z")).isEmpty();
        }

        @Test
        void openingInsideTheGapIsEnforcedAtItsShiftedTime() {
            Resource ny = resource("America/New_York", List.of(OperatingHours.of(DayOfWeek.SUNDAY, "02:30", "10:00")));

            assertThat(check(ny, "2027-03-14T07:00:00Z", "2027-03-14T08:00:00Z")) // 03:00-04:00 EDT, before 03:30
                    .containsExactly(OUTSIDE_OPERATING_HOURS);
            assertThat(check(ny, "2027-03-14T07:30:00Z", "2027-03-14T08:30:00Z")).isEmpty(); // 03:30-04:30 EDT
        }

        @Test
        void closingInsideTheOverlapUsesTheFirstOccurrence() {
            Resource london = resource("Europe/London", List.of(OperatingHours.of(DayOfWeek.SUNDAY, "00:00", "01:30")));

            assertThat(check(london, "2026-10-24T23:30:00Z", "2026-10-25T00:30:00Z")).isEmpty(); // 00:30-01:30 BST
            assertThat(check(london, "2026-10-24T23:30:00Z", "2026-10-25T01:30:00Z"))        // ends 01:30 GMT
                    .containsExactly(OUTSIDE_OPERATING_HOURS);
        }

        @Test
        void newYorkFallBackDayAcceptsBookingsAroundTheRepeatedHour() {
            Resource ny = resource("America/New_York", everyDay("00:00", "24:00"));
            // 2026-11-01: 00:30 EDT (04:30Z) -> 01:30 EST (06:30Z) is two real hours.
            assertThat(check(ny, "2026-11-01T04:30:00Z", "2026-11-01T06:30:00Z")).isEmpty();
        }
    }
}
