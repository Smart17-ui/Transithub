package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.security.SeparationOfDutiesException;

/**
 * Boarding, cash-up and back-capture (Release 2 §5.7 and §5.8; decisions R2-7, R2-8, R-44).
 *
 * <ul>
 *   <li>The conductor marks passengers boarded; marking twice is harmless. When the trip
 *       departs, tickets not boarded become no-shows.</li>
 *   <li>An agent closes the shift by declaring the cash counted; TransitHub has already
 *       worked out what should be there (cash sales minus cash refunds). A Ticket
 *       Supervisor, never the agent, confirms; any difference needs a reason.</li>
 *   <li>After the office was offline, each numbered manual receipt is entered as a sale on
 *       the agent's shift. A seat sold meanwhile is never double-sold: the agent must pick
 *       another seat, and the receipt shows on the shift for the supervisor.</li>
 * </ul>
 */
@Service
@Transactional
class CounterCloseService {

    record ShiftReview(UUID id, String agent, String officeName, String status, Instant openedAt,
                       @Nullable Instant declaredAt, int ticketsSold, int manualReceipts, BigDecimal cashSales,
                       BigDecimal cashRefunds, BigDecimal expectedCash, @Nullable BigDecimal declaredCash,
                       @Nullable BigDecimal difference, List<MobilePayment> mobilePayments,
                       @Nullable String differenceReason, @Nullable String confirmedBy, long version) {
    }

    record MobilePayment(String ticketReference, String method, String reference, BigDecimal amount) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final SalesService sales;

