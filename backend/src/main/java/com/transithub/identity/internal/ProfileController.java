package com.transithub.identity.internal;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.identity.Authorization;
import com.transithub.identity.IdentityProviderAdmin;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;
import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * The signed-in person's own profile and settings (WS-2, WS-3).
 * <ul>
 *   <li>Profile: name, email, phone, company and roles. People change their own name and
 *       phone; their email is their sign-in, changed by their administrator; roles never by
 *       themselves.</li>
 *   <li>Settings: which kinds of notifications appear in their list, and email alerts.
 *       Passwords and authenticators are changed on the sign-in service's own screens, so
 *       TransitHub never handles them; "sign out everywhere" ends every session there.</li>
 * </ul>
 * Everything is keyed by the signed-in person's own id, from their verified token.
 */
@RestController
class ProfileController {

    private static final Logger log = LoggerFactory.getLogger(ProfileController.class);

    /** The kinds of notifications a person may hide (WS-3). */
    static final List<String> CATEGORIES = List.of("sales", "refunds", "cash", "operations", "staff", "online", "other");

    record RoleHeld(String role, @Nullable String companyName) {
    }

    record Profile(UUID userId, String displayName, @Nullable String email, @Nullable String phone, List<RoleHeld> roles,
                   Instant memberSince) {
    }

    record ProfileUpdate(@NotBlank @Size(max = 200) String displayName, @Nullable @Size(max = 20) String phone) {
    }

    record Settings(List<String> hiddenCategories, boolean emailAlerts, List<String> categories) {
    }

    record SettingsUpdate(@NotNull List<String> hiddenCategories, boolean emailAlerts) {
    }

    static class ProfileRuleException extends RuntimeException {
        ProfileRuleException(String message) {
            super(message);
        }
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final IdentityProviderAdmin identityProvider;
    private final AuditRecorder audit;
    private final org.springframework.transaction.support.TransactionTemplate transactions;

    ProfileController(JdbcClient jdbc, Authorization authorization, IdentityProviderAdmin identityProvider, AuditRecorder audit,
                      org.springframework.transaction.support.TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.identityProvider = identityProvider;
        this.audit = audit;
        this.transactions = transactions;
    }

    @GetMapping("/api/v1/me/profile")
    Profile profile() {
        UUID me = me();
        return asMe(() -> load(me));
    }

    @PutMapping("/api/v1/me/profile")
    Profile updateProfile(@Valid @RequestBody ProfileUpdate r) {
        UUID me = me();
        String name = r.displayName().strip().replaceAll("\\s+", " ");
        String phone = normalisePhone(r.phone());
        String subject = asMe(() -> {
            jdbc.sql("UPDATE user_account SET display_name = :name, phone = :phone, updated_at = now(), version = version + 1 WHERE id = :me")
                    .param("name", name).param("phone", phone).param("me", me).update();
            audit.record("user.profile-updated", "UserAccount", me, null, null, null);
            return jdbc.sql("SELECT identity_subject FROM user_account WHERE id = :me").param("me", me).query(String.class).single();
        });
        // The sign-in service shows the same name; if it can't be reached now, TransitHub's record still changed.
        int space = name.indexOf(' ');
        try {
            identityProvider.updateName(subject, space < 0 ? name : name.substring(0, space), space < 0 ? "" : name.substring(space + 1));
        } catch (IdentityProviderAdmin.UnavailableException e) {
            log.warn("Name for user {} not updated at the sign-in service: {}", me, e.getMessage());
        }
        return asMe(() -> load(me));
    }

    @GetMapping("/api/v1/me/settings")
    Settings settings() {
        UUID me = me();
        return asMe(() -> loadSettings(me));
    }

