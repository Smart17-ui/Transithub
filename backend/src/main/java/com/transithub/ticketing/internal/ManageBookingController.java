package com.transithub.ticketing.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;
import com.transithub.shared.web.ProblemCodes;
import com.transithub.shared.web.SlidingWindowRateLimiter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Manage booking, for passengers without an account (Release 3 §5.4). Reference + phone ask
 * for an SMS code; the code opens a 30-minute session (header {@value #SESSION_HEADER}).
 * Every call runs in the bus company's scope, found from the booking.
 */
@RestController
class ManageBookingController {

    static final String SESSION_HEADER = "X-Manage-Token";
    static final String WRONG_CODE = "wrong-code";

    private final ManageBookingService manage;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final SlidingWindowRateLimiter codes;
    private final SlidingWindowRateLimiter attempts;

    ManageBookingController(ManageBookingService manage, JdbcClient jdbc, Clock clock,
                            @Value("${transithub.bookings.codes-per-ten-minutes:5}") int codesPerTenMinutes,
                            @Value("${transithub.bookings.code-attempts-per-ten-minutes:20}") int attemptsPerTenMinutes) {
        this.manage = manage;
        this.jdbc = jdbc;
        this.clock = clock;
        this.codes = new SlidingWindowRateLimiter(clock, codesPerTenMinutes, Duration.ofMinutes(10));
        this.attempts = new SlidingWindowRateLimiter(clock, attemptsPerTenMinutes, Duration.ofMinutes(10));
    }

    record CodeRequest(@NotBlank @Size(max = 20) String reference, @NotBlank @Size(max = 20) String phone) {
    }

    record SessionRequest(@NotBlank @Size(max = 20) String reference, @NotBlank @Size(max = 20) String phone,
                          @NotBlank @Size(max = 10) String code) {
    }

    record NameRequest(@NotBlank @Size(max = 200) String name, @Nullable @Size(max = 50) String idNumber) {
    }

    private record Found(UUID bookingId, UUID companyId) {
    }

    /** Always the same answer, whether or not the reference and phone match a booking. */
    @PostMapping("/api/v1/public/manage/code")
    ResponseEntity<Map<String, String>> code(@Valid @RequestBody CodeRequest r, HttpServletRequest http) {
        limit(codes, http);
        Found found = byReference(r.reference());
        if (found != null) {
            asCompany(found.companyId(), () -> {
                manage.requestCode(found.bookingId(), r.phone());
                return null;
            });
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("message",
                "If the booking reference and phone number match a paid booking, we've sent a code by SMS to that phone."));
    }

    @PostMapping("/api/v1/public/manage/session")
    ManageBookingService.Session session(@Valid @RequestBody SessionRequest r, HttpServletRequest http) {
        limit(attempts, http);
        Found found = byReference(r.reference());
        if (found == null) {
            throw new ManageBookingService.WrongCodeException();
        }
        return asCompany(found.companyId(), () -> manage.startSession(found.bookingId(), r.phone(), r.code()));
    }

    @GetMapping("/api/v1/public/manage/booking")
    ManageBookingService.Managed view(@RequestHeader(name = SESSION_HEADER, required = false) String session) {
        Found found = bySession(session);
        return asCompany(found.companyId(), () -> manage.view(found.bookingId()));
    }

    @PostMapping("/api/v1/public/manage/tickets/{reference}/cancellation")
    ManageBookingService.Managed cancel(@PathVariable String reference,
                                        @RequestHeader(name = SESSION_HEADER, required = false) String session) {
        Found found = bySession(session);
        return asCompany(found.companyId(), () -> manage.cancel(found.bookingId(), reference));
    }

    @PostMapping("/api/v1/public/manage/tickets/{reference}/name")
    ManageBookingService.Managed name(@PathVariable String reference, @Valid @RequestBody NameRequest r,
                                      @RequestHeader(name = SESSION_HEADER, required = false) String session) {
        Found found = bySession(session);
        return asCompany(found.companyId(), () -> manage.changeName(found.bookingId(), reference, r.name(), r.idNumber()));
    }

    // --- helpers ------------------------------------------------------------------------

    /** Only to find whose booking it is (platform scope, read only); the rest runs in the company's scope. */
    private @Nullable Found byReference(String reference) {
        String ref = reference.strip().toUpperCase(Locale.ROOT);
        return TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql(
                        "SELECT id, company_id FROM booking WHERE reference = :ref")
                .param("ref", ref)
                .query((rs, n) -> new Found(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class)))
                .optional().orElse(null));
    }

    private Found bySession(@Nullable String session) {
        if (session == null || session.isBlank() || session.length() > 100) {
            throw new SessionEndedException();
        }
        Found found = TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                        SELECT a.booking_id, a.company_id FROM booking_access_code a
                         WHERE a.session_hash = :hash AND a.session_expires_at > :now
                        """)
                .param("hash", OnlineBookingService.sha256(session)).param("now", Timestamp.from(clock.instant()))
                .query((rs, n) -> new Found(rs.getObject("booking_id", UUID.class), rs.getObject("company_id", UUID.class)))
                .optional().orElse(null));
        if (found == null) {
            throw new SessionEndedException();
        }
        return found;
    }

    private static <T> T asCompany(UUID companyId, Supplier<T> work) {
        return TenantContext.callAs(TenantScope.company(companyId), work);
    }

    private static void limit(SlidingWindowRateLimiter limiter, HttpServletRequest http) {
        if (!limiter.tryAcquire(http.getRemoteAddr())) {
            throw new OnlineBookingController.TooManyRequestsException();
        }
    }

    static class SessionEndedException extends RuntimeException {
    }

    @ExceptionHandler(ManageBookingService.WrongCodeException.class)
    ProblemDetail wrongCode() {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Code not accepted",
                "The code is wrong or has expired. Check the SMS, or ask for a new code.", WRONG_CODE);
    }

    @ExceptionHandler(SessionEndedException.class)
    ProblemDetail sessionEnded() {
        return ProblemCodes.problem(HttpStatus.UNAUTHORIZED, "Please confirm it's you again",
                "For your safety this page closed after a while. Ask for a new SMS code.", "manage-session-ended");
    }

    @ExceptionHandler(TicketingRuleException.class)
    ProblemDetail rule(TicketingRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not possible", e.getMessage(),
                TicketingController.TICKETING_RULE);
    }

    @ExceptionHandler(OnlineBookingController.TooManyRequestsException.class)
    ProblemDetail tooMany() {
        return ProblemCodes.problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests",
                "Please wait a few minutes and try again.", "too-many-requests");
    }
}
