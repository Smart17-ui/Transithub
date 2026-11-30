package com.transithub.ticketing.internal;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.marketplace.OnlineSalesDirectory;
import com.transithub.shared.payment.MobileMoneyCollections;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;
import com.transithub.shared.web.ProblemCodes;
import com.transithub.shared.web.SlidingWindowRateLimiter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The passenger's side of an online booking (Release 3 §5.2–5.3). No sign-in: the seat map
 * and the hold are reached through a trip on the public marketplace, and a booking through
 * its secret access token (header {@value #TOKEN_HEADER}). Each call runs in the bus
 * company's own scope, so the booking is the company's (R-40) and row-level security applies.
 */
@RestController
class OnlineBookingController {

    static final String TOKEN_HEADER = "X-Booking-Token";
    static final String NOT_FOUND = "booking-not-found";

    private final OnlineBookingService bookings;
    private final OnlinePaymentService payments;
    private final OnlineSalesDirectory online;
    private final JdbcClient jdbc;
    private final SlidingWindowRateLimiter lookups;
    private final SlidingWindowRateLimiter holds;

    OnlineBookingController(OnlineBookingService bookings, OnlinePaymentService payments, OnlineSalesDirectory online,
                            JdbcClient jdbc, Clock clock,
                            @Value("${transithub.bookings.lookups-per-minute:60}") int lookupsPerMinute,
                            @Value("${transithub.bookings.holds-per-ten-minutes:10}") int holdsPerTenMinutes) {
        this.bookings = bookings;
        this.payments = payments;
        this.online = online;
        this.jdbc = jdbc;
        this.lookups = new SlidingWindowRateLimiter(clock, lookupsPerMinute, Duration.ofMinutes(1));
        this.holds = new SlidingWindowRateLimiter(clock, holdsPerTenMinutes, Duration.ofMinutes(10));
    }

    record PassengerRequest(int seatNumber, @NotBlank @Size(max = 200) String name, @NotBlank String type,
                            @Nullable @Size(max = 50) String idNumber) {
    }

    record HoldRequest(@NotNull UUID tripId, int fromPosition, int toPosition, @NotBlank @Size(max = 20) String phone,
                       @NotNull @Size(min = 1, max = OnlineBookingService.MAX_SEATS) List<@Valid PassengerRequest> passengers) {
    }

    @GetMapping("/api/v1/public/trips/{tripId}/seats")
    OnlineBookingService.PublicSeatMap seats(@PathVariable UUID tripId, @RequestParam int from, @RequestParam int to,
                                             HttpServletRequest http) {
        limit(lookups, http);
        UUID company = companyOfTrip(tripId);
        return asCompany(company, () -> bookings.seatMap(company, tripId, from, to));
    }

    @PostMapping("/api/v1/public/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    OnlineBookingService.Held hold(@Valid @RequestBody HoldRequest r, HttpServletRequest http) {
        limit(holds, http);
        UUID company = companyOfTrip(r.tripId());
        List<OnlineBookingService.PassengerInput> passengers = r.passengers().stream()
                .map(p -> new OnlineBookingService.PassengerInput(p.seatNumber(), p.name(), p.type(), p.idNumber())).toList();
        return asCompany(company, () -> bookings.hold(company,
                new OnlineBookingService.HoldRequest(r.tripId(), r.fromPosition(), r.toPosition(), r.phone(), passengers)));
    }

    @GetMapping("/api/v1/public/bookings/{id}")
    OnlineBookingService.Booking view(@PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token,
                                      HttpServletRequest http) {
        limit(lookups, http);
        UUID company = companyOfBooking(id);
        return asCompany(company, () -> bookings.view(id, token));
    }

    @PostMapping("/api/v1/public/bookings/{id}/release")
    OnlineBookingService.Booking release(@PathVariable UUID id,
                                         @RequestHeader(name = TOKEN_HEADER, required = false) String token,
                                         HttpServletRequest http) {
        limit(lookups, http);
        UUID company = companyOfBooking(id);
        return asCompany(company, () -> bookings.release(id, token));
    }

    /** The payer's network and number; the amount and the destination are never taken from the request. */
    record PayRequest(@NotNull MobileMoneyCollections.Network network, @Nullable @Size(max = 20) String payerPhone) {
    }

    @PostMapping("/api/v1/public/bookings/{id}/payment")
    OnlineBookingService.Booking pay(@PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token,
                                     @Valid @RequestBody PayRequest r, HttpServletRequest http) {
        limit(holds, http);
        UUID company = companyOfBooking(id);
        return asCompany(company, () -> payments.pay(id, token, r.network(), r.payerPhone()));
    }

    /** The passenger's page asks every few seconds while the prompt is on their phone. */
    @PostMapping("/api/v1/public/bookings/{id}/check")
    OnlineBookingService.Booking check(@PathVariable UUID id, @RequestHeader(name = TOKEN_HEADER, required = false) String token,
                                       HttpServletRequest http) {
        limit(lookups, http);
        UUID company = companyOfBooking(id);
        return asCompany(company, () -> payments.refresh(id, token));
    }

    /**
     * The link in the passenger's SMS: shows the booking's tickets, nothing else. Anyone with
     * the link can see them (as with a printed ticket); it can't pay, cancel or change anything.
     */
    @GetMapping("/api/v1/public/tickets/{link}")
    OnlineBookingService.TicketSet tickets(@PathVariable String link, HttpServletRequest http) {
        limit(lookups, http);
        record Found(UUID bookingId, UUID companyId) {
        }
        Found found = link.length() > 100 ? null : TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT id, company_id FROM booking WHERE ticket_link_hash = :hash
                """).param("hash", OnlineBookingService.sha256(link))
                .query((rs, n) -> new Found(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class)))
                .optional().orElse(null));
        if (found == null) {
            throw new OnlineBookingService.BookingNotFoundException();
        }
        return asCompany(found.companyId(), () -> bookings.ticketSet(found.bookingId()));
    }

    // --- helpers ----------------------------------------------------------------------

    private UUID companyOfTrip(UUID tripId) {
        return online.companyOfPublishedTrip(tripId)
                .orElseThrow(() -> new TicketingRuleException("This trip isn't on sale online."));
    }

    /** Only to find whose booking it is; everything else is done in that company's scope. */
    private UUID companyOfBooking(UUID bookingId) {
        return TenantContext.callAs(TenantScope.platform(), () ->
                jdbc.sql("SELECT company_id FROM booking WHERE id = :id").param("id", bookingId).query(UUID.class).optional())
                .orElseThrow(OnlineBookingService.BookingNotFoundException::new);
    }

    private static <T> T asCompany(UUID companyId, Supplier<T> work) {
        return TenantContext.callAs(TenantScope.company(companyId), work);
    }

    private static void limit(SlidingWindowRateLimiter limiter, HttpServletRequest http) {
        if (!limiter.tryAcquire(http.getRemoteAddr())) {
            throw new TooManyRequestsException();
        }
    }

    static class TooManyRequestsException extends RuntimeException {
    }

    @ExceptionHandler(TicketingRuleException.class)
    ProblemDetail rule(TicketingRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not possible", e.getMessage(),
                TicketingController.TICKETING_RULE);
    }

    @ExceptionHandler(OnlineBookingService.BookingNotFoundException.class)
    ProblemDetail notFound() {
        return ProblemCodes.problem(HttpStatus.NOT_FOUND, "Booking not found",
                "We couldn't find this booking. Open it from the link on this device, or start again.", NOT_FOUND);
    }

    @ExceptionHandler(TooManyRequestsException.class)
    ProblemDetail tooMany() {
        return ProblemCodes.problem(HttpStatus.TOO_MANY_REQUESTS, "Too many requests",
                "Please wait a few minutes and try again.", "too-many-requests");
    }
}
