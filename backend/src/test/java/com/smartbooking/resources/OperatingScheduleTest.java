package com.smartbooking.resources;

import static com.smartbooking.resources.ResourceFixtures.everyDay;
import static com.smartbooking.resources.ResourceFixtures.resource;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Local opening hours → instants, on ordinary days and on both kinds of DST transition.
 * Dates: Europe/London springs forward on 2027-03-28 (01:00 GMT → 02:00 BST) and falls back
 * on 2026-10-25 (02:00 BST → 01:00 GMT); America/New_York springs forward on 2027-03-14
 * (02:00 EST → 03:00 EDT).
 */
class OperatingScheduleTest {

    @Test
    void springForwardDayIsTwentyThreeHoursLong() {
        Resource london = resource("Europe/London", everyDay("00:00", "24:00"));

        List<OperatingSchedule.Window> windows = OperatingSchedule.windowsOn(london, LocalDate.of(2027, 3, 28));

        assertThat(windows).singleElement().satisfies(w -> {
            assertThat(w.start()).isEqualTo(Instant.parse("2027-03-28T00:00:00Z"));
            assertThat(w.end()).isEqualTo(Instant.parse("2027-03-28T23:00:00Z"));
            assertThat(Duration.between(w.start(), w.end())).isEqualTo(Duration.ofHours(23));
        });
    }

    @Test
    void fallBackDayIsTwentyFiveHoursLong() {
        Resource london = resource("Europe/London", everyDay("00:00", "24:00"));

        OperatingSchedule.Window window = OperatingSchedule.windowsOn(london, LocalDate.of(2026, 10, 25)).getFirst();

        assertThat(window.start()).isEqualTo(Instant.parse("2026-10-24T23:00:00Z"));
        assertThat(window.end()).isEqualTo(Instant.parse("2026-10-26T00:00:00Z"));
        assertThat(Duration.between(window.start(), window.end())).isEqualTo(Duration.ofHours(25));
    }

    @Test
    void openingTimeInsideSpringForwardGapMovesForwardByTheGap() {
        // 02:30 does not exist in New York on 2027-03-14; the resource opens at 03:30 EDT.
        Resource ny = resource("America/New_York", List.of(OperatingHours.of(DayOfWeek.SUNDAY, "02:30", "10:00")));

        OperatingSchedule.Window window = OperatingSchedule.windowsOn(ny, LocalDate.of(2027, 3, 14)).getFirst();

        assertThat(window.start()).isEqualTo(Instant.parse("2027-03-14T07:30:00Z")); // 03:30 EDT
        assertThat(window.end()).isEqualTo(Instant.parse("2027-03-14T14:00:00Z"));   // 10:00 EDT
    }

    @Test
    void closingTimeInsideFallBackOverlapUsesItsFirstOccurrence() {
        // 01:30 happens twice in London on 2026-10-25; the window closes at the first (BST) one.
        Resource london = resource("Europe/London", List.of(OperatingHours.of(DayOfWeek.SUNDAY, "00:00", "01:30")));

        OperatingSchedule.Window window = OperatingSchedule.windowsOn(london, LocalDate.of(2026, 10, 25)).getFirst();

        assertThat(window.start()).isEqualTo(Instant.parse("2026-10-24T23:00:00Z")); // 00:00 BST
        assertThat(window.end()).isEqualTo(Instant.parse("2026-10-25T00:30:00Z"));   // 01:30 BST
    }

    @Test
    void zoneWithoutDstAndHalfHourOffsetGivesTwoWindowsAroundALunchClosure() {
        Resource desk = resource("Asia/Kolkata", List.of(
                OperatingHours.of(DayOfWeek.MONDAY, "08:00", "13:00"),
                OperatingHours.of(DayOfWeek.MONDAY, "14:00", "21:00")));

        List<OperatingSchedule.Window> windows = OperatingSchedule.windowsOn(desk, LocalDate.of(2026, 11, 2));

        assertThat(windows).containsExactly(
                new OperatingSchedule.Window(Instant.parse("2026-11-02T02:30:00Z"), Instant.parse("2026-11-02T07:30:00Z")),
                new OperatingSchedule.Window(Instant.parse("2026-11-02T08:30:00Z"), Instant.parse("2026-11-02T15:30:00Z")));
    }

    @Test
    void closedDayHasNoWindows() {
        Resource weekdays = resource("Asia/Kolkata", List.of(OperatingHours.of(DayOfWeek.MONDAY, "08:00", "18:00")));

        assertThat(OperatingSchedule.windowsOn(weekdays, LocalDate.of(2026, 11, 1))).isEmpty(); // a Sunday
    }

    @Test
    void midnightCloseEndsAtStartOfNextLocalDay() {
        Resource ny = resource("America/New_York", everyDay("07:00", "24:00"));

        OperatingSchedule.Window window = OperatingSchedule.windowsOn(ny, LocalDate.of(2026, 11, 2)).getFirst();

        assertThat(window.end()).isEqualTo(Instant.parse("2026-11-03T05:00:00Z")); // 00:00 EST
    }
}
