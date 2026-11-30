package com.transithub.onboarding;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * A company as it was approved: its names, code and the people named on its application
 * (directors, owners). For TransitHub staff checking that a payout account is in the
 * company's or a director's name (BP-03 K). Read in the caller's scope: application
 * details are visible to platform staff only (row-level security).
 */
@Component
public class CompanyRecords {

    public record Person(String fullName, @Nullable String capacity, @Nullable String phone) {
    }

    public record CompanyRecord(UUID id, String companyCode, String legalName, @Nullable String tradingName,
                                @Nullable String contactPhone, List<Person> people) {
    }

    private final JdbcClient jdbc;

    CompanyRecords(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<CompanyRecord> find(UUID companyId) {
        record Head(UUID id, String code, String legalName, @Nullable String tradingName, @Nullable String phone,
                    @Nullable UUID registrationId) {
        }
        return jdbc.sql("""
                SELECT id, company_code, legal_name, trading_name, contact_phone, registration_id FROM companies WHERE id = :id
                """)
                .param("id", companyId)
                .query((rs, n) -> new Head(rs.getObject("id", UUID.class), rs.getString("company_code"),
                        rs.getString("legal_name"), rs.getString("trading_name"), rs.getString("contact_phone"),
                        rs.getObject("registration_id", UUID.class)))
                .optional()
                .map(h -> new CompanyRecord(h.id(), h.code(), h.legalName(), h.tradingName(), h.phone(),
                        h.registrationId() == null ? List.of() : people(h.registrationId())));
    }

    private List<Person> people(UUID registrationId) {
        return jdbc.sql("""
                SELECT full_name, capacity, phone FROM registration_representative
                 WHERE registration_id = :r AND removed_at IS NULL ORDER BY position
                """)
                .param("r", registrationId)
                .query((rs, n) -> new Person(rs.getString("full_name"), rs.getString("capacity"), rs.getString("phone")))
                .list();
    }
}
