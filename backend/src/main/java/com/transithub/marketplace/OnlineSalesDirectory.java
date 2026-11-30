package com.transithub.marketplace;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.transithub.shared.payment.MobileMoneyCollections;

/**
 * Whether a company sells online, for other modules (ticketing's online bookings). A
 * company is <em>listed</em> when it has switched online sales on and its current payout
 * account is verified (Release 3 §5.1, BP-03 K).
 */
@Component
public class OnlineSalesDirectory {

    /** A listed company's online terms: when sales close before departure, and TransitHub's commission. */
    public record Listing(int cutoffMinutes, BigDecimal commissionRatePercent) {
    }

    private static final BigDecimal DEFAULT_RATE = new BigDecimal("5.00");

    private final JdbcClient jdbc;

    OnlineSalesDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The company's listing, read in the caller's scope (the company's own, or TransitHub's). */
    public Optional<Listing> listing(UUID companyId) {
        return jdbc.sql("""
                SELECT s.cutoff_minutes, r.rate_percent
                  FROM company_online_sales s
                  LEFT JOIN company_commission_rate r ON r.company_id = s.company_id
                 WHERE s.company_id = :c AND s.enabled
                   AND EXISTS (SELECT 1 FROM company_payout_account p WHERE p.company_id = s.company_id AND p.status = 'VERIFIED')
                """).param("c", companyId)
                .query((rs, n) -> new Listing(rs.getInt("cutoff_minutes"),
                        rs.getBigDecimal("rate_percent") == null ? DEFAULT_RATE : rs.getBigDecimal("rate_percent")))
                .optional();
    }

    /**
     * The company's current, verified payout account: where online ticket money must go
     * (BP-03 K, AC-R3-SEC-01). Empty if none is verified (a new one waiting means none).
     */
    public Optional<MobileMoneyCollections.Payee> verifiedPayoutAccount(UUID companyId) {
        return jdbc.sql("""
                SELECT id, method, account_number, holder_name FROM company_payout_account
                 WHERE company_id = :c AND status = 'VERIFIED'
                """).param("c", companyId)
                .query((rs, n) -> new MobileMoneyCollections.Payee(rs.getObject("id", UUID.class), rs.getString("method"),
                        rs.getString("account_number"), rs.getString("holder_name")))
                .optional();
    }

    /** When the company's online sales close before departure (R3-5), whether or not it is listed now. */
    public int cutoffMinutes(UUID companyId) {
        return jdbc.sql("SELECT cutoff_minutes FROM company_online_sales WHERE company_id = :c").param("c", companyId)
                .query(Integer.class).optional().orElse(60);
    }

    /** TransitHub's commission rate for the company now (R3-9), whether or not it is listed. */
    public BigDecimal commissionRate(UUID companyId) {
        return jdbc.sql("SELECT rate_percent FROM company_commission_rate WHERE company_id = :c").param("c", companyId)
                .query(BigDecimal.class).optional().orElse(DEFAULT_RATE);
    }

    /**
     * The company running a trip that is on the public marketplace (public data, no sign-in
     * needed). Empty when the trip is not, or no longer, on sale online.
     */
    public Optional<UUID> companyOfPublishedTrip(UUID tripId) {
        return jdbc.sql("SELECT company_id FROM marketplace_trip WHERE trip_id = :t").param("t", tripId)
                .query(UUID.class).optional();
    }
}