    CounterCloseService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, SalesService sales) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.sales = sales;
    }

    // --- boarding --------------------------------------------------------------

    SalesService.Ticket board(UUID ticketId) {
        UUID companyId = authorization.requireInCompany(Permission.BOARDING_MANAGE);
        SalesService.Ticket ticket = sales.ticket(ticketId).orElseThrow(() -> new TicketingRuleException("Unknown ticket."));
        if ("BOARDED".equals(ticket.status())) {
            return ticket;
        }
        if (!"ISSUED".equals(ticket.status()) && !"NO_SHOW".equals(ticket.status())) {
            throw new TicketingRuleException("This ticket is " + ticket.status().toLowerCase(java.util.Locale.ROOT)
                    + " and can't be used to board.");
        }
        String tripStatus = jdbc.sql("SELECT status FROM trip WHERE id = :id").param("id", ticket.tripId())
                .query(String.class).single();
        if ("CANCELLED".equals(tripStatus)) {
            throw new TicketingRuleException("This trip was cancelled. Send the passenger to the ticket office.");
        }
        jdbc.sql("""
                UPDATE ticket SET status = 'BOARDED', boarded_at = :now, boarded_by = :me, version = version + 1
                 WHERE id = :id AND status IN ('ISSUED', 'NO_SHOW')
                """).param("now", sales.now()).param("me", sales.me()).param("id", ticketId).update();
        audit.record("ticket.boarded", "Ticket", ticketId, companyId, null, Map.of("seat", ticket.seatNumber()));
        return sales.ticket(ticketId).orElseThrow();
    }

    // --- cash-up ---------------------------------------------------------------

    ShiftReview close(BigDecimal declaredCash) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_SELL);
        SalesService.Shift shift = sales.currentShift().filter(s -> "OPEN".equals(s.status()))
                .orElseThrow(() -> new TicketingRuleException("You have no open shift."));
        long expected = Kwacha.toNgwee(shift.cashIn()) - Kwacha.toNgwee(shift.cashOut());
        jdbc.sql("""
                UPDATE sales_shift SET status = 'CLOSING', declared_cash_ngwee = :declared, declared_at = :now,
                       expected_cash_ngwee = :expected, version = version + 1
                 WHERE id = :id AND status = 'OPEN'
                """)
                .param("declared", Kwacha.toNgwee(declaredCash)).param("now", sales.now()).param("expected", expected)
                .param("id", shift.id()).update();
        audit.record("shift.closed-by-agent", "SalesShift", shift.id(), companyId, null,
                Map.of("expectedCash", Kwacha.of(expected).toPlainString(), "declaredCash", declaredCash.toPlainString()));
        return review(shift.id());
    }

    ShiftReview confirm(UUID shiftId, long version, @Nullable String differenceReason) {
        UUID companyId = authorization.requireInCompany(Permission.SHIFT_CONFIRM);
        ShiftReview review = review(shiftId);
        if (!"CLOSING".equals(review.status())) {
            throw new TicketingRuleException("Only a shift the agent has closed can be confirmed.");
        }
        UUID agent = jdbc.sql("SELECT agent_user_id FROM sales_shift WHERE id = :id").param("id", shiftId)
                .query(UUID.class).single();
        if (agent.equals(sales.me())) {
            throw new SeparationOfDutiesException("Another supervisor must check your own cash.");
        }
        boolean differs = review.difference() != null && review.difference().signum() != 0;
        if (differs && (differenceReason == null || differenceReason.isBlank())) {
            throw new TicketingRuleException("The cash differs from what was expected. Record why.");
        }
        int updated = jdbc.sql("""
                UPDATE sales_shift SET status = 'CLOSED', confirmed_by = :me, confirmed_at = :now,
                       difference_reason = :reason, version = version + 1
                 WHERE id = :id AND version = :version AND status = 'CLOSING'
                """)
                .param("me", sales.me()).param("now", sales.now())
                .param("reason", differenceReason == null || differenceReason.isBlank() ? null : differenceReason.strip())
                .param("id", shiftId).param("version", version).update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("Shift changed by someone else.");
        }
        audit.record("shift.confirmed", "SalesShift", shiftId, companyId, differenceReason,
                Map.of("difference", review.difference() == null ? "0" : review.difference().toPlainString()));
        return review(shiftId);
    }

    @Transactional(readOnly = true)
    List<ShiftReview> shifts(@Nullable String status) {
        authorization.requireInCompany(Permission.SALES_VIEW);
        return jdbc.sql("""
                SELECT id FROM sales_shift WHERE (CAST(:status AS VARCHAR) IS NULL OR status = :status)
                 ORDER BY opened_at DESC LIMIT 100
                """).param("status", status).query(UUID.class).list().stream().map(this::review).toList();
    }

    ShiftReview review(UUID shiftId) {
        record Head(String agent, String office, String status, Instant openedAt, @Nullable Instant declaredAt,
                    @Nullable Long declared, @Nullable String reason, @Nullable String confirmedBy, long version) {
        }
        Head h = jdbc.sql("""
                SELECT u.display_name AS agent, o.name AS office, s.status, s.opened_at, s.declared_at,
                       s.declared_cash_ngwee, s.difference_reason, c.display_name AS confirmed_by, s.version
                  FROM sales_shift s JOIN ticket_office o ON o.id = s.office_id
                  LEFT JOIN user_account u ON u.id = s.agent_user_id
                  LEFT JOIN user_account c ON c.id = s.confirmed_by
                 WHERE s.id = :id
                """).param("id", shiftId)
                .query((rs, n) -> new Head(String.valueOf(rs.getString("agent")), rs.getString("office"), rs.getString("status"),
                        rs.getTimestamp("opened_at").toInstant(),
                        rs.getTimestamp("declared_at") == null ? null : rs.getTimestamp("declared_at").toInstant(),
                        (Long) rs.getObject("declared_cash_ngwee"), rs.getString("difference_reason"),
                        rs.getString("confirmed_by"), rs.getLong("version")))
                .optional().orElseThrow(() -> new TicketingRuleException("Unknown shift."));
        SalesService.Shift totals = sales.shift(shiftId).orElseThrow();
        int receipts = jdbc.sql("SELECT count(*) FROM ticket WHERE shift_id = :id AND manual_receipt_number IS NOT NULL")
                .param("id", shiftId).query(Integer.class).single();
        List<MobilePayment> mobile = jdbc.sql("""
                SELECT reference, payment_method, payment_reference, price_ngwee FROM ticket
                 WHERE shift_id = :id AND payment_method IN ('MTN_MOMO', 'AIRTEL_MONEY') ORDER BY sold_at
                """).param("id", shiftId)
                .query((rs, n) -> new MobilePayment(rs.getString("reference"), rs.getString("payment_method"),
                        rs.getString("payment_reference"), Kwacha.of(rs.getLong("price_ngwee"))))
                .list();
        BigDecimal expected = totals.cashIn().subtract(totals.cashOut());
        BigDecimal declared = h.declared() == null ? null : Kwacha.of(h.declared());
        return new ShiftReview(shiftId, h.agent(), h.office(), h.status(), h.openedAt(), h.declaredAt(),
                totals.ticketsSold(), receipts, totals.cashIn(), totals.cashOut(), expected, declared,
                declared == null ? null : declared.subtract(expected), mobile, h.reason(), h.confirmedBy(), h.version());
    }

    // --- back-capture (R-44) ---------------------------------------------------

    /** A sale made on a numbered manual receipt while the office was offline, entered on the agent's shift. */
    SalesService.Ticket backCapture(SalesService.Sale sale, String manualReceiptNumber) {
        UUID companyId = authorization.requireInCompany(Permission.TICKET_SELL);
        SalesService.Shift shift = sales.currentShift().filter(s -> "OPEN".equals(s.status()))
                .orElseThrow(() -> new TicketingRuleException("Open your shift before entering manual receipts."));
        String receipt = manualReceiptNumber.strip().toUpperCase(java.util.Locale.ROOT);
        if (receipt.isEmpty()) {
            throw new TicketingRuleException("Enter the number printed on the manual receipt.");
        }
        return sales.issue(companyId, sale, shift.id(), new SalesService.IssueOverride(receipt, null, 0));
    }
}
