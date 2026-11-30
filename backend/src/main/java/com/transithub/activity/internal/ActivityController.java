package com.transithub.activity.internal;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * The notifications centre: what has happened (the audit trail, in plain words on screen)
 * and every message TransitHub sent or is sending, with its delivery status. A company sees
 * only its own (row-level security); TransitHub staff see platform activity. Only for people
 * who may read the audit trail: see {@link #feed}.
 */
@RestController
class ActivityController {

    record Event(UUID id, Instant at, String action, String actor, String entityType, UUID entityId,
                 @Nullable String reason, @Nullable String details) {
    }

    record Message(UUID id, Instant createdAt, String template, String recipient, String channel, String status,
                   @Nullable Instant sentAt, int attempts, @Nullable String error) {
    }

    record Feed(List<Event> events, List<Message> messages) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;

    ActivityController(JdbcClient jdbc, Authorization authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    @GetMapping("/api/v1/activity")
    @Transactional(readOnly = true)
    Feed feed(@RequestParam(defaultValue = "40") int limit) {
        TenantScope scope = TenantContext.current();
        // The audit trail carries reasons (staff removals, cash differences, refund decisions)
        // and passenger names: TransitHub needs the audit permission, a company its managers
        // and supervisors (sales.view), never every role.
        if (scope.kind() == TenantScope.Kind.PLATFORM) {
            authorization.require(Permission.AUDIT_VIEW);
        } else if (scope.kind() == TenantScope.Kind.COMPANY) {
            authorization.requireInCompany(Permission.SALES_VIEW);
        } else {
            throw new AccessDeniedException("Notifications are for TransitHub and bus company staff.");
        }
        int n = Math.max(1, Math.min(limit, 200));
        // In company scope, row-level security already limits both tables to the company.
        String companyFilter = scope.kind() == TenantScope.Kind.COMPANY ? "a.company_id IS NOT NULL" : "a.company_id IS NULL";
        List<Event> events = jdbc.sql("""
                SELECT a.id, a.occurred_at, a.action, a.entity_type, a.entity_id, a.reason, a.details::text AS details,
                       coalesce(u.display_name, 'TransitHub') AS actor
                  FROM audit_event a
                  LEFT JOIN user_account u ON u.id::text = a.actor_id
                 WHERE %s
                 ORDER BY a.occurred_at DESC LIMIT :n
                """.formatted(companyFilter))
                .param("n", n)
                .query((rs, i) -> new Event(rs.getObject("id", UUID.class), rs.getTimestamp("occurred_at").toInstant(),
                        rs.getString("action"), rs.getString("actor"), rs.getString("entity_type"),
                        rs.getObject("entity_id", UUID.class), rs.getString("reason"), rs.getString("details")))
                .list();
        String outboxFilter = scope.kind() == TenantScope.Kind.COMPANY ? "o.company_id IS NOT NULL" : "o.company_id IS NULL";
        List<Message> messages = jdbc.sql("""
                SELECT o.id, o.created_at, o.template, o.sent_at, o.attempts, o.last_error,
                       CASE WHEN o.recipient_user_id LIKE 'ticket:%%' THEN 'SMS' ELSE 'Email' END AS channel,
                       coalesce(t.passenger_name, u.display_name, o.recipient_user_id) AS recipient
                  FROM notification_outbox o
                  LEFT JOIN ticket t ON o.recipient_user_id LIKE 'ticket:%%'
                                    AND t.id::text = substring(o.recipient_user_id FROM 8)
                  LEFT JOIN user_account u ON u.id::text = o.recipient_user_id
                 WHERE %s
                 ORDER BY o.created_at DESC LIMIT :n
                """.formatted(outboxFilter))
                .param("n", n)
                .query((rs, i) -> new Message(rs.getObject("id", UUID.class), rs.getTimestamp("created_at").toInstant(),
                        rs.getString("template"), rs.getString("recipient"), rs.getString("channel"),
                        rs.getTimestamp("sent_at") != null ? "SENT" : rs.getString("last_error") != null ? "RETRYING" : "QUEUED",
                        rs.getTimestamp("sent_at") == null ? null : rs.getTimestamp("sent_at").toInstant(),
                        rs.getInt("attempts"), rs.getString("last_error")))
                .list();
        return new Feed(events, messages);
    }
}
