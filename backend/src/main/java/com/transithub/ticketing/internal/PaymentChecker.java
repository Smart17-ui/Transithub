package com.transithub.ticketing.internal;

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
 * refunded, R3-3) even if the passenger closed their page. Each booking in its company's
 * scope and its own transaction; the payment row lock stops it racing the passenger's own
 * check. Off in tests, which check through the passenger's page.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "transithub.payments.checking-enabled", havingValue = "true", matchIfMissing = true)
class PaymentChecker {

    private static final Logger log = LoggerFactory.getLogger(PaymentChecker.class);

    private record Waiting(UUID companyId, UUID bookingId) {
    }

    private final JdbcClient jdbc;
    private final OnlinePaymentService payments;

    PaymentChecker(JdbcClient jdbc, OnlinePaymentService payments) {
        this.jdbc = jdbc;
        this.payments = payments;
    }

    @Scheduled(initialDelayString = "20s", fixedDelayString = "${transithub.payments.check-interval:5s}")
    void run() {
        List<Waiting> waiting = TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                SELECT company_id, booking_id FROM payment WHERE status = 'REQUESTED' ORDER BY requested_at LIMIT 200
                """).query((rs, n) -> new Waiting(rs.getObject("company_id", UUID.class), rs.getObject("booking_id", UUID.class)))
                .list());
        for (Waiting w : waiting) {
            try {
                TenantContext.runAs(TenantScope.company(w.companyId()), () -> payments.check(w.bookingId()));
            } catch (RuntimeException e) {
                log.warn("Could not check the payment for booking {}: {}", w.bookingId(), e.getMessage());
            }
        }
    }
}
