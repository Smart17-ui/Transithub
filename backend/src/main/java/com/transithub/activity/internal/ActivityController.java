package com.transithub.activity.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * The notifications centre (WS-1): what others did in the company (or on the platform, for
 * TransitHub staff), from the audit trail, plus every message TransitHub sent. Each person has
 * their own inbox over it: unread or read, mark all as read, delete from their own list, and
 * the kinds they chose to hide (WS-3). Deleting never touches the audit trail itself.
 *
 * <p>Only for people who may read the audit trail: TransitHub needs {@code audit.view}, a
 * company its managers and supervisors ({@code sales.view}). A company sees only its own
 * events (row-level security). Personal marks are read and written in platform scope,
 * always keyed by the signed-in person's own id.
 */
@RestController
class ActivityController {

    record Event(UUID id, Instant at, String action, String category, String actor, String entityType, UUID entityId,
                 @Nullable String reason, @Nullable String details, boolean read) {
    }

    record Message(UUID id, Instant createdAt, String template, String recipient, String channel, String status,
                   @Nullable Instant sentAt, int attempts, @Nullable String error) {
    }

    record Feed(List<Event> events, int unread, List<Message> messages) {
    }

    private record Marks(Map<UUID, Instant> read, Set<UUID> dismissed, @Nullable Instant readAllBefore, Set<String> hidden) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;

    ActivityController(JdbcClient jdbc, Authorization authorization) {
        this.jdbc = jdbc;
        this.authorization = authorization;
    }

    /** Not one transaction: the person's own marks are read on a platform-scoped connection of their own. */
    @GetMapping("/api/v1/activity")
    Feed feed(@RequestParam(defaultValue = "40") int limit) {
        TenantScope scope = requireAccess();
        UUID me = me();
        int n = Math.max(1, Math.min(limit, 200));
        Marks marks = marks(me);
        // In company scope, row-level security already limits both tables to the company.
        String companyFilter = scope.kind() == TenantScope.Kind.COMPANY ? "a.company_id IS NOT NULL" : "a.company_id IS NULL";
        List<Event> events = jdbc.sql("""
                SELECT a.id, a.occurred_at, a.action, a.entity_type, a.entity_id, a.reason, a.details::text AS details,
                       coalesce(u.display_name, 'TransitHub') AS actor
                  FROM audit_event a
                  LEFT JOIN user_account u ON u.id::text = a.actor_id
                 WHERE %s AND a.actor_id IS DISTINCT FROM :me
                 ORDER BY a.occurred_at DESC LIMIT :scan
                """.formatted(companyFilter))
                .param("me", me.toString()).param("scan", n * 3)
                .query((rs, i) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    Instant at = rs.getTimestamp("occurred_at").toInstant();
                    boolean read = marks.read().containsKey(id) || (marks.readAllBefore() != null && !at.isAfter(marks.readAllBefore()));
                    return new Event(id, at, rs.getString("action"), category(rs.getString("action")), rs.getString("actor"),
                            rs.getString("entity_type"), rs.getObject("entity_id", UUID.class), rs.getString("reason"),
                            rs.getString("details"), read);
                })
                .list().stream()
                .filter(e -> !marks.dismissed().contains(e.id()) && !marks.hidden().contains(e.category()))
                .limit(n)
                .toList();
        int unread = (int) events.stream().filter(e -> !e.read()).count();

