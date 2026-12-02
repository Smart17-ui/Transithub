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
 * late "paid" is never lost. The least recently checked come first, so payments that never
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

    private record Watched(UUID companyId, UUID paymentId) {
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

    /** Payments to ask about now, least recently checked first. */
    private static List<Watched> due(JdbcClient jdbc, Clock clock) {
        Timestamp now = Timestamp.from(clock.instant());
        return TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT company_id, id FROM payment
                 WHERE status = 'REQUESTED'
                    OR (status = 'TIMED_OUT' AND requested_at > :since
                        AND (last_checked_at IS NULL OR last_checked_at < :now - interval '1 minute'))
                 ORDER BY last_checked_at NULLS FIRST, requested_at
                 LIMIT :batch
                """).param("since", Timestamp.from(clock.instant().minus(OnlinePaymentService.WATCH_PERIOD)))
                .param("now", now).param("batch", BATCH)
                .query((rs, n) -> new Watched(rs.getObject("company_id", UUID.class), rs.getObject("id", UUID.class)))
                .list());
    }
}
