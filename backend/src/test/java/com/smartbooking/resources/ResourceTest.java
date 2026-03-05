package com.smartbooking.resources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.smartbooking.web.ApiException;
import java.time.DayOfWeek;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Domain rules of {@link Resource}, {@link BookingPolicy} and {@link OperatingHours}, without a database. */
class ResourceTest {

    static ResourceDetails details(String timezone, List<String> amenities) {
        return new ResourceDetails("Harbour Room", "Corner room", ResourceType.MEETING_ROOM, "Floor 3", 8, amenities,
                timezone);
    }

    @Test
    void normalisesAmenitiesAndTrimsText() {
        Resource resource = new Resource(
                new ResourceDetails("  Harbour Room ", null, ResourceType.MEETING_ROOM, " Floor 3 ", 8,
                        List.of(" Display", "display", "WHITEBOARD", " "), "Asia/Kolkata"),
                BookingPolicy.defaults(), List.of());

        assertThat(resource.getName()).isEqualTo("Harbour Room");
        assertThat(resource.getLocation()).isEqualTo("Floor 3");
        assertThat(resource.getDescription()).isEmpty();
        assertThat(resource.getAmenities()).containsExactly("display", "whiteboard");
    }

    @Test
    void acceptsRegionTimeZonesOnly() {
        assertThat(Resource.isRegionZone("Europe/London")).isTrue();
        assertThat(Resource.isRegionZone("America/Argentina/Buenos_Aires")).isTrue();
        assertThat(Resource.isRegionZone("+05:30")).isFalse();
        assertThat(Resource.isRegionZone("IST")).isFalse();
        assertThat(Resource.isRegionZone("Mars/Olympus_Mons")).isFalse();
        assertThat(Resource.isRegionZone("")).isFalse();
    }

    @Test
    void reportsEveryInvalidDetailAtOnce() {
        ResourceDetails bad = new ResourceDetails(" ", null, null, "", 0, List.of("Wi Fi!"), "Nowhere/Land");

        assertThatThrownBy(() -> new Resource(bad, BookingPolicy.defaults(), List.of()))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(fields(ex))
                        .containsExactlyInAnyOrder("name", "type", "location", "capacity", "amenities", "timezone"));
    }

    @Test
    void sortsOperatingHoursAndAllowsTouchingIntervalsAndMidnightClose() {
        Resource resource = new Resource(details("Asia/Kolkata", List.of()), BookingPolicy.defaults(), List.of(
                OperatingHours.of(DayOfWeek.TUESDAY, "13:00", "24:00"),
                OperatingHours.of(DayOfWeek.MONDAY, "09:00", "12:00"),
                OperatingHours.of(DayOfWeek.TUESDAY, "09:00", "13:00")));

        assertThat(resource.getOperatingHours()).extracting(OperatingHours::toString)
                .containsExactly("MONDAY 09:00-12:00", "TUESDAY 09:00-13:00", "TUESDAY 13:00-24:00");
    }

    @Test
    void rejectsOverlappingIntervalsOnTheSameDay() {
        List<OperatingHours> overlapping = List.of(
                OperatingHours.of(DayOfWeek.MONDAY, "09:00", "13:00"),
                OperatingHours.of(DayOfWeek.MONDAY, "12:00", "17:00"));

        assertThatThrownBy(() -> new Resource(details("Asia/Kolkata", List.of()), BookingPolicy.defaults(), overlapping))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(fields(ex)).containsExactly("operatingHours[1]"));
    }

    @Test
    void rejectsHoursOffTheSlotGridAndInvertedIntervals() {
        List<OperatingHours> hours = List.of(
                OperatingHours.of(DayOfWeek.MONDAY, "09:10", "12:00"),
                OperatingHours.of(DayOfWeek.FRIDAY, "18:00", "09:00"));

        assertThatThrownBy(() -> new Resource(details("Asia/Kolkata", List.of()), BookingPolicy.defaults(), hours))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(fields(ex)).containsExactly("operatingHours[0]", "operatingHours[1]"));
    }

    @Test
    void policyChangeMustKeepExistingHoursOnTheNewGrid() {
        Resource resource = new Resource(details("Asia/Kolkata", List.of()), BookingPolicy.defaults(),
                List.of(OperatingHours.of(DayOfWeek.MONDAY, "09:15", "12:00")));
        BookingPolicy hourly = new BookingPolicy(10, 30, 60, 60, 120, 30, 0);

        assertThatThrownBy(() -> resource.replacePolicy(hourly)).isInstanceOf(ApiException.class);
        assertThat(resource.getPolicy().slotMinutes()).isEqualTo(15);
    }

    @Test
    void policyRejectsInconsistentLimits() {
        assertThatThrownBy(() -> new BookingPolicy(0, 30, 7, 60, 30, 400, -1))
                .isInstanceOfSatisfying(ApiException.class, ex -> assertThat(fields(ex)).contains(
                        "policy.holdMinutes", "policy.slotMinutes", "policy.minBookingMinutes",
                        "policy.bookingHorizonDays", "policy.cancellationCutoffMinutes"));
    }

    @Test
    void policyRequiresLengthsAlignedToSlots() {
        assertThatThrownBy(() -> new BookingPolicy(10, 30, 30, 45, 120, 30, 0))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(fields(ex)).containsExactly("policy.slotMinutes"));
    }

    @Test
    void parsesAndFormatsMinutesIncludingMidnight() {
        assertThat(OperatingHours.parseMinute("00:00")).isZero();
        assertThat(OperatingHours.parseMinute("08:30")).isEqualTo(510);
        assertThat(OperatingHours.parseMinute("24:00")).isEqualTo(1440);
        assertThat(OperatingHours.formatMinute(1440)).isEqualTo("24:00");
    }

    @SuppressWarnings("unchecked")
    static List<String> fields(ApiException ex) {
        return ((List<Map<String, String>>) ex.properties().get("errors")).stream().map(e -> e.get("field")).toList();
    }
}
