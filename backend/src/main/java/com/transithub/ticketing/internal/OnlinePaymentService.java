package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.transithub.identity.Permission;
import com.transithub.identity.StaffAlerts;
import com.transithub.marketplace.OnlineSalesDirectory;
import com.transithub.operations.TripDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;
import com.transithub.shared.notification.NotificationOutbox;
import com.transithub.shared.payment.MobileMoneyCollections;
import com.transithub.shared.payment.MobileMoneyCollections.Network;
import com.transithub.shared.storage.SecretSealer;

/**
 * Release 3 step 3d: paying for an online booking and issuing its tickets (spec §5.3,
 * §5.5a; R3-1, R3-3, R3-13..15; BP-03 D, F, K). The rules that protect the money:
 * <ul>
 *   <li>The amount is the booking's total, fixed when the seats were held; the destination
 *       is the company's verified payout account, read from TransitHub's own records at the
 *       moment of the request. Nothing the browser sends can change either (AC-R3-SEC-01).</li>
 *   <li>The payment is recorded <em>before</em> the prompt is sent, with our reference (the
 *       payment id) sent along, so no prompt reaches a phone without a record to match it.</li>
 *   <li>A payment counts only when TransitHub asks the provider itself and the answer matches
 *       the amount. Pending is never paid (BP-03 D, AC-R3-SEC-02).</li>
 *   <li>Each check locks the payment row, so two checks at once (the passenger's page and the
 *       background job) cannot both issue tickets; a booking has at most one confirmed payment
 *       (database rule).</li>
 *   <li>Giving up on a silent payment ({@code TIMED_OUT}) frees the passenger to try again, but
 *       TransitHub keeps asking the provider for {@link #WATCH_PERIOD}. Money confirmed late gets
 *       seats or a full refund (R3-3); money that can't buy tickets (a second payment, a wrong
 *       amount) is refunded in full to the number that paid ({@code UNMATCHED}, R3-14). Money is
 *       never left without a ticket or a refund.</li>
 * </ul>
 */
@Service
@Transactional
class OnlinePaymentService {

    private static final Logger log = LoggerFactory.getLogger(OnlinePaymentService.class);

    /** A request the provider never answers is given up after this long (the passenger may try again). */
    static final Duration PAYMENT_TIMEOUT = Duration.ofMinutes(30);

    /** How long TransitHub keeps asking about a payment it stopped waiting for; then staff reconcile it by hand. */
    static final Duration WATCH_PERIOD = Duration.ofDays(2);

    /**
     * A payment whose request the provider says it never got is given up after this long, so a
     * passenger isn't left waiting for a prompt that will never come. Longer than any provider
     * call may take, so a request still on its way isn't mistaken for a lost one.
     */
    static final Duration NOT_SENT_GRACE = Duration.ofMinutes(2);

    private final JdbcClient jdbc;
    private final ObjectProvider<MobileMoneyCollections> providers;
    private final OnlineBookingService bookings;
    private final SalesService sales;
    private final RefundService refunds;
    private final OnlineSalesDirectory online;
    private final TripDirectory trips;
    private final AuditRecorder audit;
    private final NotificationOutbox outbox;
    private final SecretSealer sealer;
    private final StaffAlerts alerts;
    private final Clock clock;
    private final TransactionTemplate tx;

