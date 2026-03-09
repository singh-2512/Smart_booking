package com.smartbooking.resources;

import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;

/** Small builders for resources used by schedule and validator tests. */
final class ResourceFixtures {

    private ResourceFixtures() {
    }

    /** Same opening interval on every day of the week. */
    static List<OperatingHours> everyDay(String opens, String closes) {
        List<OperatingHours> hours = new ArrayList<>();
        for (DayOfWeek day : DayOfWeek.values()) {
            hours.add(OperatingHours.of(day, opens, closes));
        }
        return hours;
    }

    static Resource resource(String zone, BookingPolicy policy, List<OperatingHours> hours) {
        return new Resource(new ResourceDetails("Test room", "", ResourceType.MEETING_ROOM, "Floor 1", 4, List.of(),
                zone), policy, hours);
    }

    /** hold 10, offer 30, slot 15, length 30–240 min, horizon 60 days, no cancellation cut-off. */
    static Resource resource(String zone, List<OperatingHours> hours) {
        return resource(zone, BookingPolicy.defaults(), hours);
    }
}
