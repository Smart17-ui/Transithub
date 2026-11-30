package com.transithub.ticketing.internal;

import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.identity.StaffDirectory;
import com.transithub.shared.notification.NotificationOutbox;

/**
 * Email alerts (WS-3): when something is waiting for someone (a refund to approve, a cash-up
 * to check), the company's staff who can act on it and who switched email alerts on get an
 * email. Never the person who caused it. Sent through the outbox, in the same transaction.
 */
@Component
class StaffAlerts {

    private final JdbcClient jdbc;
    private final StaffDirectory staff;
    private final NotificationOutbox outbox;
    private final Authorization authorization;

    StaffAlerts(JdbcClient jdbc, StaffDirectory staff, NotificationOutbox outbox, Authorization authorization) {
        this.jdbc = jdbc;
        this.staff = staff;
        this.outbox = outbox;
        this.authorization = authorization;
    }

    void waitingFor(UUID companyId, Permission canAct, String template, Map<String, ?> parameters) {
        UUID actor = authorization.currentUserId().orElse(null);
        for (UUID user : staff.companyHoldersOf(companyId, canAct)) {
            if (user.equals(actor)) {
                continue;
            }
            boolean wanted = jdbc.sql("SELECT email_alerts FROM user_setting WHERE user_id = :u").param("u", user)
                    .query(Boolean.class).optional().orElse(false);
            if (wanted) {
                outbox.enqueue(user.toString(), template, parameters, companyId);
            }
        }
    }
}
