package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * TransitHub's commission on online tickets, month by month (spec §5.5, AC-R3-COM-01/02;
 * R3-7, R3-9, R-41). Each online ticket keeps the commission at its rate on the day of sale.
 * When a refund of an online ticket is <em>paid</em>, the commission is reversed in the same
 * share as the refund (a full refund reverses it all), in the month the refund was paid.
 * Net commission due = commission on the month's sales minus the month's reversals.
 *
 * <p>The company and TransitHub see the same figures, from the same query. Money for the
 * tickets went straight to the company (R3-16); this is what the company owes TransitHub.
 */
@Service
@Transactional(readOnly = true)
class CommissionStatementService {

    static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    record Line(String ticketReference, Instant at, String kind, BigDecimal fare, BigDecimal commission) {
    }

    record Totals(int onlineTickets, BigDecimal onlineTakings, BigDecimal commission, int refunds,
                  BigDecimal reversed, BigDecimal netDue) {
    }

    record Statement(UUID companyId, String companyName, String companyCode, YearMonth month, BigDecimal ratePercentNow,
                     Totals totals, List<Line> lines) {
    }

    record CompanyRow(UUID companyId, String companyName, String companyCode, Totals totals) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;

    CommissionStatementService(JdbcClient jdbc, Authorization authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    /** The company's own statement (managers, supervisors: {@code sales.view}). */
    Statement forCompany(YearMonth month) {
        UUID companyId = authorization.requireInCompany(Permission.SALES_VIEW);
        return statement(companyId, month);
    }

    /** TransitHub: one company's statement ({@code commission.manage}). */
    Statement forPlatform(UUID companyId, YearMonth month) {
        requirePlatform();
        return statement(companyId, month);
    }

    /** TransitHub: every company with online sales or reversals in the month. */
    List<CompanyRow> allCompanies(YearMonth month) {
        requirePlatform();
        Timestamp start = start(month);
        Timestamp end = start(month.plusMonths(1));
        List<UUID> companies = jdbc.sql("""
                SELECT DISTINCT company_id FROM ticket
                 WHERE channel = 'ONLINE' AND moved_from_ticket_id IS NULL AND sold_at >= :start AND sold_at < :end
                UNION
                SELECT DISTINCT r.company_id FROM refund r JOIN ticket t ON t.id = r.ticket_id
                 WHERE t.channel = 'ONLINE' AND r.status = 'PAID' AND r.paid_at >= :start AND r.paid_at < :end
                """).param("start", start).param("end", end).query(UUID.class).list();
        return companies.stream().map(c -> {
                    Statement s = statement(c, month);
                    return new CompanyRow(c, s.companyName(), s.companyCode(), s.totals());
                })
                .sorted((a, b) -> b.totals().netDue().compareTo(a.totals().netDue()))
                .toList();
    }

    private Statement statement(UUID companyId, YearMonth month) {
        Timestamp start = start(month);
        Timestamp end = start(month.plusMonths(1));
        record Company(String name, String code) {
        }
        Company company = jdbc.sql("""
                SELECT coalesce(nullif(trim(trading_name), ''), legal_name) AS name, company_code FROM companies WHERE id = :c
                """).param("c", companyId).query((rs, n) -> new Company(rs.getString("name"), rs.getString("company_code")))
                .single();
        BigDecimal rateNow = jdbc.sql("SELECT rate_percent FROM company_commission_rate WHERE company_id = :c")
                .param("c", companyId).query(BigDecimal.class).optional().orElse(new BigDecimal("5.00"));

        List<Line> lines = jdbc.sql("""
                SELECT t.reference, t.sold_at AS at, 'SALE' AS kind, t.price_ngwee AS fare, t.commission_ngwee AS commission
                  FROM ticket t
                 WHERE t.company_id = :c AND t.channel = 'ONLINE' AND t.moved_from_ticket_id IS NULL
                   AND t.sold_at >= :start AND t.sold_at < :end
                UNION ALL
                SELECT t.reference, r.paid_at AS at, 'REVERSAL' AS kind, -r.amount_ngwee AS fare,
                       -round(t.commission_ngwee * r.amount_ngwee / nullif(t.price_ngwee, 0)::numeric)::bigint AS commission
                  FROM refund r JOIN ticket t ON t.id = r.ticket_id
                 WHERE r.company_id = :c AND t.channel = 'ONLINE' AND r.status = 'PAID'
                   AND r.paid_at >= :start AND r.paid_at < :end
                 ORDER BY at
                """).param("c", companyId).param("start", start).param("end", end)
                .query((rs, n) -> new Line(rs.getString("reference"), rs.getTimestamp("at").toInstant(), rs.getString("kind"),
                        Kwacha.of(rs.getLong("fare")), Kwacha.of(rs.getLong("commission"))))
                .list();

        int sales = 0;
        int refunds = 0;
        BigDecimal takings = BigDecimal.ZERO;
        BigDecimal commission = BigDecimal.ZERO;
        BigDecimal reversed = BigDecimal.ZERO;
        for (Line l : lines) {
            if ("SALE".equals(l.kind())) {
                sales++;
                takings = takings.add(l.fare());
                commission = commission.add(l.commission());
            } else {
                refunds++;
                reversed = reversed.add(l.commission().negate());
            }
        }
        return new Statement(companyId, company.name(), company.code(), month, rateNow,
                new Totals(sales, takings, commission, refunds, reversed, commission.subtract(reversed)), lines);
    }

    private void requirePlatform() {
        authorization.require(Permission.COMMISSION_MANAGE);
        if (TenantContext.current().kind() != TenantScope.Kind.PLATFORM) {
            throw new AccessDeniedException("This is TransitHub staff work.");
        }
    }

    private static Timestamp start(YearMonth month) {
        return Timestamp.from(month.atDay(1).atStartOfDay(ZAMBIA).toInstant());
    }

    static @Nullable YearMonth parse(String month) {
        try {
            return YearMonth.parse(month);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
