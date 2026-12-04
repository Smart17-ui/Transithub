package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.identity.StaffAlerts;
import com.transithub.operations.TripDirectory;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;
import com.transithub.shared.security.SeparationOfDutiesException;

/**
 * Cancellations and refunds (Release 2 §5.6, decisions R2-6 and R2-12).
 *
 * <ul>
 *   <li>An agent cancels a ticket before departure; the seat is free again at once.</li>
 *   <li>What comes back follows the company's refund policy, or is the full price when the
 *       company cancelled the trip. A refund is requested, approved by a Ticket Supervisor
 *       who did not request it, then paid in cash from a shift or to mobile money.</li>
 *   <li>A passenger on a trip the company cancelled can instead move to another trip of the
 *       same route, same stretch, free of charge.</li>
 * </ul>
 */
@Service
@Transactional
class RefundService {

    record Refund(UUID id, @Nullable UUID ticketId, String ticketReference, String passengerName, @Nullable String passengerPhone,
                  BigDecimal amount, BigDecimal ticketPrice, String basis, String status, String requestedBy,
                  Instant requestedAt, @Nullable String decidedBy, @Nullable String decisionNote,
                  @Nullable String paidMethod, @Nullable String paidReference, long version,
                  @Nullable String payToNetwork, @Nullable String payToPhone) {
    }

    record Cancelled(SalesService.Ticket ticket, @Nullable Refund refund) {
    }

    enum PaidMethod { CASH, MTN_MOMO, AIRTEL_MONEY, ZAMTEL_MONEY }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final TripDirectory trips;
    private final FareService fares;
    private final SalesService sales;

    private final StaffAlerts alerts;

