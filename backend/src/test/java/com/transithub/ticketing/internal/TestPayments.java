package com.transithub.ticketing.internal;

import java.time.Clock;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/** Test helper: one background check of a payment, as {@link PaymentChecker} does it (off in tests). */
@Component
public class TestPayments {

    private final OnlinePaymentService payments;
    private final JdbcClient jdbc;
    private final Clock clock;

    TestPayments(OnlinePaymentService payments, JdbcClient jdbc, Clock clock) {
        this.payments = payments;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Whether the background check would pick this payment now (runs the job's own query). */
    public boolean isDue(UUID paymentId) {
        return PaymentChecker.due(jdbc, clock).stream().anyMatch(w -> w.paymentId().equals(paymentId));
    }

    public void backgroundCheck(UUID companyId, UUID paymentId) {
        TenantContext.runAs(TenantScope.company(companyId), () -> payments.checkPayment(paymentId));
    }
}
