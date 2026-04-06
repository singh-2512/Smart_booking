package com.smartbooking.bookings;

import com.smartbooking.bookings.BookingDtos.BookingResponse;
import com.smartbooking.bookings.BookingDtos.CreateHoldRequest;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.idempotency.IdempotencyService;
import com.smartbooking.ratelimit.RateLimited;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Customer booking endpoints. The caller's identity comes only from the verified token. */
@ApiProcess
@RestController
@RequestMapping("/api/v1/bookings")
public class BookingController {

    /** Fixed ordering per scope; only paging is client-controlled. */
    private static final PageQuery.SortSpec NO_CLIENT_SORT = new PageQuery.SortSpec(Map.of(), Sort.unsorted(), "id");

    private final BookingService bookingService;

    public BookingController(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    /**
     * Places a temporary hold. Requires {@code Idempotency-Key}: a retried request with the same
     * key and body returns the original 201 (header {@code Idempotency-Replayed: true}) instead
     * of creating a second hold.
     */
    @RateLimited(value = "hold-user", by = RateLimited.By.USER)
    @PostMapping("/holds")
    public ResponseEntity<Object> createHold(Authentication authentication,
            @RequestHeader(name = IdempotencyService.HEADER, required = false) String idempotencyKey,
            @Valid @RequestBody CreateHoldRequest request) {
        IdempotencyService.Result result = bookingService.createHold(userId(authentication), request, idempotencyKey);
        String bookingId = result.body().get("id").asString();
        return ResponseEntity.status(result.status())
                .location(URI.create("/api/v1/bookings/" + bookingId))
                .header("Idempotency-Replayed", Boolean.toString(result.replayed()))
                .body(result.body());
    }

    /** Confirms the caller's hold. Naturally idempotent: confirming a confirmed booking returns it unchanged. */
    @PostMapping("/{id}/confirm")
    public BookingResponse confirm(Authentication authentication, @PathVariable UUID id) {
        return bookingService.confirm(userId(authentication), id);
    }

    /** Cancels the caller's hold or booking. Naturally idempotent. */
    @PostMapping("/{id}/cancel")
    public BookingResponse cancel(Authentication authentication, @PathVariable UUID id) {
        return bookingService.cancel(userId(authentication), id, false);
    }

    @GetMapping("/{id}")
    public BookingResponse get(Authentication authentication, @PathVariable UUID id) {
        return bookingService.get(userId(authentication), isAdmin(authentication), id);
    }

    /** {@code when=upcoming} (default, soonest first) or {@code when=past} (most recent first). */
    @GetMapping("/mine")
    public PageResponse<BookingResponse> mine(Authentication authentication,
            @RequestParam(defaultValue = "upcoming") String when,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        PageQuery query = PageQuery.of(page, size, null, NO_CLIENT_SORT);
        boolean upcoming = !"past".equalsIgnoreCase(when);
        return PageResponse.from(bookingService.mine(userId(authentication), upcoming,
                PageRequest.of(query.page(), query.size())), b -> b);
    }

    static UUID userId(Authentication authentication) {
        return UUID.fromString(((Jwt) authentication.getPrincipal()).getSubject());
    }

    static boolean isAdmin(Authentication authentication) {
        return authentication.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
