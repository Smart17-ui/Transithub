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
import org.springframework.transaction.annotation.Transactional;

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
 *   <li>A payment counts only when TransitHub asks the provider itself and the answer matches
 *       the amount. Pending is never paid (BP-03 D, AC-R3-SEC-02).</li>
 *   <li>Each check locks the payment row, so two checks at once (the passenger's page and the
 *       background job) cannot both issue tickets; a booking has at most one confirmed payment
 *       (database rule), and tickets are issued only while the booking is PAYING.</li>
 *   <li>A payment confirmed after the hold lapsed gets other free seats on the same stretch,
 *       or a full refund if the bus is full or has left (R3-3). Money is never left without a
 *       ticket or a refund.</li>
 * </ul>
 */
@Service
@Transactional
class OnlinePaymentService {

    private static final Logger log = LoggerFactory.getLogger(OnlinePaymentService.class);

    /** A request the provider never answers is given up after this long (the passenger may try again). */
    static final Duration PAYMENT_TIMEOUT = Duration.ofMinutes(30);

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
    private final Clock clock;

    OnlinePaymentService(JdbcClient jdbc, ObjectProvider<MobileMoneyCollections> providers, OnlineBookingService bookings,
                         SalesService sales, RefundService refunds, OnlineSalesDirectory online, TripDirectory trips,
                         AuditRecorder audit, NotificationOutbox outbox, SecretSealer sealer, Clock clock) {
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
        this.clock = clock;
    }

    private record BookingRow(UUID id, UUID companyId, UUID tripId, int from, int to, String phone, long total,
                              String status, Instant heldUntil) {
    }

    private record PaymentRow(UUID id, String provider, String network, String payerPhone, long amount,
                              String providerReference, Instant requestedAt) {
    }

    private record Passenger(int seat, String name, String type, @Nullable String idNumber, long price) {
    }

    // --- the passenger pays -------------------------------------------------------------

    /**
     * Sends the payment prompt to the payer's phone. The payer may be someone else than the
     * booking's contact (a relative paying), on the network their number belongs to.
     */
    OnlineBookingService.Booking pay(UUID bookingId, String token, Network network, @Nullable String payerPhone) {
        bookings.requireToken(bookingId, token);
        MobileMoneyCollections provider = providers.getIfAvailable();
        if (provider == null) {
            throw new TicketingRuleException("Online payment isn't available at the moment. Please try again later.");
        }
        BookingRow b = lockBooking(bookingId);
        if (!"HELD".equals(b.status())) {
            throw new TicketingRuleException("PAYING".equals(b.status()) ? "A payment for this booking is already waiting on your phone."
                    : "This booking can no longer be paid. Please choose your seats again.");
        }
        if (!b.heldUntil().isAfter(clock.instant())) {
            throw new TicketingRuleException("The time to pay ran out and the seats were released. Please choose your seats again.");
        }
        String phone = OnlineBookingService.normalisePhone(payerPhone == null || payerPhone.isBlank() ? b.phone() : payerPhone);
        if (networkOf(phone) != network) {
            throw new TicketingRuleException("This number isn't " + label(network) + ". Choose the network your number belongs to.");
        }
        // Where the money goes: the company's verified payout account, from our own records, now.
        MobileMoneyCollections.Payee payee = online.verifiedPayoutAccount(b.companyId())
                .orElseThrow(() -> new TicketingRuleException("This bus company isn't taking online payments at the moment."));

        UUID paymentId = UuidV7.generate();
        String providerReference;
        try {
            providerReference = provider.requestCollection(network, phone, b.total(), paymentId.toString(), payee);
        } catch (RuntimeException e) {
            log.warn("Payment request for booking {} failed at the provider: {}", bookingId, e.getMessage());
            throw new TicketingRuleException("We couldn't reach the mobile-money service. Nothing was charged; please try again.");
        }
        jdbc.sql("""
                INSERT INTO payment (id, company_id, booking_id, provider, network, payer_phone, amount_ngwee, provider_reference,
                                     requested_at, payout_account_id)
                VALUES (:id, :c, :b, :provider, :network, :phone, :amount, :ref, :now, :payee)
                """)
                .param("id", paymentId).param("c", b.companyId()).param("b", bookingId).param("provider", provider.name())
                .param("network", network.name()).param("phone", phone).param("amount", b.total())
                .param("ref", providerReference).param("now", now()).param("payee", payee.payoutAccountId()).update();
        jdbc.sql("UPDATE booking SET status = 'PAYING', version = version + 1 WHERE id = :id").param("id", bookingId).update();
        audit.record("payment.requested", "Payment", paymentId, b.companyId(), null,
                Map.of("bookingId", bookingId.toString(), "network", network.name(), "amount", Kwacha.of(b.total()).toPlainString(),
                        "payoutAccountId", payee.payoutAccountId().toString()));
        return bookings.booking(bookingId);
    }

    /** The passenger's page asks how the payment is going; TransitHub asks the provider. */
    OnlineBookingService.Booking refresh(UUID bookingId, String token) {
        bookings.requireToken(bookingId, token);
        check(bookingId);
        return bookings.booking(bookingId);
    }