    OnlinePaymentService(JdbcClient jdbc, ObjectProvider<MobileMoneyCollections> providers, OnlineBookingService bookings,
                         SalesService sales, RefundService refunds, OnlineSalesDirectory online, TripDirectory trips,
                         AuditRecorder audit, NotificationOutbox outbox, SecretSealer sealer, StaffAlerts alerts,
                         Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.providers = providers;
        this.bookings = bookings;
        this.sales = sales;
        this.refunds = refunds;
        this.online = online;
        this.trips = trips;
        this.audit = audit;
        this.outbox = outbox;
        this.sealer = sealer;
        this.alerts = alerts;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    private record BookingRow(UUID id, UUID companyId, UUID tripId, int from, int to, String phone, long total,
                              String status, Instant heldUntil) {
    }

    private record PaymentRow(UUID id, UUID bookingId, String status, String provider, String network, String payerPhone,
                              long amount, @Nullable String providerReference, Instant requestedAt) {
    }

    private record Passenger(int seat, String name, String type, @Nullable String idNumber, long price) {
    }

    /** A payment recorded and about to be sent to the provider. */
    private record Requested(UUID paymentId, UUID bookingId, UUID companyId, Network network, String phone, long amount,
                             MobileMoneyCollections.Payee payee) {
    }

    /**
     * Whether the provider has a request of ours: found (with its reference), not found (the
     * provider says it never got it), or unknown (the provider couldn't be asked).
     */
    private record Lookup(@Nullable String reference, boolean answered) {
        static final Lookup NOT_FOUND = new Lookup(null, true);
        static final Lookup UNKNOWN = new Lookup(null, false);

        boolean found() {
            return reference != null;
        }

        boolean notFound() {
            return reference == null && answered;
        }
    }

    /** The provider's answer about a payment (null when there is none), and whether it says it never got the request. */
    private record Answer(MobileMoneyCollections.@Nullable Status status, boolean neverArrived) {
        static final Answer NONE = new Answer(null, false);
    }

    // --- the passenger pays -------------------------------------------------------------

    /**
     * Sends the payment prompt to the payer's phone. The payer may be someone else than the
     * booking's contact (a relative paying), on the network their number belongs to.
     *
     * <p>Three short steps, none holding a database transaction while the provider is called:
     * record the payment; ask the provider; save the provider's reference. If the provider call
     * fails, TransitHub asks whether the request arrived anyway. Only when the provider says it
     * never got it is the passenger told nothing was charged; when the provider can't say, the
     * payment stays open (the prompt may be on the phone) and the checks keep asking.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    OnlineBookingService.Booking pay(UUID bookingId, String token, Network network, @Nullable String payerPhone) {
        MobileMoneyCollections provider = providers.getIfAvailable();
        if (provider == null) {
            throw new TicketingRuleException("Online payment isn't available at the moment. Please try again later.");
        }
        Requested r = tx.execute(s -> record(bookingId, token, network, payerPhone, provider.name()));
        String providerReference;
        try {
            providerReference = provider.requestCollection(r.network(), r.phone(), r.amount(), r.paymentId().toString(), r.payee());
        } catch (RuntimeException e) {
            log.warn("Payment request {} for booking {} failed at the provider: {}", r.paymentId(), bookingId, e.getMessage());
            Lookup arrived = findRequest(provider, r.paymentId());
            if (arrived.notFound()) {
                tx.executeWithoutResult(s -> notSent(r));
                throw new TicketingRuleException("We couldn't reach the mobile-money service. Nothing was charged; please try again.");
            }
            if (!arrived.found()) {
                // We can't tell whether the prompt reached the phone: wait for it as if it did.
                log.warn("Payment request {} for booking {}: the provider can't say whether it arrived; still waiting",
                        r.paymentId(), bookingId);
                return bookings.booking(bookingId);
            }
            providerReference = arrived.reference();   // it reached the provider after all: the prompt is on the phone
        }
        String reference = providerReference;
        tx.executeWithoutResult(s -> jdbc.sql("""
                UPDATE payment SET provider_reference = :ref, version = version + 1 WHERE id = :id AND provider_reference IS NULL
                """).param("ref", reference).param("id", r.paymentId()).update());
        return bookings.booking(bookingId);
    }

    /** Step 1: checks, then the payment row (no provider reference yet) and the booking waiting on it. */
    private Requested record(UUID bookingId, String token, Network network, @Nullable String payerPhone, String providerName) {
        bookings.requireToken(bookingId, token);
        BookingRow b = lockBooking(bookingId);
        if (!"HELD".equals(b.status())) {
            throw new TicketingRuleException("PAYING".equals(b.status()) ? "A payment for this booking is already waiting on your phone."
                    : "This booking can no longer be paid. Please choose your seats again.");
        }
        if (!b.heldUntil().isAfter(clock.instant())) {
            throw new TicketingRuleException("The time to pay ran out and the seats were released. Please choose your seats again.");
        }
        // The bus may have been cancelled, or online sales closed, since the seats were held.
        bookings.requireStillOnSale(b.companyId(), b.tripId());
        String phone = OnlineBookingService.normalisePhone(payerPhone == null || payerPhone.isBlank() ? b.phone() : payerPhone);
        if (networkOf(phone) != network) {
            throw new TicketingRuleException("This number isn't " + label(network) + ". Choose the network your number belongs to.");
        }
        // Where the money goes: the company's verified payout account, from our own records, now.
        MobileMoneyCollections.Payee payee = online.verifiedPayoutAccount(b.companyId())
                .orElseThrow(() -> new TicketingRuleException("This bus company isn't taking online payments at the moment."));

        UUID paymentId = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO payment (id, company_id, booking_id, provider, network, payer_phone, amount_ngwee,
                                     requested_at, payout_account_id)
                VALUES (:id, :c, :b, :provider, :network, :phone, :amount, :now, :payee)
                """)
                .param("id", paymentId).param("c", b.companyId()).param("b", bookingId).param("provider", providerName)
                .param("network", network.name()).param("phone", phone).param("amount", b.total())
                .param("now", now()).param("payee", payee.payoutAccountId()).update();
        jdbc.sql("UPDATE booking SET status = 'PAYING', version = version + 1 WHERE id = :id").param("id", bookingId).update();
        audit.record("payment.requested", "Payment", paymentId, b.companyId(), null,
                Map.of("bookingId", bookingId.toString(), "network", network.name(), "amount", Kwacha.of(b.total()).toPlainString(),
                        "payoutAccountId", payee.payoutAccountId().toString()));
        return new Requested(paymentId, bookingId, b.companyId(), network, phone, b.total(), payee);
    }

    /** The provider says it never got the request: the passenger may try again at once (still watched). */
    private void notSent(Requested r) {
        jdbc.sql("""
                UPDATE payment SET status = 'TIMED_OUT', failure_reason = 'The request did not reach the mobile-money service.',
                       settled_at = :now, version = version + 1
                 WHERE id = :id AND status = 'REQUESTED'
                """).param("now", now()).param("id", r.paymentId()).update();
        paymentFailed(lockBooking(r.bookingId()), "payment.not-sent");
    }

    /** The passenger's page asks how the payment is going; TransitHub asks the provider. */
    OnlineBookingService.Booking refresh(UUID bookingId, String token) {
        bookings.requireToken(bookingId, token);
        check(bookingId);
        return bookings.booking(bookingId);
    }

    // --- checking with the provider --------------------------------------------------------

    /** Asks the provider about every payment of the booking still waiting or still watched. */
    void check(UUID bookingId) {
        List<UUID> watched = jdbc.sql("""
                SELECT id FROM payment
                 WHERE booking_id = :b AND (status = 'REQUESTED' OR (status = 'TIMED_OUT' AND requested_at > :since))
                 ORDER BY requested_at
                """).param("b", bookingId).param("since", Timestamp.from(clock.instant().minus(WATCH_PERIOD)))
                .query(UUID.class).list();
        watched.forEach(this::checkPayment);
    }

    /**
     * Asks the provider about one payment and acts on a final answer. Without one:
     * <ul>
     *   <li>a payment we are waiting for (REQUESTED) is given up after {@link #NOT_SENT_GRACE} if
     *       the provider says it never got the request, and otherwise after {@link #PAYMENT_TIMEOUT},
     *       even when the provider can't be reached; the passenger may then try again;</li>
     *   <li>one we stopped waiting for (TIMED_OUT) is watched for {@link #WATCH_PERIOD}. Then, if
     *       the provider never got it, it is closed ({@code NOT_SENT}); otherwise money may have
     *       moved without TransitHub knowing, so it goes to staff to reconcile by hand
     *       ({@code UNRESOLVED}) and is never silently dropped.</li>
     * </ul>
     */
    void checkPayment(UUID paymentId) {
        Optional<PaymentRow> row = jdbc.sql("""
                SELECT id, booking_id, status, provider, network, payer_phone, amount_ngwee, provider_reference, requested_at
                  FROM payment WHERE id = :id AND status IN ('REQUESTED', 'TIMED_OUT')
                   FOR UPDATE
                """).param("id", paymentId)
                .query((rs, n) -> new PaymentRow(rs.getObject("id", UUID.class), rs.getObject("booking_id", UUID.class),
                        rs.getString("status"), rs.getString("provider"), rs.getString("network"), rs.getString("payer_phone"),
                        rs.getLong("amount_ngwee"), rs.getString("provider_reference"), rs.getTimestamp("requested_at").toInstant()))
                .optional();
        if (row.isEmpty()) {
            return;   // already final, or another check settled it
        }
        PaymentRow p = row.get();
        markChecked(p.id());
        boolean waiting = "REQUESTED".equals(p.status());
        Answer answer = ask(p);
        MobileMoneyCollections.Status status = answer.status();
        if (status != null && status.state() == MobileMoneyCollections.State.CONFIRMED
                && (status.transactionId() == null || status.transactionId().isBlank())) {
            log.error("Payment {} reported paid without a transaction id: not accepted; still asking", p.id());
            status = null;
        }
        if (status == null || status.state() == MobileMoneyCollections.State.PENDING) {
            Instant now = clock.instant();
            if (waiting && answer.neverArrived() && now.isAfter(p.requestedAt().plus(NOT_SENT_GRACE))) {
                finishPayment(p, "TIMED_OUT", null, "The request did not reach the mobile-money service.");
                paymentFailed(lockBooking(p.bookingId()), "payment.not-sent");
            } else if (waiting && now.isAfter(p.requestedAt().plus(PAYMENT_TIMEOUT))) {
                finishPayment(p, "TIMED_OUT", null, "No answer from the payer's phone.");
                paymentFailed(lockBooking(p.bookingId()), "payment.timed-out");
            } else if (!waiting && now.isAfter(p.requestedAt().plus(WATCH_PERIOD))) {
                if (answer.neverArrived()) {
                    finishPayment(p, "NOT_SENT", null, "The request never reached the mobile-money service.");
                } else {
                    unresolved(p);
                }
            }
            return;
        }
        BookingRow b = lockBooking(p.bookingId());
        switch (status.state()) {
            case DECLINED -> {
                finishPayment(p, "DECLINED", null, status.reason());
                if (waiting) {
                    paymentFailed(b, "payment.declined");
                }
            }
            case CONFIRMED -> confirmed(b, p, status, waiting);
            case PENDING -> throw new IllegalStateException("handled above");
        }
    }

    /** Records that a payment was looked at, so the background check moves on to others. */
    void markChecked(UUID paymentId) {
        jdbc.sql("UPDATE payment SET last_checked_at = :now WHERE id = :id").param("now", now()).param("id", paymentId).update();
    }

    /** The provider's answer; none when there is no provider, it has no such request, or the call failed. */
    private Answer ask(PaymentRow p) {
        MobileMoneyCollections provider = providers.getIfAvailable();
        if (provider == null || !provider.name().equals(p.provider())) {
            log.warn("No payment provider {} to check payment {}", p.provider(), p.id());
            return Answer.NONE;
        }
        String reference = p.providerReference();
        if (reference == null) {
            Lookup found = findRequest(provider, p.id());
            if (!found.found()) {
                return new Answer(null, found.notFound());
            }
            reference = found.reference();
            jdbc.sql("UPDATE payment SET provider_reference = :ref, version = version + 1 WHERE id = :id")
                    .param("ref", reference).param("id", p.id()).update();
        }
        try {
            return new Answer(provider.status(reference), false);
        } catch (RuntimeException e) {
            log.warn("Could not ask the provider about payment {}: {}", p.id(), e.getMessage());
            return Answer.NONE;
        }
    }

    private Lookup findRequest(MobileMoneyCollections provider, UUID paymentId) {
        try {
            Optional<String> found = provider.findRequest(paymentId.toString());
            return found.map(reference -> new Lookup(reference, true)).orElse(Lookup.NOT_FOUND);
        } catch (RuntimeException e) {
            log.warn("Could not look up payment request {} at the provider: {}", paymentId, e.getMessage());
            return Lookup.UNKNOWN;
        }
    }

    /**
     * Two days without a final answer about a request the provider did get: the money may or may
     * not have reached the company's account, so its staff check their statement and settle it
     * with the passenger. Kept on the booking's activity and sent to those who approve refunds.
     */
    private void unresolved(PaymentRow p) {
        finishPayment(p, "UNRESOLVED", null, "No final answer from the mobile-money service after two days.");
        BookingRow b = lockBooking(p.bookingId());
        String amount = Kwacha.of(p.amount()).toPlainString();
        log.error("Payment {} for booking {} had no final answer after {}: left to staff to reconcile",
                p.id(), b.id(), WATCH_PERIOD);
        audit.record("payment.unresolved", "Booking", b.id(), b.companyId(), "No final answer after two days",
                Map.of("paymentId", p.id().toString(), "amount", amount, "network", p.network(),
                        "providerReference", p.providerReference() == null ? "" : p.providerReference()));
        alerts.waitingFor(b.companyId(), Permission.REFUND_APPROVE, "alert.payment-unresolved",
                Map.of("reference", reference(b.id()), "amount", amount, "network", label(Network.valueOf(p.network()))));
    }

    /** The provider says the money arrived: tickets if it can buy them, otherwise a full refund. */
    private void confirmed(BookingRow b, PaymentRow p, MobileMoneyCollections.Status status, boolean waiting) {
        String transactionId = status.transactionId();
        if (status.amountNgwee() != p.amount()) {
            log.error("Payment {} confirmed with amount {} (asked {}): refunded, not accepted", p.id(), status.amountNgwee(), p.amount());
            unmatched(b, p, status, "The amount paid did not match the booking.");
            if (waiting) {
                paymentFailed(b, "payment.mismatch");
            }
            return;
        }
        boolean alreadyPaid = "PAID".equals(b.status()) || "REFUND_DUE".equals(b.status())
                || jdbc.sql("SELECT count(*) FROM payment WHERE booking_id = :b AND status = 'CONFIRMED'")
                        .param("b", b.id()).query(Long.class).single() > 0;
        if (alreadyPaid) {
            log.error("Payment {} confirmed for booking {} that was already paid: refunded", p.id(), b.id());
            unmatched(b, p, status, "The booking had already been paid.");
            return;
        }
        finishPayment(p, "CONFIRMED", transactionId, null);
        settle(b, p, transactionId);
    }

    /** Money that can't buy tickets goes back in full to the number that paid (R3-14). */
    private void unmatched(BookingRow b, PaymentRow p, MobileMoneyCollections.Status status, String reason) {
        finishPayment(p, "UNMATCHED", status.transactionId(), reason);
        if (status.amountNgwee() <= 0) {
            return;   // nothing arrived to give back
        }
        refunds.requestPaymentRefund(b.companyId(), b.id(), p.id(), status.amountNgwee(), "UNMATCHED_PAYMENT", reason);
        outbox.enqueue("booking:" + b.id(), "booking.refund-due",
                Map.of("reference", reference(b.id()), "amount", Kwacha.of(status.amountNgwee()).toPlainString()), b.companyId());
    }

    private void finishPayment(PaymentRow p, String status, @Nullable String transactionId, @Nullable String reason) {
        jdbc.sql("""
                UPDATE payment SET status = :status, transaction_id = :tx, failure_reason = :reason, settled_at = :now,
                       version = version + 1
                 WHERE id = :id AND status IN ('REQUESTED', 'TIMED_OUT')
                """).param("status", status).param("tx", transactionId).param("reason", reason).param("now", now())
                .param("id", p.id()).update();
    }

    /** Declined or never answered: the passenger may try again while the seats are still held. */
    private void paymentFailed(BookingRow b, String action) {
        boolean stillHeld = b.heldUntil().isAfter(clock.instant());
        int updated = jdbc.sql("""
                UPDATE booking SET status = :status, closed_at = :closed, version = version + 1 WHERE id = :id AND status = 'PAYING'
                """).param("status", stillHeld ? "HELD" : "FAILED").param("closed", stillHeld ? null : now()).param("id", b.id())
                .update();
        if (updated == 0) {
            return;   // the booking has moved on (a newer payment is waiting, or it is already paid)
        }
        if (!stillHeld) {
            bookings.releaseSeats(b.id());
        }
        audit.record(action, "Booking", b.id(), b.companyId(), null, Map.of("stillHeld", stillHeld));
    }

    /**
     * The money has arrived: issue the tickets (R3-3 when the hold had lapsed or the passenger
     * had stopped waiting). Runs once per booking: the caller checked there is no other
     * confirmed payment, and the payment row is locked.
     */
    private void settle(BookingRow b, PaymentRow p, String transactionId) {
        if (!"PAYING".equals(b.status())) {
            log.info("Payment {} confirmed late for booking {} in status {}", p.id(), b.id(), b.status());
        }
        bookings.releaseSeats(b.id());   // the held claims make way for the tickets' own claims
        TripDirectory.Trip trip = trips.findForTicketing(b.tripId()).orElseThrow();
        List<Passenger> passengers = jdbc.sql("""
                SELECT seat_number, passenger_name, passenger_type, passenger_id_number, price_ngwee
                  FROM booking_passenger WHERE booking_id = :b ORDER BY seat_number
                """).param("b", b.id())
                .query((rs, n) -> new Passenger(rs.getInt("seat_number"), rs.getString("passenger_name"),
                        rs.getString("passenger_type"), rs.getString("passenger_id_number"), rs.getLong("price_ngwee")))
                .list();

        boolean canTravel = trip.scheduled() && trip.departureAt().isAfter(clock.instant())
                && !(sales.requiresPassengerId(trip.routeId())
                     && passengers.stream().anyMatch(x -> "ADULT".equals(x.type()) && x.idNumber() == null));
        List<int[]> seats = canTravel ? seatsFor(trip, b, passengers) : null;   // [booked, given]
        if (seats == null) {
            refunds.requestPaymentRefund(b.companyId(), b.id(), p.id(), b.total(), "LATE_PAYMENT",
                    "Paid when no seats were left");
            jdbc.sql("UPDATE booking SET status = 'REFUND_DUE', closed_at = :now, version = version + 1 WHERE id = :id")
                    .param("now", now()).param("id", b.id()).update();
            outbox.enqueue("booking:" + b.id(), "booking.refund-due",
                    Map.of("reference", reference(b.id()), "amount", Kwacha.of(b.total()).toPlainString()), b.companyId());
            audit.record("booking.refund-due", "Booking", b.id(), b.companyId(), "Paid when no seats were left",
                    Map.of("paymentId", p.id().toString()));
            return;
        }

        BigDecimal rate = online.commissionRate(b.companyId());
        List<String> changed = new ArrayList<>();
        for (int i = 0; i < passengers.size(); i++) {
            Passenger x = passengers.get(i);
            int seat = seats.get(i)[1];
            if (seat != x.seat()) {
                changed.add(x.seat() + "→" + seat);
            }
            long commission = BigDecimal.valueOf(x.price()).multiply(rate)
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).longValueExact();
            sales.issue(b.companyId(), new SalesService.Sale(trip.id(), b.from(), b.to(), seat, x.name(), b.phone(), x.idNumber(),
                            x.type(), SalesService.PaymentMethod.valueOf(p.network()), transactionId),
                    null, new SalesService.IssueOverride(null, null, 0,
                            new SalesService.OnlineIssue(b.id(), x.price(), commission)));
        }
        // One SMS for the booking, with a link that can only show the tickets (AC-R3-TKT-01).
        String link = OnlineBookingService.newToken();
        jdbc.sql("""
                UPDATE booking SET status = 'PAID', closed_at = :now, ticket_link_hash = :hash, version = version + 1
                 WHERE id = :id
                """).param("now", now()).param("hash", OnlineBookingService.sha256(link)).param("id", b.id()).update();
        TripDirectory.TripStop boards = trip.stopAt(b.from()).orElseThrow();
        outbox.enqueue("booking:" + b.id(), "booking.paid", Map.of(
                "reference", reference(b.id()),
                "company", companyName(b.companyId()),
                "from", boards.name(),
                "to", trip.stopAt(b.to()).orElseThrow().name(),
                "departsAt", trip.departureAt().plus(Duration.ofMinutes(boards.minutesFromStart())).toString(),
                "seats", passengers.size(),
                "sealedToken", sealer.seal(link)), b.companyId());
        if (!changed.isEmpty()) {
            outbox.enqueue("booking:" + b.id(), "booking.seats-changed",
                    Map.of("reference", reference(b.id()), "changes", String.join(", ", changed)), b.companyId());
        }
        audit.record("booking.paid", "Booking", b.id(), b.companyId(), null,
                changed.isEmpty() ? Map.of("paymentId", p.id().toString())
                        : Map.of("paymentId", p.id().toString(), "seatsChanged", String.join(", ", changed)));
    }

    /**
     * Each passenger's own seat if it is still free and still on the bus (a smaller bus may
     * have been assigned meanwhile); otherwise the lowest free seat on the same stretch. Null
     * if not everyone can travel together on this bus (then a refund).
     */
    private @Nullable List<int[]> seatsFor(TripDirectory.Trip trip, BookingRow b, List<Passenger> passengers) {
        Set<Integer> taken = new HashSet<>(sales.takenSeats(trip.id(), b.from(), b.to()));
        List<int[]> result = new ArrayList<>();
        for (Passenger x : passengers) {
            if (x.seat() <= trip.seatCount() && !taken.contains(x.seat())) {
                taken.add(x.seat());
                result.add(new int[] {x.seat(), x.seat()});
            } else {
                result.add(new int[] {x.seat(), 0});
            }
        }
        for (int[] pair : result) {
            if (pair[1] == 0) {
                int free = 1;
                while (free <= trip.seatCount() && taken.contains(free)) {
                    free++;
                }
                if (free > trip.seatCount()) {
                    return null;
                }
                taken.add(free);
                pair[1] = free;
            }
        }
        return result;
    }

    // --- helpers ------------------------------------------------------------------------

    private BookingRow lockBooking(UUID bookingId) {
        return jdbc.sql("""
                SELECT id, company_id, trip_id, from_position, to_position, contact_phone, total_ngwee, status, held_until
                  FROM booking WHERE id = :id FOR UPDATE
                """).param("id", bookingId)
                .query((rs, n) -> new BookingRow(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                        rs.getObject("trip_id", UUID.class), rs.getInt("from_position"), rs.getInt("to_position"),
                        rs.getString("contact_phone"), rs.getLong("total_ngwee"), rs.getString("status"),
                        rs.getTimestamp("held_until").toInstant()))
                .optional().orElseThrow(OnlineBookingService.BookingNotFoundException::new);
    }

    private String companyName(UUID companyId) {
        return jdbc.sql("SELECT coalesce(nullif(trim(trading_name), ''), legal_name) FROM companies WHERE id = :id")
                .param("id", companyId).query(String.class).single();
    }

    private String reference(UUID bookingId) {
        return jdbc.sql("SELECT reference FROM booking WHERE id = :id").param("id", bookingId).query(String.class).single();
    }

    /** The network a Zambian mobile number belongs to (MTN 096/076, Airtel 097/077, Zamtel 095/075). */
    static Network networkOf(String phone) {
        return switch (phone.substring(4, 6)) {
            case "96", "76" -> Network.MTN_MOMO;
            case "97", "77" -> Network.AIRTEL_MONEY;
            default -> Network.ZAMTEL_MONEY;
        };
    }

    static String label(Network network) {
        return switch (network) {
            case MTN_MOMO -> "MTN MoMo";
            case AIRTEL_MONEY -> "Airtel Money";
            case ZAMTEL_MONEY -> "Zamtel Money";
        };
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
