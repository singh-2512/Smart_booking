package com.smartbooking.admin;

import com.smartbooking.bookings.BookingDtos.BookingResponse;
import com.smartbooking.bookings.BookingService;
import com.smartbooking.config.ApiProcess;
import com.smartbooking.web.PageQuery;
import com.smartbooking.web.PageResponse;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Administrator booking oversight and the audit log (UI-10, AUDIT-05). Admin role only. */
@ApiProcess
@RestController
@RequestMapping("/api/v1/admin")
public class AdminOversightController {

    private final AdminQueries queries;
    private final BookingService bookings;

    public AdminOversightController(AdminQueries queries, BookingService bookings) {
        this.queries = queries;
        this.bookings = bookings;
    }

    @GetMapping("/bookings")
    public PageResponse<AdminQueries.BookingRow> bookings(@RequestParam(required = false) UUID resourceId,
            @RequestParam(required = false) UUID userId, @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return queries.bookings(new AdminQueries.BookingFilter(resourceId, userId, status,
                from == null ? null : from.toInstant(), to == null ? null : to.toInstant()),
                PageQuery.of(page, size, null, AdminQueries.NO_SORT));
    }

    /** Administrative cancellation: any booking, ignoring the cancellation cut-off; audited as such. */
    @PostMapping("/bookings/{id}/cancel")
    public BookingResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return bookings.cancel(UUID.fromString(jwt.getSubject()), id, true);
    }

    @GetMapping("/audit")
    public PageResponse<AdminQueries.AuditRow> audit(@RequestParam(required = false) String entityType,
            @RequestParam(required = false) UUID entityId, @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return queries.audit(new AdminQueries.AuditFilter(entityType, entityId, actorId, action,
                from == null ? null : from.toInstant(), to == null ? null : to.toInstant()),
                PageQuery.of(page, size, null, AdminQueries.NO_SORT));
    }
}
