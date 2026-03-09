package com.smartbooking.resources;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/**
 * Turns a resource's weekly wall-clock opening hours into absolute instants for one local
 * date (RES-08, RES-14). This is the single place where local time meets the instant
 * timeline, so every daylight-saving rule is decided here, by {@code java.time}:
 *
 * <ul>
 *   <li>A day with a spring-forward transition is 23 hours long, a fall-back day 25 hours.
 *       Windows are computed per date, never by adding 24 hours.</li>
 *   <li>An opening or closing time inside a spring-forward gap (02:30 when clocks jump from
 *       02:00 to 03:00) does not exist; it is moved forward by the length of the gap (03:30).</li>
 *   <li>A time inside a fall-back overlap (01:30 occurs twice) resolves to the earlier
 *       offset, i.e. its first occurrence.</li>
 *   <li>{@code 24:00} is the start of the next local day, which is itself correct on DST days.</li>
 * </ul>
 */
public final class OperatingSchedule {

    private OperatingSchedule() {
    }

    /** A half-open instant interval {@code [start, end)}. */
    public record Window(Instant start, Instant end) {

        public boolean contains(Instant from, Instant to) {
            return !from.isBefore(start) && !to.isAfter(end);
        }
    }

    /** The resource's opening windows on {@code date} (in its own time zone), in time order. */
    public static List<Window> windowsOn(Resource resource, LocalDate date) {
        ZoneId zone = resource.getZone();
        return resource.getOperatingHours().stream()
                .filter(hours -> hours.dayOfWeek() == date.getDayOfWeek())
                .map(hours -> new Window(instant(date, hours.opensMinute(), zone), instant(date, hours.closesMinute(), zone)))
                .toList();
    }

    static Instant instant(LocalDate date, int minuteOfDay, ZoneId zone) {
        if (minuteOfDay == OperatingHours.MINUTES_PER_DAY) {
            return date.plusDays(1).atStartOfDay(zone).toInstant();
        }
        // atZone resolves gaps forward and overlaps to the earlier offset (ZonedDateTime.of rules).
        return date.atTime(LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)).atZone(zone).toInstant();
    }
}
