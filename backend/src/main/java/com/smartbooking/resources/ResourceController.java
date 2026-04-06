package com.smartbooking.resources;

import com.smartbooking.cache.CatalogueCache;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.resources.ResourceDtos.Availability;
import com.smartbooking.resources.ResourceDtos.ResourceDetail;
import com.smartbooking.resources.ResourceDtos.ResourceSummary;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public catalogue for signed-in users: search, details and availability (RES-13, UI-02/03). */
@ApiProcess
@RestController
@RequestMapping("/api/v1/resources")
public class ResourceController {

    private final ResourceSearch search;
    private final ResourceService resources;
    private final CatalogueCache cache;

    public ResourceController(ResourceSearch search, ResourceService resources, CatalogueCache cache) {
        this.search = search;
        this.resources = resources;
        this.cache = cache;
    }

    /** {@code ?q=&type=&minCapacity=&amenity=a&amenity=b&location=&page=&size=&sort=name,asc}. Active only. */
    @GetMapping
    public PageResponse<ResourceSummary> search(@RequestParam(required = false) String q,
            @RequestParam(required = false) ResourceType type, @RequestParam(required = false) Integer minCapacity,
            @RequestParam(name = "amenity", required = false) List<String> amenities,
            @RequestParam(required = false) String location, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
        PageQuery pageQuery = PageQuery.of(page, size, sort, ResourceSearch.SORT);
        List<String> sortedAmenities = amenities == null ? List.of() : amenities.stream().sorted().toList();
        String key = String.join("|", "q=" + q, "type=" + type, "minCapacity=" + minCapacity,
                "amenities=" + sortedAmenities, "location=" + location, "page=" + page, "size=" + size, "sort=" + sort);
        return cache.search(key, () -> search.search(
                new ResourceSearch.Criteria(q, type, minCapacity, amenities, location, false), pageQuery));
    }

    @GetMapping("/{id}")
    public ResourceDetail detail(@PathVariable UUID id) {
        return cache.resource(id, () -> resources.detail(id, false));
    }

    /**
     * Calendar slots for {@code days} (1–7) local dates from {@code date} (default today in the
     * resource's zone). {@code no-store}: availability changes every moment and is never
     * authoritative — the hold request decides.
     */
    @GetMapping("/{id}/availability")
    public ResponseEntity<Availability> availability(@PathVariable UUID id,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(defaultValue = "1") int days) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(resources.availability(id, date, days));
    }
}
