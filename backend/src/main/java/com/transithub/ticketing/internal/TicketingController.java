package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** The ticket office (Release 2 §5.3, §5.5). Clients send an Idempotency-Key with each sale. */
@RestController
@RequestMapping("/api/v1/ticketing")
class TicketingController {

    static final String TICKETING_RULE = "ticketing-rule";
    private static final String PHONE = "^\\+?[0-9 -]{7,20}$";

    private final FareService fares;
    private final SalesService sales;
    private final RefundService refunds;
    private final CounterCloseService counter;
    private final OverviewService overview;
    private final ReportService reports;

    TicketingController(FareService fares, SalesService sales, RefundService refunds, CounterCloseService counter,
                        OverviewService overview, ReportService reports) {
        this.fares = fares;
        this.sales = sales;
        this.refunds = refunds;
        this.counter = counter;
        this.overview = overview;
        this.reports = reports;
    }

    /** Sales report for a period (both days included, Zambia time). */
    @GetMapping("/reports")
    ReportService.Report report(
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate to) {
        return reports.report(from, to);
    }

    /** The company's day at a glance (workspace overview). */
    @GetMapping("/overview")
    OverviewService.Overview overview() {
        return overview.overview();
    }

    record CancelRequest(long version, @NotBlank @Size(max = 2000) String reason) {
    }

    record DecisionRequest(long version, boolean approve, @Size(max = 2000) @Nullable String note) {
    }

    record PaymentRequest(long version, @NotNull RefundService.PaidMethod method, @Size(max = 50) @Nullable String reference) {
    }

    record MoveRequest(long version, @NotNull UUID tripId, @Min(1) int seatNumber) {
    }

    record CloseRequest(@NotNull @jakarta.validation.constraints.DecimalMin("0") BigDecimal declaredCash) {
    }

    record ConfirmRequest(long version, @Size(max = 2000) @Nullable String differenceReason) {
    }

    record BackCaptureRequest(@NotNull @Valid SaleRequest sale, @NotBlank @Size(max = 30) String manualReceiptNumber) {
    }

    record PairPriceRequest(@Min(0) int fromPosition, @Min(1) int toPosition, @NotNull BigDecimal adult,
                            @Nullable BigDecimal child) {
    }

    record FaresRequest(@NotNull UUID routeId, @NotNull LocalDate validFrom, @NotEmpty List<@Valid PairPriceRequest> prices) {
    }

    record BandRequest(@Min(0) @Max(720) int hoursBefore, @Min(0) @Max(100) int percent) {
    }

    record PolicyRequest(long version, @NotNull List<@Valid BandRequest> bands) {
    }

    record OpenShiftRequest(@NotNull UUID officeId) {
    }

    record SaleRequest(@NotNull UUID tripId, @Min(0) int fromPosition, @Min(1) int toPosition, @Min(1) int seatNumber,
                       @NotBlank @Size(max = 200) String passengerName,
                       @Pattern(regexp = PHONE) @Nullable String passengerPhone,
                       @Size(max = 50) @Nullable String passengerIdNumber,
                       @NotBlank String passengerType, @NotNull SalesService.PaymentMethod paymentMethod,
                       @Size(max = 50) @Nullable String paymentReference) {

        SalesService.Sale toSale() {
            return new SalesService.Sale(tripId, fromPosition, toPosition, seatNumber, passengerName, passengerPhone,
                    passengerIdNumber, passengerType, paymentMethod, paymentReference);
        }
    }

    // --- fares and policy ------------------------------------------------------

    @GetMapping("/fares")
    List<FareService.Fare> fares(@RequestParam UUID routeId) {
        return fares.fares(routeId);
    }

    @PostMapping("/fares")
    ResponseEntity<List<FareService.Fare>> setFares(@Valid @RequestBody FaresRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(fares.setFares(r.routeId(), r.validFrom(),
                r.prices().stream().map(p -> new FareService.PairPrice(p.fromPosition(), p.toPosition(), p.adult(), p.child()))
                        .toList()));
    }

    @GetMapping("/refund-policy")
    FareService.RefundPolicy refundPolicy() {
        return fares.refundPolicy();
    }

    @PutMapping("/refund-policy")
    FareService.RefundPolicy setRefundPolicy(@Valid @RequestBody PolicyRequest r) {
        return fares.setRefundPolicy(r.bands().stream().map(b -> new FareService.Band(b.hoursBefore(), b.percent())).toList(),
                r.version());
    }

    // --- shifts, seats, sales --------------------------------------------------

