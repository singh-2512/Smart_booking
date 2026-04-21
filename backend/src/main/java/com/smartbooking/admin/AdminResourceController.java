package com.smartbooking.admin;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.resources.ResourceDtos.BlackoutRequest;
import com.smartbooking.resources.ResourceDtos.BlackoutResponse;
import com.smartbooking.resources.ResourceDtos.ResourceDetail;
import com.smartbooking.resources.ResourceDtos.ResourceRequest;
import com.smartbooking.resources.ResourceDtos.ResourceSummary;
import com.smartbooking.resources.ResourcePhotoService;
import com.smartbooking.resources.ResourceSearch;
import com.smartbooking.resources.ResourceService;
import com.smartbooking.resources.ResourceType;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Resource administration (RES-01, RES-09/10, UI-09). Every path is under
 * {@code /api/v1/admin/**}, which {@code SecurityConfig} restricts to {@code ROLE_ADMIN}.
 */
@ApiProcess
@RestController
@RequestMapping("/api/v1/admin/resources")
public class AdminResourceController {

    private final ResourceService resources;
    private final ResourceSearch search;

    private final ResourcePhotoService photos;

    public AdminResourceController(ResourceService resources, ResourceSearch search, ResourcePhotoService photos) {
        this.resources = resources;
        this.search = search;
        this.photos = photos;
    }

    @GetMapping
    public PageResponse<ResourceSummary> list(@RequestParam(required = false) String q,
            @RequestParam(required = false) ResourceType type, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size, @RequestParam(required = false) String sort) {
        return search.search(new ResourceSearch.Criteria(q, type, null, null, null, true),
                PageQuery.of(page, size, sort, ResourceSearch.SORT));
    }

    @GetMapping("/{id}")
    public ResourceDetail get(@PathVariable UUID id) {
        return resources.detail(id, true);
    }

    @PostMapping
    public ResponseEntity<ResourceDetail> create(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ResourceRequest request) {
        ResourceDetail created = resources.create(admin(jwt), request);
        return ResponseEntity.created(URI.create("/api/v1/admin/resources/" + created.id())).body(created);
    }

    /** Full replacement; {@code version} must match (409 {@code resource-modified} otherwise). */
    @PutMapping("/{id}")
    public ResourceDetail update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody ResourceRequest request) {
        return resources.update(admin(jwt), id, request);
    }

    @PostMapping("/{id}/disable")
    public ResourceDetail disable(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return resources.setActive(admin(jwt), id, false);
    }

    @PostMapping("/{id}/enable")
    public ResourceDetail enable(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return resources.setActive(admin(jwt), id, true);
    }

    @GetMapping("/{id}/blackouts")
    public List<BlackoutResponse> blackouts(@PathVariable UUID id,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to) {
        return resources.blackouts(id, from.toInstant(), to.toInstant());
    }

    @PostMapping("/{id}/blackouts")
    public ResponseEntity<BlackoutResponse> addBlackout(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody BlackoutRequest request) {
        BlackoutResponse created = resources.addBlackout(admin(jwt), id, request);
        return ResponseEntity.created(URI.create("/api/v1/admin/resources/" + id + "/blackouts/" + created.id()))
                .body(created);
    }

    @DeleteMapping("/{id}/blackouts/{blackoutId}")
    public ResponseEntity<Void> deleteBlackout(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @PathVariable UUID blackoutId) {
        resources.deleteBlackout(admin(jwt), id, blackoutId);
        return ResponseEntity.noContent().build();
    }

    /**
     * Replaces the photograph (RES-12). The body is the raw image (JPEG, PNG or WebP, at most
     * {@code app.media.max-photo-size}); its leading bytes must match the declared type.
     */
    @PutMapping(path = "/{id}/photo", consumes = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE, "image/webp"})
    public ResourceDetail replacePhoto(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @RequestHeader(HttpHeaders.CONTENT_TYPE) MediaType contentType, @RequestBody byte[] content) {
        return photos.replace(admin(jwt), id, contentType, content);
    }

    @DeleteMapping("/{id}/photo")
    public ResourceDetail removePhoto(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return photos.remove(admin(jwt), id);
    }

    static UUID admin(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
