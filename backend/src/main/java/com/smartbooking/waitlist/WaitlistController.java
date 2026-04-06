package com.smartbooking.waitlist;

import com.smartbooking.bookings.BookingDtos.BookingResponse;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.ratelimit.RateLimited;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Waitlist endpoints (WAIT-01…08). Another user's entry is a 404. */
@ApiProcess
@RestController
@RequestMapping("/api/v1/waitlist")
public class WaitlistController {

    private static final PageQuery.SortSpec NO_SORT = new PageQuery.SortSpec(Map.of(), Sort.unsorted(), "id");

    private final WaitlistService waitlist;

    public WaitlistController(WaitlistService waitlist) {
        this.waitlist = waitlist;
    }

    public record JoinBody(@NotNull UUID resourceId, @NotNull OffsetDateTime startAt, @NotNull OffsetDateTime endAt) {
    }

    /**
     * Not keyed by {@code Idempotency-Key}: the unique index on active entries already makes a
     * retried join harmless (a repeat answers 409 {@code waitlist-duplicate}).
     */
    @RateLimited(value = "waitlist-user", by = RateLimited.By.USER)
    @PostMapping
    public ResponseEntity<WaitlistService.EntryResponse> join(@AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody JoinBody body) {
        WaitlistService.EntryResponse entry = waitlist.join(user(jwt),
                new WaitlistService.JoinRequest(body.resourceId(), body.startAt(), body.endAt()));
        return ResponseEntity.created(URI.create("/api/v1/waitlist/" + entry.id())).body(entry);
    }

    @GetMapping("/mine")
    public PageResponse<WaitlistService.EntryResponse> mine(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        PageQuery query = PageQuery.of(page, size, null, NO_SORT);
        return PageResponse.from(waitlist.mine(user(jwt), PageRequest.of(query.page(), query.size())), e -> e);
    }

    @GetMapping("/{id}")
    public WaitlistService.EntryResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return waitlist.get(user(jwt), id);
    }

    @DeleteMapping("/{id}")
    public WaitlistService.EntryResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return waitlist.cancel(user(jwt), id);
    }

    @PostMapping("/{id}/accept")
    public BookingResponse accept(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return waitlist.accept(user(jwt), id);
    }

    @PostMapping("/{id}/decline")
    public WaitlistService.EntryResponse decline(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return waitlist.decline(user(jwt), id);
    }

    private static UUID user(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