    @PostMapping("/shifts")
    ResponseEntity<SalesService.Shift> openShift(@Valid @RequestBody OpenShiftRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sales.openShift(r.officeId()));
    }

    /** 204 when the agent has no unfinished shift. */
    @GetMapping("/shifts/current")
    ResponseEntity<SalesService.Shift> currentShift() {
        return sales.currentShift().map(ResponseEntity::ok).orElse(ResponseEntity.noContent().build());
    }

    @GetMapping("/trips/{tripId}/seats")
    SalesService.SeatMap seats(@PathVariable UUID tripId, @RequestParam int from, @RequestParam int to) {
        return sales.seatMap(tripId, from, to);
    }

    @GetMapping("/trips/{tripId}/tickets")
    List<SalesService.Ticket> tripTickets(@PathVariable UUID tripId) {
        return sales.tripTickets(tripId);
    }

    @PostMapping("/sales")
    ResponseEntity<SalesService.Ticket> sell(@Valid @RequestBody SaleRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sales.sell(r.toSale()));
    }

    @GetMapping("/tickets/{id}")
    ResponseEntity<SalesService.Ticket> ticket(@PathVariable UUID id) {
        return ResponseEntity.of(sales.ticket(id));
    }

    @GetMapping(path = "/tickets", params = "reference")
    ResponseEntity<SalesService.Ticket> byReference(@RequestParam String reference) {
        return ResponseEntity.of(sales.byReference(reference));
    }

    /** Tickets sold between two days (Zambia time); agents see only their own. */
    @GetMapping(path = "/tickets", params = "from")
    List<SalesService.Ticket> search(
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) @Nullable UUID soldBy, @RequestParam(required = false) @Nullable UUID officeId,
            @RequestParam(required = false) @Nullable String status, @RequestParam(required = false) @Nullable String q) {
        if (to.isBefore(from) || from.plusDays(92).isBefore(to)) {
            throw new TicketingRuleException("Choose a period of at most three months.");
        }
        return sales.search(from, to, soldBy, officeId, status, q);
    }

    // --- cancellations and refunds (§5.6) ---------------------------------------

    @GetMapping("/tickets/{id}/refund-quote")
    java.util.Map<String, BigDecimal> refundQuote(@PathVariable UUID id) {
        return java.util.Map.of("amount", refunds.quote(id));
    }

    @PostMapping("/tickets/{id}/cancellation")
    RefundService.Cancelled cancel(@PathVariable UUID id, @Valid @RequestBody CancelRequest r) {
        return refunds.cancel(id, r.version(), r.reason());
    }

    @GetMapping("/refunds")
    List<RefundService.Refund> refunds(@RequestParam(required = false) @Nullable String status) {
        return refunds.refunds(status);
    }

    @PostMapping("/refunds/{id}/decision")
    RefundService.Refund decide(@PathVariable UUID id, @Valid @RequestBody DecisionRequest r) {
        return refunds.decide(id, r.version(), r.approve(), r.note());
    }

    @PostMapping("/refunds/{id}/payment")
    RefundService.Refund pay(@PathVariable UUID id, @Valid @RequestBody PaymentRequest r) {
        return refunds.pay(id, r.version(), r.method(), r.reference());
    }

    @GetMapping("/to-resolve")
    List<SalesService.Ticket> toResolve() {
        return refunds.toResolve();
    }

    @PostMapping("/tickets/{id}/move")
    ResponseEntity<SalesService.Ticket> move(@PathVariable UUID id, @Valid @RequestBody MoveRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(refunds.move(id, r.version(), r.tripId(), r.seatNumber()));
    }

    // --- boarding (§5.7) --------------------------------------------------------

    @PostMapping("/tickets/{id}/boarding")
    SalesService.Ticket board(@PathVariable UUID id) {
        return counter.board(id);
    }

    // --- cash-up and back-capture (§5.8) ----------------------------------------

    @PostMapping("/shifts/current/closing")
    CounterCloseService.ShiftReview close(@Valid @RequestBody CloseRequest r) {
        return counter.close(r.declaredCash());
    }

    @GetMapping("/shifts")
    List<CounterCloseService.ShiftReview> shifts(@RequestParam(required = false) @Nullable String status) {
        return counter.shifts(status);
    }

    record OnBehalfRequest(@NotNull Long version, @NotNull @jakarta.validation.constraints.DecimalMin("0") BigDecimal declaredCash,
                           @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 2000) String reason) {
    }

    /** R2-14: a supervisor closes an absent agent's shift with the cash they counted. */
    @PostMapping("/shifts/{id}/closing-on-behalf")
    CounterCloseService.ShiftReview closeOnBehalf(@PathVariable UUID id, @Valid @RequestBody OnBehalfRequest r) {
        return counter.closeOnBehalf(id, r.version(), r.declaredCash(), r.reason());
    }

    @PostMapping("/shifts/{id}/confirmation")
    CounterCloseService.ShiftReview confirm(@PathVariable UUID id, @Valid @RequestBody ConfirmRequest r) {
        return counter.confirm(id, r.version(), r.differenceReason());
    }

    @PostMapping("/sales/back-capture")
    ResponseEntity<SalesService.Ticket> backCapture(@Valid @RequestBody BackCaptureRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(counter.backCapture(r.sale().toSale(), r.manualReceiptNumber()));
    }

    @ExceptionHandler(TicketingRuleException.class)
    ProblemDetail rule(TicketingRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", e.getMessage(), TICKETING_RULE);
    }
}