        String outboxFilter = scope.kind() == TenantScope.Kind.COMPANY ? "o.company_id IS NOT NULL" : "o.company_id IS NULL";
        List<Message> messages = jdbc.sql("""
                SELECT o.id, o.created_at, o.template, o.sent_at, o.attempts, o.last_error,
                       CASE WHEN o.recipient_user_id LIKE 'ticket:%%' OR o.recipient_user_id LIKE 'booking:%%' THEN 'SMS'
                            ELSE 'Email' END AS channel,
                       coalesce(t.passenger_name, u.display_name,
                                CASE WHEN o.recipient_user_id LIKE 'booking:%%' THEN 'Online passenger' END,
                                o.recipient_user_id) AS recipient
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
        return new Feed(events, unread, messages);
    }

    @PostMapping("/api/v1/activity/{id}/read")
    ResponseEntity<Void> read(@PathVariable UUID id) {
        mark(id, "read_at");
        return ResponseEntity.noContent().build();
    }

    /** Deletes the notification from the signed-in person's list only; the audit trail keeps it. */
    @PostMapping("/api/v1/activity/{id}/dismissal")
    ResponseEntity<Void> dismiss(@PathVariable UUID id) {
        mark(id, "dismissed_at");
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/activity/read-all")
    ResponseEntity<Void> readAll() {
        requireAccess();
        UUID me = me();
        TenantContext.runAs(TenantScope.platform(), () -> jdbc.sql("""
                INSERT INTO user_setting (user_id, read_all_before, updated_at) VALUES (:me, now(), now())
                ON CONFLICT (user_id) DO UPDATE SET read_all_before = now(), updated_at = now()
                """).param("me", me).update());
        return ResponseEntity.noContent().build();
    }

    // --- helpers ---------------------------------------------------------------------------

    private void mark(UUID eventId, String column) {
        requireAccess();
        UUID me = me();
        int updated = TenantContext.callAs(TenantScope.platform(), () -> jdbc.sql("""
                INSERT INTO notification_receipt (user_id, audit_event_id, %1$s)
                SELECT :me, a.id, now() FROM audit_event a WHERE a.id = :id
                ON CONFLICT (user_id, audit_event_id) DO UPDATE SET %1$s = coalesce(notification_receipt.%1$s, now())
                """.formatted(column)).param("me", me).param("id", eventId).update());
        if (updated == 0) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND, "No such notification.");
        }
    }

    private Marks marks(UUID me) {
        return TenantContext.callAs(TenantScope.platform(), () -> {
            Map<UUID, Instant> read = new HashMap<>();
            Set<UUID> dismissed = new java.util.HashSet<>();
            jdbc.sql("SELECT audit_event_id, read_at, dismissed_at FROM notification_receipt WHERE user_id = :me")
                    .param("me", me)
                    .query((rs, i) -> {
                        UUID id = rs.getObject("audit_event_id", UUID.class);
                        Timestamp r = rs.getTimestamp("read_at");
                        if (r != null) {
                            read.put(id, r.toInstant());
                        }
                        if (rs.getTimestamp("dismissed_at") != null) {
                            dismissed.add(id);
                        }
                        return id;
                    }).list();
            record Setting(@Nullable Instant readAllBefore, String hidden) {
            }
            Setting s = jdbc.sql("SELECT read_all_before, hidden_categories FROM user_setting WHERE user_id = :me")
                    .param("me", me)
                    .query((rs, i) -> new Setting(rs.getTimestamp("read_all_before") == null ? null
                            : rs.getTimestamp("read_all_before").toInstant(), rs.getString("hidden_categories")))
                    .optional().orElse(new Setting(null, ""));
            Set<String> hidden = s.hidden().isBlank() ? Set.of() : Set.of(s.hidden().split(","));
            return new Marks(read, dismissed, s.readAllBefore(), hidden);
        });
    }

    /** The kind of notification, for the person's choices in Settings (WS-3). */
    static String category(String action) {
        if (action.startsWith("ticket.sold") || action.startsWith("ticket.back-captured") || action.startsWith("ticket.moved")
                || action.startsWith("booking.") || action.startsWith("payment.") || action.startsWith("ticket.name")
                || action.startsWith("ticket.boarded")) {
            return "sales";
        }
        if (action.startsWith("refund.") || action.startsWith("ticket.cancelled")) {
            return "refunds";
        }
        if (action.startsWith("shift.")) {
            return "cash";
        }
        if (action.startsWith("trip.") || action.startsWith("network.") || action.startsWith("fare.")) {
            return "operations";
        }
        if (action.startsWith("company.staff") || action.startsWith("staff.") || action.startsWith("company.setup")) {
            return "staff";
        }
        if (action.startsWith("online-sales.")) {
            return "online";
        }
        return "other";
    }

    /** TransitHub needs audit.view; a company its managers and supervisors (sales.view). */
    private TenantScope requireAccess() {
        TenantScope scope = TenantContext.current();
        if (scope.kind() == TenantScope.Kind.PLATFORM) {
            authorization.require(Permission.AUDIT_VIEW);
        } else if (scope.kind() == TenantScope.Kind.COMPANY) {
            authorization.requireInCompany(Permission.SALES_VIEW);
        } else {
            throw new AccessDeniedException("Notifications are for TransitHub and bus company staff.");
        }
        return scope;
    }

    private UUID me() {
        return authorization.currentUserId().orElseThrow(() -> new AccessDeniedException("Sign in first."));
    }
}
