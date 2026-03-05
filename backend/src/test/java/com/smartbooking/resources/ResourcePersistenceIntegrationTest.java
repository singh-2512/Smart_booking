package com.smartbooking.resources;

import static org.assertj.core.api.Assertions.assertThat;

import com.smartbooking.support.IntegrationTest;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** JPA mapping of resources, hours and blackouts against PostgreSQL, plus the demo seed. */
class ResourcePersistenceIntegrationTest extends IntegrationTest {

    private static final UUID HARBOUR_ROOM = UUID.fromString("00000000-0000-7000-8000-000000000001");
    private static final UUID HUDSON_STUDIO = UUID.fromString("00000000-0000-7000-8000-000000000006");

    @Autowired
    ResourceRepository resources;

    @Autowired
    BlackoutRepository blackouts;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void roundTripsAllFieldsIncludingAmenityArrayAndOrderedHours() {
        Resource saved = tx.execute(status -> resources.saveAndFlush(new Resource(
                new ResourceDetails("Studio A", "Recording studio", ResourceType.COWORKING_SPACE, "Floor 9", 3,
                        List.of("Soundproofing", "monitor"), "Europe/London"),
                new BookingPolicy(5, 20, 30, 60, 180, 30, 120),
                List.of(OperatingHours.of(DayOfWeek.WEDNESDAY, "10:00", "24:00"),
                        OperatingHours.of(DayOfWeek.MONDAY, "08:00", "12:00")))));

        Resource loaded = tx.execute(status -> {
            Resource r = resources.findWithHoursById(saved.getId()).orElseThrow();
            r.getOperatingHours().size(); // initialise inside the transaction
            return r;
        });

        assertThat(loaded.getId().version()).isEqualTo(7);
        assertThat(loaded.getAmenities()).containsExactly("soundproofing", "monitor");
        assertThat(loaded.getZone()).isEqualTo(ZoneId.of("Europe/London"));
        assertThat(loaded.getPolicy().holdMinutes()).isEqualTo(5);
        assertThat(loaded.getPolicy().cancellationCutoffMinutes()).isEqualTo(120);
        assertThat(loaded.getOperatingHours()).extracting(OperatingHours::toString)
                .containsExactly("MONDAY 08:00-12:00", "WEDNESDAY 10:00-24:00");
        assertThat(jdbc.queryForObject("SELECT amenities @> ARRAY['monitor'] FROM resources WHERE id = ?",
                Boolean.class, saved.getId())).isTrue();
    }

    @Test
    void replacingHoursRewritesTheCollection() {
        UUID id = tx.execute(status -> resources.saveAndFlush(new Resource(
                ResourceTest.details("Asia/Kolkata", List.of()), BookingPolicy.defaults(),
                List.of(OperatingHours.of(DayOfWeek.MONDAY, "09:00", "17:00")))).getId());

        tx.executeWithoutResult(status -> resources.findWithHoursById(id).orElseThrow().replaceOperatingHours(List.of(
                OperatingHours.of(DayOfWeek.MONDAY, "09:00", "12:00"),
                OperatingHours.of(DayOfWeek.MONDAY, "13:00", "17:00"))));

        assertThat(jdbc.queryForList(
                "SELECT opens_minute FROM resource_operating_hours WHERE resource_id = ? ORDER BY opens_minute",
                Integer.class, id)).containsExactly(540, 780);
    }

    @Test
    void findsOnlyBlackoutsOverlappingAHalfOpenWindow() {
        UUID id = tx.execute(status -> resources.saveAndFlush(new Resource(
                ResourceTest.details("Europe/London", List.of()), BookingPolicy.defaults(), List.of())).getId());
        Instant nine = Instant.parse("2026-11-02T09:00:00Z");
        Instant ten = Instant.parse("2026-11-02T10:00:00Z");
        Instant eleven = Instant.parse("2026-11-02T11:00:00Z");
        tx.executeWithoutResult(status -> {
            blackouts.save(new Blackout(id, nine, ten, "Cleaning"));
            blackouts.save(new Blackout(id, eleven, eleven.plusSeconds(3600), "Inspection"));
        });

        assertThat(blackouts.findOverlapping(id, ten, eleven)).isEmpty(); // both only touch the window
        assertThat(blackouts.findOverlapping(id, nine.plusSeconds(1800), ten.plusSeconds(1800)))
                .extracting(Blackout::getReason).containsExactly("Cleaning");
        assertThat(blackouts.findOverlapping(id, nine, eleven.plusSeconds(60)))
                .extracting(Blackout::getReason).containsExactly("Cleaning", "Inspection");
    }

    @Test
    void demoSeedIsLoadedWithTimeZonesHoursAndBlackout() {
        Integer seeded = jdbc.queryForObject(
                "SELECT count(*) FROM resources WHERE id::text LIKE '00000000-0000-7000-8000-00000000000_'",
                Integer.class);
        assertThat(seeded).isEqualTo(7);
        assertThat(jdbc.queryForList("SELECT DISTINCT timezone FROM resources WHERE id::text LIKE "
                + "'00000000-0000-7000-8000-00000000000_' ORDER BY 1", String.class))
                .containsExactly("America/New_York", "Asia/Kolkata", "Europe/London");

        Resource hudson = tx.execute(status -> {
            Resource r = resources.findWithHoursById(HUDSON_STUDIO).orElseThrow();
            r.getOperatingHours().size();
            return r;
        });
        assertThat(hudson.getOperatingHours()).hasSize(6).contains(new OperatingHours(DayOfWeek.FRIDAY, 420, 1440));

        assertThat(blackouts.findOverlapping(HARBOUR_ROOM, Instant.parse("2026-12-25T00:00:00Z"),
                Instant.parse("2026-12-25T01:00:00Z"))).hasSize(1);
    }
}
