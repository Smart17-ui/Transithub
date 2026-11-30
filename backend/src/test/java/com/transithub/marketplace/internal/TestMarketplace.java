package com.transithub.marketplace.internal;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/** Test helper: lists a company on the marketplace without the screens, and publishes the read model. */
@Component
public class TestMarketplace {

    private final JdbcClient jdbc;
    private final MarketplacePublisher publisher;

    TestMarketplace(JdbcClient jdbc, MarketplacePublisher publisher) {
        this.jdbc = jdbc;
        this.publisher = publisher;
    }

    /** A verified payout account and online sales switched on (1-hour cut-off), as after §5.1. */
    public void list(UUID companyId) {
        TenantContext.runAs(TenantScope.company(companyId), () -> {
            jdbc.sql("""
                    INSERT INTO company_payout_account (id, company_id, method, account_number, holder_kind, holder_name,
                                                        status, submitted_by, submitted_at, decided_by, decided_at,
                                                        phone_check_with, phone_check_number)
                    VALUES (:id, :c, 'MTN_MOMO', '+260966000000', 'COMPANY', 'Test Coaches Ltd', 'VERIFIED', :by, now(), :by, now(),
                            'Test director', '+260211000000')
                    """).param("id", UUID.randomUUID()).param("c", companyId).param("by", UUID.randomUUID()).update();
            jdbc.sql("""
                    INSERT INTO company_online_sales (company_id, enabled, cutoff_minutes, updated_by, updated_at)
                    VALUES (:c, true, 60, :by, now())
                    """).param("c", companyId).param("by", UUID.randomUUID()).update();
        });
    }

    public int publish() {
        return publisher.publish();
    }
}
