package com.smartbooking.resources;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Embeddable;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Objects;

/**
 * One weekly opening interval {@code [opens, closes)} in the resource's local time
 * (RES-08). Minutes after local midnight; {@code closesMinute = 1440} means "until
 * midnight". Overnight intervals are expressed as two intervals (until 1440 on one day,
 * from 0 on the next). Overlap between intervals of one resource is rejected by
 * {@link Resource} and by the {@code operating_hours_no_overlap} exclusion constraint.
 */
@Embeddable
public class OperatingHours {

    public static final int MINUTES_PER_DAY = 1440;

    @Convert(converter = DayOfWeekConverter.class)
    @Column(name = "day_of_week", nullable = false)
    private DayOfWeek dayOfWeek;

    @Column(name = "opens_minute", nullable = false)
    private int opensMinute;

    @Column(name = "closes_minute", nullable = false)
    private int closesMinute;

    protected OperatingHours() {
        // for JPA
    }

    public OperatingHours(DayOfWeek dayOfWeek, int opensMinute, int closesMinute) {
        this.dayOfWeek = Objects.requireNonNull(dayOfWeek);
        this.opensMinute = opensMinute;
        this.closesMinute = closesMinute;
    }

    /** Parses {@code HH:mm}; {@code 24:00} is accepted for closing times. */
    public static OperatingHours of(DayOfWeek day, String opens, String closes) {
        return new OperatingHours(day, parseMinute(opens), parseMinute(closes));
    }

    static int parseMinute(String value) {
        if ("24:00".equals(value)) {
            return MINUTES_PER_DAY;
        }
        LocalTime time = LocalTime.parse(value);
        return time.getHour() * 60 + time.getMinute();
    }

    public static String formatMinute(int minute) {
        return "%02d:%02d".formatted(minute / 60, minute % 60);
    }

    boolean isWellFormed() {
        return opensMinute >= 0 && closesMinute <= MINUTES_PER_DAY && opensMinute < closesMinute;
    }

    boolean overlaps(OperatingHours other) {
        return dayOfWeek == other.dayOfWeek && opensMinute < other.closesMinute && other.opensMinute < closesMinute;
    }

    public DayOfWeek dayOfWeek() {
        return dayOfWeek;
    }

    public int opensMinute() {
        return opensMinute;
    }

    public int closesMinute() {
        return closesMinute;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof OperatingHours other && dayOfWeek == other.dayOfWeek && opensMinute == other.opensMinute
                && closesMinute == other.closesMinute;
    }

    @Override
    public int hashCode() {
        return Objects.hash(dayOfWeek, opensMinute, closesMinute);
    }

    @Override
    public String toString() {
        return dayOfWeek + " " + formatMinute(opensMinute) + "-" + formatMinute(closesMinute);
    }
}