    // --- checking with the provider --------------------------------------------------------

    /** Asks the provider about the booking's open payment, if any, and acts on a final answer. */
    void check(UUID bookingId) {
        Optional<PaymentRow> open = jdbc.sql("""
                SELECT id, provider, network, payer_phone, amount_ngwee, provider_reference, requested_at
                  FROM payment WHERE booking_id = :b AND status = 'REQUESTED'
                   FOR UPDATE
                """).param("b", bookingId)
                .query((rs, n) -> new PaymentRow(rs.getObject("id", UUID.class), rs.getString("provider"),
                        rs.getString("network"), rs.getString("payer_phone"), rs.getLong("amount_ngwee"),
                        rs.getString("provider_reference"), rs.getTimestamp("requested_at").toInstant()))
                .optional();
        if (open.isEmpty()) {
            return;   // nothing waiting, or another check already settled it
        }
        PaymentRow p = open.get();
        MobileMoneyCollections provider = providers.getIfAvailable();
        if (provider == null || !provider.name().equals(p.provider())) {
            log.warn("No payment provider {} to check payment {}", p.provider(), p.id());
            return;
        }
        MobileMoneyCollections.Status status = provider.status(p.providerReference());
        BookingRow b = lockBooking(bookingId);
        switch (status.state()) {
            case PENDING -> {
                if (clock.instant().isAfter(p.requestedAt().plus(PAYMENT_TIMEOUT))) {
                    finishPayment(p, "TIMED_OUT", null, "No answer from the payer's phone.");
                    paymentFailed(b, "payment.timed-out");
                }
            }
            case DECLINED -> {
                finishPayment(p, "DECLINED", null, status.reason());
                paymentFailed(b, "payment.declined");
            }
            case CONFIRMED -> {
                if (status.amountNgwee() != p.amount() || status.transactionId() == null || status.transactionId().isBlank()) {
                    // Never believed: the provider's answer doesn't match what we asked for.
                    log.error("Payment {} confirmed with amount {} (asked {}) or no transaction id: not accepted",
                            p.id(), status.amountNgwee(), p.amount());
                    finishPayment(p, "DECLINED", null, "The provider's confirmation did not match the amount asked for.");
                    paymentFailed(b, "payment.mismatch");
                    return;
                }
                finishPayment(p, "CONFIRMED", status.transactionId(), null);
                settle(b, p, status.transactionId());
            }
        }
    }

    private void finishPayment(PaymentRow p, String status, @Nullable String transactionId, @Nullable String reason) {
        jdbc.sql("""
                UPDATE payment SET status = :status, transaction_id = :tx, failure_reason = :reason, settled_at = :now,
                       version = version + 1
                 WHERE id = :id AND status = 'REQUESTED'
                """).param("status", status).param("tx", transactionId).param("reason", reason).param("now", now())
                .param("id", p.id()).update();
    }

    /** Declined or never answered: the passenger may try again while the seats are still held. */
    private void paymentFailed(BookingRow b, String action) {
        boolean stillHeld = b.heldUntil().isAfter(clock.instant());
        jdbc.sql("UPDATE booking SET status = :status, closed_at = :closed, version = version + 1 WHERE id = :id AND status = 'PAYING'")
                .param("status", stillHeld ? "HELD" : "FAILED").param("closed", stillHeld ? null : now()).param("id", b.id())
                .update();
        if (!stillHeld) {
            bookings.releaseSeats(b.id());
        }
        audit.record(action, "Booking", b.id(), b.companyId(), null, Map.of("stillHeld", stillHeld));
    }

    /**
     * The money has arrived: issue the tickets (R3-3 when the hold had lapsed). Runs once per
     * booking: the booking must still be PAYING, and the payment row is locked by the caller.
     */
    private void settle(BookingRow b, PaymentRow p, String transactionId) {
        if (!"PAYING".equals(b.status())) {
            log.error("Payment {} confirmed for booking {} in status {}: refund due", p.id(), b.id(), b.status());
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

        boolean canTravel = "PAYING".equals(b.status()) && trip.scheduled() && trip.departureAt().isAfter(clock.instant())
                && !(sales.requiresPassengerId(trip.routeId())
                     && passengers.stream().anyMatch(x -> "ADULT".equals(x.type()) && x.idNumber() == null));
        List<int[]> seats = canTravel ? seatsFor(trip, b, passengers) : null;   // [booked, given]
        if (seats == null) {
            refunds.requestLatePaymentRefund(b.companyId(), b.id(), b.total());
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
     * Each passenger's own seat if it is still free; otherwise the lowest free seat on the
     * same stretch. Null if not everyone can travel together on this bus (then a refund).
     */
    private @Nullable List<int[]> seatsFor(TripDirectory.Trip trip, BookingRow b, List<Passenger> passengers) {
        Set<Integer> taken = new HashSet<>(sales.takenSeats(trip.id(), b.from(), b.to()));
        List<int[]> result = new ArrayList<>();
        for (Passenger x : passengers) {
            if (!taken.contains(x.seat())) {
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
