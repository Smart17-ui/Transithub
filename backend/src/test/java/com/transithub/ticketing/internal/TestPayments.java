package com.transithub.ticketing.internal;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/** Test helper: one background check of a payment, as {@link PaymentChecker} does it (off in tests). */
@Component
public class TestPayments {

    private final OnlinePaymentService payments;

    TestPayments(OnlinePaymentService payments) {
        this.payments = payments;
    }

    public void backgroundCheck(UUID companyId, UUID paymentId) {
        TenantContext.runAs(TenantScope.company(companyId), () -> payments.checkPayment(paymentId));
    }
}
