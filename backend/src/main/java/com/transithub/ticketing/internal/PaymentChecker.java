package com.transithub.ticketing.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * Asks the payment provider about every payment still waiting, so a booking is paid (or
 * refunded, R3-3) even if the passenger closed their page, and keeps asking about payments
 * it stopped waiting for (once a minute, for {@link OnlinePaymentService#WATCH_PERIOD}), so a
 * late "paid" is never lost. After that it asks once more and, still without a final answer,
 * closes the payment or hands it to staff to reconcile ({@code UNRESOLVED}). The least recently checked come first, so payments that never
 * resolve can't crowd out new ones. Each payment in its company's scope and its own
 * transaction; the payment row lock stops it racing the passenger's own check. Off in tests,
 * which call {@link #run()} or check through the passenger's page.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "transithub.payments.checking-enabled", havingValue = "true", matchIfMissing = true)
class PaymentChecker {

    private static final Logger log = LoggerFactory.getLogger(PaymentChecker.class);

    static final int BATCH = 200;

    record Watched(UUID companyId, UUID paymentId) {
    }

    private final JdbcClient jdbc;
    private final OnlinePaymentService payments;
    private final Clock clock;

    PaymentChecker(JdbcClient jdbc, OnlinePaymentService payments, Clock clock) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.clock = clock;
    }

    @Scheduled(initialDelayString = "20s", fixedDelayString = "${transithub.payments.check-interval:5s}")
    void run() {
        checkDue(jdbc, payments, clock);
    }

    /** One pass over the payments due a check (the scheduled job, and tests). */
    static void checkDue(JdbcClient jdbc, OnlinePaymentService payments, Clock clock) {
        for (Watched w : due(jdbc, clock)) {
            try {
                TenantContext.runAs(TenantScope.company(w.companyId()), () -> payments.checkPayment(w.paymentId()));
            } catch (RuntimeException e) {
                log.warn("Could not check payment {}: {}", w.paymentId(), e.getMessage());
                try {
                    TenantContext.runAs(TenantScope.company(w.companyId()), () -> payments.markChecked(w.paymentId()));
                } catch (RuntimeException ignored) {
                    // the next pass tries again
                }
            }
        }
    }

    /**
     * Payments to ask about now, least recently checked first. Those past the watch period are
     * included, so each gets one last check before it is closed or handed to staff.
     */
    static List<Watched> due(JdbcClient jdbc, Clock clock) {
        // Computed here: in "? - interval" PostgreSQL can't tell what type the parameter is.
        Timestamp checkedBefore = Timestamp.from(clock.instant().minusSeconds(60));
        return TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT company_id, id FROM payment
                 WHERE status = 'REQUESTED'
                    OR (status = 'TIMED_OUT'
                        AND (last_checked_at IS NULL OR last_checked_at < :checkedBefore))
                 ORDER BY last_checked_at NULLS FIRST, requested_at
                 LIMIT :batch
                """).param("checkedBefore", checkedBefore).param("batch", BATCH)
                .query((rs, n) -> new Watched(rs.getObject("company_id", UUID.class), rs.getObject("id", UUID.class)))
                .list());
    }
}
