package com.smartbooking.resources;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * A bookable resource with its policy and weekly operating hours (RES-01..12). Tables:
 * {@code V3__resources.sql}. All invariants are checked here with field-level messages and
 * again by database constraints.
 */
@Entity
@Table(name = "resources")
public class Resource {

    static final int MAX_AMENITIES = 30;
    private static final Pattern AMENITY = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false, length = 2000)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "resource_type", nullable = false, length = 32)
    private ResourceType type;

    @Column(nullable = false, length = 200)
    private String location;

    @Column(nullable = false)
    private int capacity;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "text[]")
    private List<String> amenities = new ArrayList<>();

    @Column(nullable = false, length = 64)
    private String timezone;

    @Column(nullable = false)
    private boolean active = true;

    @Column(name = "photo_key", length = 300)
    private String photoKey;

    @Embedded
    private BookingPolicy policy;

    @ElementCollection
    @CollectionTable(name = "resource_operating_hours", joinColumns = @JoinColumn(name = "resource_id"))
    @OrderBy("dayOfWeek ASC, opensMinute ASC")
    private List<OperatingHours> operatingHours = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Resource() {
        // for JPA
    }

    public Resource(ResourceDetails details, BookingPolicy policy, List<OperatingHours> operatingHours) {
        this.policy = Objects.requireNonNull(policy, "policy");
        applyDetails(details);
        replaceOperatingHours(operatingHours);
    }

    /** Replaces the descriptive fields; the policy and hours are unchanged. */
    public final void applyDetails(ResourceDetails details) {
        String cleanName = strip(details.name());
        String cleanLocation = strip(details.location());
        String cleanDescription = details.description() == null ? "" : details.description().strip();
        List<String> cleanAmenities = normaliseAmenities(details.amenities());
        String zone = strip(details.timezone());
        new Validation()
                .check(!cleanName.isEmpty() && cleanName.length() <= 120, "name", "must be 1 to 120 characters")
                .check(cleanDescription.length() <= 2000, "description", "must be at most 2000 characters")
                .check(details.type() != null, "type", "is required")
                .check(!cleanLocation.isEmpty() && cleanLocation.length() <= 200, "location",
                        "must be 1 to 200 characters")
                .check(details.capacity() >= 1 && details.capacity() <= 10000, "capacity", "must be between 1 and 10000")
                .check(cleanAmenities.size() <= MAX_AMENITIES, "amenities", "at most " + MAX_AMENITIES + " amenities")
                .check(cleanAmenities.stream().allMatch(a -> AMENITY.matcher(a).matches()), "amenities",
                        "each amenity must be 1 to 40 lowercase letters, digits or hyphens")
                .check(isRegionZone(zone), "timezone", "must be an IANA time zone such as Europe/London")
                .throwIfInvalid();
        this.name = cleanName;
        this.description = cleanDescription;
        this.type = details.type();
        this.location = cleanLocation;
        this.capacity = details.capacity();
        this.amenities = new ArrayList<>(cleanAmenities);
        this.timezone = ZoneId.of(zone).getId();
    }

    /**
     * Replaces the policy. Existing operating hours must still sit on the new slot grid,
     * otherwise availability could not be expressed in whole slots.
     */
    public void replacePolicy(BookingPolicy newPolicy) {
        validateHours(operatingHours, newPolicy.slotMinutes());
        this.policy = newPolicy;
    }

    public final void replaceOperatingHours(List<OperatingHours> hours) {
        List<OperatingHours> copy = new ArrayList<>(hours == null ? List.of() : hours);
        validateHours(copy, policy.slotMinutes());
        copy.sort(Comparator.comparing(OperatingHours::dayOfWeek).thenComparingInt(OperatingHours::opensMinute));
        // Mutate the managed collection in place so Hibernate tracks the change.
        this.operatingHours.clear();
        this.operatingHours.addAll(copy);
    }

    public void deactivate() {
        this.active = false;
    }

    public void activate() {
        this.active = true;
    }

    public void setPhotoKey(String photoKey) {
        this.photoKey = photoKey;
    }

    private static void validateHours(List<OperatingHours> hours, int slotMinutes) {
        Validation validation = new Validation();
        for (int i = 0; i < hours.size(); i++) {
            OperatingHours h = hours.get(i);
            String field = "operatingHours[" + i + "]";
            validation.check(h.isWellFormed(), field, "must open before it closes, within 00:00 and 24:00");
            validation.check(h.opensMinute() % slotMinutes == 0 && h.closesMinute() % slotMinutes == 0, field,
                    "opening and closing times must be multiples of " + slotMinutes + " minutes");
            for (int j = 0; j < i; j++) {
                validation.check(!h.overlaps(hours.get(j)), field, "overlaps " + hours.get(j));
            }
        }
        validation.throwIfInvalid();
    }

    /** Trimmed, lower-cased, de-duplicated, order preserved. */
    static List<String> normaliseAmenities(List<String> amenities) {
        if (amenities == null) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String amenity : amenities) {
            if (amenity != null && !amenity.isBlank()) {
                unique.add(amenity.strip().toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(unique);
    }

    /**
     * Only region-based IANA ids (Europe/London), not fixed offsets (+05:30) or legacy
     * three-letter ids: a resource's local rules, including DST, come from its region.
     */
    static boolean isRegionZone(String zone) {
        if (zone.isEmpty() || !zone.contains("/")) {
            return false;
        }
        try {
            return ZoneId.of(zone).getId().equals(zone);
        } catch (DateTimeException e) {
            return false;
        }
    }

    private static String strip(String value) {
        return value == null ? "" : value.strip();
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public ResourceType getType() {
        return type;
    }

    public String getLocation() {
        return location;
    }

    public int getCapacity() {
        return capacity;
    }

    public List<String> getAmenities() {
        return Collections.unmodifiableList(amenities);
    }

    public ZoneId getZone() {
        return ZoneId.of(timezone);
    }

    public boolean isActive() {
        return active;
    }

    public String getPhotoKey() {
        return photoKey;
    }

    public BookingPolicy getPolicy() {
        return policy;
    }

    public List<OperatingHours> getOperatingHours() {
        return Collections.unmodifiableList(operatingHours);
    }

    public long getVersion() {
        return version;
    }
}