    RefundService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, TripDirectory trips,
                  FareService fares, SalesService sales, StaffAlerts alerts) {
        this.alerts = alerts;
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.trips = trips;
        this.fares = fares;
        this.sales = sales;
    }

    /** What the passenger would get back if the ticket were cancelled now (shown before confirming). */
    @Transactional(readOnly = true)
    BigDecimal quote(UUID ticketId) {
        authorization.requireInCompany(Permission.TICKET_CANCEL);
        SalesService.Ticket ticket = sales.ticket(ticketId).orElseThrow(() -> new TicketingRuleException("Unknown ticket."));
        return Kwacha.of(due(ticket));
    }

    Cancelled cancel(UUID ticketId, long version, String reason) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_CANCEL);
        return cancel(companyId, ticketId, version, reason, sales.me());
    }

    /**
     * R3-6: the passenger cancels an online ticket themselves (after the SMS code). The same
     * rules and refund policy as at the counter; the refund still needs a supervisor's OK and
     * goes back only to the number that paid (R3-14). Recorded as done by "TransitHub online".
     */
    Cancelled cancelByPassenger(UUID companyId, UUID ticketId, long version) {
        return cancel(companyId, ticketId, version, "Cancelled online by the passenger", SalesService.ONLINE_SELLER);
    }

    /** What the passenger would get back now, for the passenger's own page (no staff sign-in). */
    BigDecimal quoteForPassenger(UUID ticketId) {
        return Kwacha.of(due(ticketOf(ticketId)));
    }

    private SalesService.Ticket ticketOf(UUID ticketId) {
        return sales.find("t.id = :key", ticketId).stream().findFirst()
                .orElseThrow(() -> new TicketingRuleException("Unknown ticket."));
    }

    private Cancelled cancel(UUID companyId, UUID ticketId, long version, String reason, UUID actor) {
        SalesService.Ticket ticket = ticketOf(ticketId);
        if (!"ISSUED".equals(ticket.status())) {
            throw new TicketingRuleException("Only a ticket that hasn't been used, moved or cancelled can be cancelled.");
        }
        TripDirectory.Trip trip = trips.find(ticket.tripId()).orElseThrow();
        boolean companyCancelled = "CANCELLED".equals(trip.status());
        // The departure time counts, not only the conductor pressing Depart: after it, the
        // passenger may be on the bus and the seat must stay theirs (a no-show, not a cancellation).
        if (!companyCancelled && (!trip.scheduled() || !trip.departureAt().isAfter(sales.now().toInstant()))) {
            throw new TicketingRuleException("The bus has left; this ticket can no longer be cancelled.");
        }
        long amount = due(ticket);
        int updated = jdbc.sql("""
                UPDATE ticket SET status = 'CANCELLED', cancelled_at = :now, cancelled_by = :me, cancel_reason = :reason,
                       version = version + 1
                 WHERE id = :id AND version = :version AND status = 'ISSUED'
                """)
                .param("now", sales.now()).param("me", actor).param("reason", reason.strip()).param("id", ticketId)
                .param("version", version).update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Ticket changed by someone else.");
        }
        Refund refund = null;
        if (amount > 0) {
            UUID refundId = UuidV7.generate();
            jdbc.sql("""
                    INSERT INTO refund (id, company_id, ticket_id, amount_ngwee, basis, requested_by, requested_at)
                    VALUES (:id, :c, :ticket, :amount, :basis, :me, :now)
                    """)
                    .param("id", refundId).param("c", companyId).param("ticket", ticketId).param("amount", amount)
                    .param("basis", companyCancelled ? "TRIP_CANCELLED" : "POLICY").param("me", actor)
                    .param("now", sales.now()).update();
            refund = refund(refundId);
            alerts.waitingFor(companyId, Permission.REFUND_APPROVE, "alert.refund-to-approve",
                    Map.of("reference", ticket.reference(), "amount", Kwacha.of(amount).toPlainString()));
        }
        audit.record("ticket.cancelled", "Ticket", ticketId, companyId, reason.strip(),
                Map.of("refundDue", Kwacha.of(amount).toPlainString(), "tripCancelledByCompany", companyCancelled));
        return new Cancelled(ticketOf(ticketId), refund);
    }

    /**
     * Online money that bought no tickets is due back in full, to the number that paid (R3-14):
     * LATE_PAYMENT (R3-3, paid when no seats were left) or UNMATCHED_PAYMENT (a second payment
     * for a booking already paid, or an amount that didn't match). TransitHub online asks, a
     * supervisor approves, an agent pays it, as for any refund. One live refund per payment.
     */
    Refund requestPaymentRefund(UUID companyId, UUID bookingId, UUID paymentId, long amountNgwee, String basis, String note) {
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO refund (id, company_id, booking_id, payment_id, amount_ngwee, basis, requested_by, requested_at)
                VALUES (:id, :c, :booking, :payment, :amount, :basis, :by, :now)
                """).param("id", id).param("c", companyId).param("booking", bookingId).param("payment", paymentId)
                .param("amount", amountNgwee).param("basis", basis)
                .param("by", SalesService.ONLINE_SELLER).param("now", sales.now()).update();
        alerts.waitingFor(companyId, Permission.REFUND_APPROVE, "alert.refund-to-approve",
                Map.of("reference", jdbc.sql("SELECT reference FROM booking WHERE id = :b").param("b", bookingId)
                        .query(String.class).single(), "amount", Kwacha.of(amountNgwee).toPlainString()));
        audit.record("refund.requested", "Refund", id, companyId, note,
                Map.of("bookingId", bookingId.toString(), "paymentId", paymentId.toString(),
                        "amount", Kwacha.of(amountNgwee).toPlainString()));
        return refund(id);
    }

    /**
     * The online payment a refund goes back to (R3-14): the refund's own payment, or else the
     * confirmed payment of the ticket's booking. Moved tickets keep their booking (R2-12).
     */
    private static final String PAYER_JOIN = """
            LEFT JOIN LATERAL (SELECT p.network, p.payer_phone FROM payment p
                                WHERE (r.payment_id IS NOT NULL AND p.id = r.payment_id)
                                   OR (r.payment_id IS NULL AND p.booking_id = coalesce(t.booking_id, r.booking_id)
                                       AND p.status = 'CONFIRMED')
                                LIMIT 1) pay ON true
            """;

    /** A Ticket Supervisor approves or refuses; never their own request. */
    Refund decide(UUID refundId, long version, boolean approve, @Nullable String note) {
        UUID companyId = authorization.requireInCompany(Permission.REFUND_APPROVE);
        Refund refund = refund(refundId);
        if (!"REQUESTED".equals(refund.status())) {
            throw new TicketingRuleException("This refund has already been decided.");
        }
        UUID requester = jdbc.sql("SELECT requested_by FROM refund WHERE id = :id").param("id", refundId)
                .query(UUID.class).single();
        if (requester.equals(sales.me())) {
            throw new SeparationOfDutiesException("You requested this refund, so another supervisor must approve it.");
        }
        if (!approve && (note == null || note.isBlank())) {
            throw new TicketingRuleException("Say why the refund is refused.");
        }
        int updated = jdbc.sql("""
                UPDATE refund SET status = :status, decided_by = :me, decided_at = :now, decision_note = :note,
                       version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("status", approve ? "APPROVED" : "REFUSED").param("me", sales.me()).param("now", sales.now())
                .param("note", note == null ? null : note.strip()).param("id", refundId).param("version", version).update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Refund changed by someone else.");
        }
        audit.record(approve ? "refund.approved" : "refund.refused", "Refund", refundId, companyId,
                note == null ? null : note.strip(), Map.of("amount", refund.amount().toPlainString()));
        return refund(refundId);
    }

    /** The agent pays an approved refund: cash from their open shift, or to mobile money with a reference. */
    Refund pay(UUID refundId, long version, PaidMethod method, @Nullable String reference) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_SELL);
        Refund refund = refund(refundId);
        if (!"APPROVED".equals(refund.status())) {
            throw new TicketingRuleException("Only an approved refund can be paid.");
        }
        // R3-14: an online payment is paid back only to the number it came from, on its network.
        record Payer(String network, String phone) {
        }
        Optional<Payer> payer = jdbc.sql("""
                SELECT pay.network, pay.payer_phone FROM refund r
                  LEFT JOIN ticket t ON t.id = r.ticket_id
                """ + PAYER_JOIN + """
                 WHERE r.id = :id AND pay.network IS NOT NULL
                """).param("id", refundId)
                .query((rs, n) -> new Payer(rs.getString("network"), rs.getString("payer_phone"))).optional();
        if (payer.isPresent() && !payer.get().network().equals(method.name())) {
            throw new TicketingRuleException("This was paid online, so it can only be refunded to the number that paid: "
                    + OnlinePaymentService.label(com.transithub.shared.payment.MobileMoneyCollections.Network.valueOf(payer.get().network()))
                    + " " + payer.get().phone() + ".");
        }
        UUID shiftId = null;
        String ref = null;
        if (method == PaidMethod.CASH) {
            shiftId = sales.lockOpenShift(false)
                    .orElseThrow(() -> new TicketingRuleException("Open your shift to pay cash from your drawer.")).id();
        } else {
            ref = reference == null || reference.isBlank() ? null : reference.strip().toUpperCase(Locale.ROOT);
            if (ref == null) {
                throw new TicketingRuleException("Enter the transaction ID of the money you sent.");
            }
        }
        int updated = jdbc.sql("""
                UPDATE refund SET status = 'PAID', paid_method = :method, paid_reference = :ref, paid_shift_id = :shift,
                       paid_to = :to, paid_by = :me, paid_at = :now, version = version + 1
                 WHERE id = :id AND version = :version
                """)
                .param("method", method.name()).param("ref", ref).param("shift", shiftId)
                .param("to", payer.map(Payer::phone).orElse(null)).param("me", sales.me())
                .param("now", sales.now()).param("id", refundId).param("version", version).update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Refund changed by someone else.");
        }
        audit.record("refund.paid", "Refund", refundId, companyId, null,
                Map.of("amount", refund.amount().toPlainString(), "method", method.name()));
        return refund(refundId);
    }

    @Transactional(readOnly = true)
    List<Refund> refunds(@Nullable String status) {
        authorization.requireInCompany(Permission.NETWORK_VIEW);
        if (!authorization.has(Permission.REFUND_APPROVE) && !authorization.has(Permission.TICKET_CANCEL)
                && !authorization.has(Permission.SALES_VIEW)) {
            throw new org.springframework.security.access.AccessDeniedException("Refunds are for ticket staff.");
        }
        return query("(CAST(:key AS VARCHAR) IS NULL OR r.status = :key)", status);
    }

    /** R2-12: tickets on trips the company cancelled, still waiting to be moved or refunded. */
    @Transactional(readOnly = true)
    List<SalesService.Ticket> toResolve() {
        authorization.requireInCompany(Permission.TICKET_CANCEL);
        return sales.find("t.status = 'ISSUED' AND tr.status = 'CANCELLED' AND t.company_id IS NOT NULL", null);
    }

    /** R2-12: moves a passenger from a cancelled trip to another trip of the same route, free of charge. */
    SalesService.Ticket move(UUID ticketId, long version, UUID toTripId, int seatNumber) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_SELL);
        SalesService.Ticket old = sales.ticket(ticketId).orElseThrow(() -> new TicketingRuleException("Unknown ticket."));
        record Row(UUID tripId, int from, int to, String type, long price, @Nullable String idNumber,
                   @Nullable UUID bookingId, long commission) {
        }
        Row row = jdbc.sql("""
                SELECT trip_id, from_position, to_position, passenger_type, price_ngwee, passenger_id_number,
                       booking_id, commission_ngwee
                  FROM ticket WHERE id = :id
                """).param("id", ticketId)
                .query((rs, n) -> new Row(rs.getObject("trip_id", UUID.class), rs.getInt("from_position"),
                        rs.getInt("to_position"), rs.getString("passenger_type"), rs.getLong("price_ngwee"),
                        rs.getString("passenger_id_number"), rs.getObject("booking_id", UUID.class),
                        rs.getLong("commission_ngwee")))
                .single();
        TripDirectory.Trip from = trips.find(row.tripId()).orElseThrow();
        TripDirectory.Trip to = trips.find(toTripId).orElseThrow(() -> new TicketingRuleException("Unknown trip."));
        if (!"ISSUED".equals(old.status()) || !"CANCELLED".equals(from.status())) {
            throw new TicketingRuleException("Free moves are for passengers whose trip we cancelled.");
        }
        if (!to.routeId().equals(from.routeId())) {
            throw new TicketingRuleException("Move the passenger to a trip on the same route.");
        }
        int updated = jdbc.sql("""
                UPDATE ticket SET status = 'MOVED', cancelled_at = :now, cancelled_by = :me,
                       cancel_reason = 'Moved after the trip was cancelled', version = version + 1
                 WHERE id = :id AND version = :version AND status = 'ISSUED'
                """).param("now", sales.now()).param("me", sales.me()).param("id", ticketId).param("version", version)
                .update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Ticket changed by someone else.");
        }
        SalesService.Ticket moved = sales.issue(companyId, new SalesService.Sale(toTripId, row.from(), row.to(), seatNumber,
                        old.passengerName(), old.passengerPhone(), row.idNumber(), row.type(),
                        SalesService.PaymentMethod.CASH, null),
                null, new SalesService.IssueOverride(null, ticketId, row.price(),
                        // An online ticket stays online: same booking (refunds go only to the number
                        // that paid, R3-14) and the commission of the original sale (counted once).
                        row.bookingId() == null ? null
                                : new SalesService.OnlineIssue(row.bookingId(), row.price(), row.commission())));
        audit.record("ticket.moved", "Ticket", ticketId, companyId, null, Map.of("newTicket", moved.reference()));
        return moved;
    }

    // --- helpers ---------------------------------------------------------------

    /** In ngwee: the full price when the company cancelled the trip, otherwise the policy's share. */
    private long due(SalesService.Ticket ticket) {
        TripDirectory.Trip trip = trips.find(ticket.tripId()).orElseThrow();
        long price = Kwacha.toNgwee(ticket.price());
        if ("CANCELLED".equals(trip.status())) {
            return price;
        }
        int percent = fares.refundPercent(trip.departureAt(), sales.now().toInstant());
        return RefundBands.share(price, percent);
    }

    private Refund refund(UUID id) {
        return query("r.id = :key", id).stream().findFirst()
                .orElseThrow(() -> new TicketingRuleException("Unknown refund."));
    }

    private List<Refund> query(String condition, @Nullable Object key) {
        return jdbc.sql("""
                SELECT r.id, r.ticket_id, coalesce(t.reference, b.reference) AS reference,
                       coalesce(t.passenger_name, (SELECT p.passenger_name FROM booking_passenger p
                                                    WHERE p.booking_id = b.id ORDER BY p.seat_number LIMIT 1)) AS passenger_name,
                       coalesce(t.passenger_phone, b.contact_phone) AS passenger_phone, r.amount_ngwee,
                       coalesce(t.price_ngwee, b.total_ngwee) AS price_ngwee,
                       r.basis, r.status, rq.display_name AS requested_by, r.requested_at, dc.display_name AS decided_by,
                       r.decision_note, r.paid_method, r.paid_reference, r.version,
                       pay.network AS pay_network, pay.payer_phone AS pay_phone
                  FROM refund r
                  LEFT JOIN ticket t ON t.id = r.ticket_id
                  LEFT JOIN booking b ON b.id = r.booking_id
                """ + PAYER_JOIN + """
                  LEFT JOIN user_account rq ON rq.id = r.requested_by
                  LEFT JOIN user_account dc ON dc.id = r.decided_by
                 WHERE %s
                 ORDER BY r.requested_at DESC
                """.formatted(condition))
                .param("key", key)
                .query((rs, n) -> new Refund(rs.getObject("id", UUID.class), rs.getObject("ticket_id", UUID.class),
                        rs.getString("reference"), rs.getString("passenger_name"), rs.getString("passenger_phone"),
                        Kwacha.of(rs.getLong("amount_ngwee")), Kwacha.of(rs.getLong("price_ngwee")), rs.getString("basis"),
                        rs.getString("status"), String.valueOf(rs.getString("requested_by")),
                        rs.getTimestamp("requested_at").toInstant(), rs.getString("decided_by"),
                        rs.getString("decision_note"), rs.getString("paid_method"), rs.getString("paid_reference"),
                        rs.getLong("version"), rs.getString("pay_network"), rs.getString("pay_phone")))
                .list();
    }
}