    @PutMapping("/api/v1/me/settings")
    Settings updateSettings(@Valid @RequestBody SettingsUpdate r) {
        UUID me = me();
        Set<String> hidden = new LinkedHashSet<>(r.hiddenCategories());
        if (!CATEGORIES.containsAll(hidden)) {
            throw new ProfileRuleException("Unknown kind of notification.");
        }
        return asMe(() -> {
            jdbc.sql("""
                    INSERT INTO user_setting (user_id, hidden_categories, email_alerts, updated_at) VALUES (:me, :hidden, :alerts, now())
                    ON CONFLICT (user_id) DO UPDATE SET hidden_categories = :hidden, email_alerts = :alerts, updated_at = now()
                    """).param("me", me).param("hidden", String.join(",", hidden)).param("alerts", r.emailAlerts()).update();
            return loadSettings(me);
        });
    }

    /** Ends every sign-in session of the person, on every device; the page then signs out here too. */
    @PostMapping("/api/v1/me/sign-out-everywhere")
    ResponseEntity<Void> signOutEverywhere() {
        UUID me = me();
        String subject = asMe(() -> {
            audit.record("user.signed-out-everywhere", "UserAccount", me, null, null, null);
            return jdbc.sql("SELECT identity_subject FROM user_account WHERE id = :me").param("me", me).query(String.class).single();
        });
        identityProvider.signOutEverywhere(subject);
        return ResponseEntity.noContent().build();
    }

    // --- helpers ----------------------------------------------------------------------------

    private Profile load(UUID me) {
        record Row(String name, @Nullable String email, @Nullable String phone, Instant created) {
        }
        Row row = jdbc.sql("SELECT display_name, email, phone, created_at FROM user_account WHERE id = :me").param("me", me)
                .query((rs, n) -> new Row(rs.getString("display_name"), rs.getString("email"), rs.getString("phone"),
                        rs.getTimestamp("created_at").toInstant()))
                .single();
        List<RoleHeld> roles = jdbc.sql("""
                SELECT ra.role_code, coalesce(nullif(trim(c.trading_name), ''), c.legal_name) AS company
                  FROM role_assignment ra LEFT JOIN companies c ON c.id = ra.company_id
                 WHERE ra.user_id = :me AND ra.revoked_at IS NULL AND ra.valid_from <= now()
                   AND (ra.valid_until IS NULL OR ra.valid_until > now())
                 ORDER BY company NULLS FIRST, ra.role_code
                """).param("me", me)
                .query((rs, n) -> new RoleHeld(rs.getString("role_code"), rs.getString("company"))).list();
        return new Profile(me, row.name(), row.email(), row.phone(), roles, row.created());
    }

    private Settings loadSettings(UUID me) {
        record Row(String hidden, boolean alerts) {
        }
        Row row = jdbc.sql("SELECT hidden_categories, email_alerts FROM user_setting WHERE user_id = :me").param("me", me)
                .query((rs, n) -> new Row(rs.getString("hidden_categories"), rs.getBoolean("email_alerts")))
                .optional().orElse(new Row("", false));
        List<String> hidden = row.hidden().isBlank() ? List.of() : Arrays.asList(row.hidden().split(","));
        return new Settings(hidden, row.alerts(), CATEGORIES);
    }

    /** The person's own rows, read and written as TransitHub (platform scope), keyed by their own id. */
    private <T> T asMe(java.util.function.Supplier<T> work) {
        return TenantContext.callAs(TenantScope.platform(), () -> transactions.execute(status -> work.get()));
    }

    private UUID me() {
        return authorization.currentUserId().orElseThrow(() -> new AccessDeniedException("Sign in first."));
    }

    static @Nullable String normalisePhone(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String compact = raw.replaceAll("[\\s()-]", "");
        String phone = compact.startsWith("+") ? compact : compact.startsWith("0") ? "+260" + compact.substring(1) : compact;
        if (!phone.matches("^\\+\\d{9,15}$")) {
            throw new ProfileRuleException("Enter your phone number, for example 0977 123 456.");
        }
        return phone;
    }

    @ExceptionHandler(ProfileRuleException.class)
    ProblemDetail rule(ProfileRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not possible", e.getMessage(), "profile-rule");
    }
}
