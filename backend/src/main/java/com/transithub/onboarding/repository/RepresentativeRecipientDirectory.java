package com.transithub.onboarding.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.transithub.shared.notification.RecipientDirectory;

/**
 * A company's representative, who may have no TransitHub account yet, addressed as
 * {@code representative:<id>}: reached by email if given, otherwise by phone (SMS).
 */
@Component
class RepresentativeRecipientDirectory implements RecipientDirectory {

    private static final String PREFIX = "representative:";

    private final JdbcClient jdbc;

    RepresentativeRecipientDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A company's primary contact from its approved application, e.g. for payout-account alerts (R3-13). */
    static final String COMPANY_CONTACT = "company-contact:";

    @Override
    public Optional<Contact> find(String recipient) {
        if (recipient.startsWith(COMPANY_CONTACT)) {
            return companyContact(recipient.substring(COMPANY_CONTACT.length()));
        }
        if (!recipient.startsWith(PREFIX)) {
            return Optional.empty();
        }
        UUID id;
        try {
            id = UUID.fromString(recipient.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT full_name, email, phone FROM registration_representative WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Contact(rs.getString("full_name"), rs.getString("email"), rs.getString("phone")))
                .optional();
    }

    private Optional<Contact> companyContact(String companyId) {
        UUID id;
        try {
            id = UUID.fromString(companyId);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        Optional<Contact> primary = jdbc.sql("""
                SELECT r.full_name, r.email, r.phone
                  FROM companies c JOIN registration_representative r ON r.registration_id = c.registration_id
                 WHERE c.id = :id AND r.primary_contact AND r.removed_at IS NULL
                 LIMIT 1
                """).param("id", id)
                .query((rs, n) -> new Contact(rs.getString("full_name"), rs.getString("email"), rs.getString("phone")))
                .optional();
        return primary.isPresent() ? primary : jdbc.sql(
                        "SELECT legal_name, contact_email, contact_phone FROM companies WHERE id = :id")
                .param("id", id)
                .query((rs, n) -> new Contact(rs.getString("legal_name"), rs.getString("contact_email"), rs.getString("contact_phone")))
                .optional();
    }
}
