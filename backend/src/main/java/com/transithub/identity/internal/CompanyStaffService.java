package com.transithub.identity.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.IdentityProviderAdmin;
import com.transithub.identity.Permission;
import com.transithub.identity.Role;
import com.transithub.identity.UserProvisioning;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.tenancy.TenantContext;
import com.transithub.shared.tenancy.TenantScope;

/**
 * A company's own staff (Release 2 §5.1, decision R2-9): the Company Administrator adds
 * people, grants and removes company roles, and removes people from the company.
 *
 * <p>Everything happens in the company's own scope: row-level security (V20) lets a
 * company write only its own role assignments. Removing someone from a company takes
 * away that company's roles; it never disables their sign-in, because the same person
 * may also work for another company. Nobody changes their own access, and the last
 * active Company Administrator keeps the role.
 */
@Service
@Transactional
class CompanyStaffService {

    /** Roles a company may give: its own, never TransitHub's. */
    static final Set<Role> COMPANY_ROLES = Set.of(Role.COMPANY_ADMINISTRATOR, Role.OPERATIONS_MANAGER,
            Role.TICKET_AGENT, Role.TICKET_SUPERVISOR, Role.CONDUCTOR);

    record Member(UUID id, String displayName, @Nullable String email, String status, List<String> roles,
                  @Nullable Instant since) {
    }

    record Added(UUID userId, boolean reusedExistingAccount) {
    }

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final IdentityProviderAdmin identityProvider;
    private final UserProvisioning users;
    private final AuditRecorder audit;

    CompanyStaffService(JdbcClient jdbc, Authorization authorization, IdentityProviderAdmin identityProvider,
                        UserProvisioning users, AuditRecorder audit) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.identityProvider = identityProvider;
        this.users = users;
        this.audit = audit;
    }

    /** Everyone who holds, or held, a role in this company, with their current roles. */
    @Transactional(readOnly = true)
    List<Member> list() {
        UUID companyId = requireManager();
        record Row(UUID id, String name, @Nullable String email, String status, @Nullable String role,
                   @Nullable Instant grantedAt) {
        }
        List<Row> rows = jdbc.sql("""
                SELECT u.id, u.display_name, u.email, u.status, ra.role_code, ra.granted_at
                  FROM user_account u
                  LEFT JOIN role_assignment ra
                         ON ra.user_id = u.id AND ra.company_id = :companyId AND ra.revoked_at IS NULL
                        AND (ra.valid_until IS NULL OR ra.valid_until > now())
                 WHERE EXISTS (SELECT 1 FROM role_assignment any_ra
                                WHERE any_ra.user_id = u.id AND any_ra.company_id = :companyId)
                 ORDER BY u.display_name, u.id, ra.role_code
                """)
                .param("companyId", companyId)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("display_name"),
                        rs.getString("email"), rs.getString("status"), rs.getString("role_code"),
                        rs.getTimestamp("granted_at") == null ? null : rs.getTimestamp("granted_at").toInstant()))
                .list();
        Map<UUID, Member> byId = new LinkedHashMap<>();
        for (Row row : rows) {
            Member member = byId.computeIfAbsent(row.id(), id -> new Member(id, row.name(), row.email(), row.status(),
                    new ArrayList<>(), row.grantedAt()));
            if (row.role() != null) {
                member.roles().add(row.role());
            }
        }
        return List.copyOf(byId.values());
    }

    /**
     * Adds a person with company roles. SS-15: an existing sign-in account with this email
     * is reused, never duplicated. New people get the set-up email (password, email
     * confirmation, authenticator); people who already have a password must add an authenticator.
     */
    Added add(String email, String firstName, String lastName, Set<Role> roles) {
        UUID companyId = requireManager();
        requireCompanyRoles(roles);
        if (roles.isEmpty()) {
            throw new StaffManagementService.StaffRuleException("Choose at least one role.");
        }
        String normalisedEmail = email.strip().toLowerCase(Locale.ROOT);
        String name = (firstName.strip() + " " + lastName.strip()).strip();

        Optional<IdentityProviderAdmin.ProviderUser> existing = identityProvider.findByEmail(normalisedEmail);
        String subject = existing.map(IdentityProviderAdmin.ProviderUser::subject)
                .orElseGet(() -> identityProvider.createUser(normalisedEmail, firstName.strip(), lastName.strip()));

        UUID userId;
        try {
            userId = users.ensureUser(subject, name, normalisedEmail);
        } catch (UserProvisioning.AccountDisabledException disabled) {
            throw new StaffManagementService.StaffRuleException(
                    "This person's TransitHub account is disabled. Contact TransitHub support.");
        }
        requireNotSelf(userId);
        for (Role role : roles) {
            users.grantCompanyRole(userId, role, companyId, actor());
        }
        audit.record("company.staff-added", "UserAccount", userId, companyId, null,
                Map.of("roles", roles.stream().map(Role::name).sorted().toList(),
                        "reusedExistingAccount", existing.isPresent()));

        boolean ready = existing.isPresent() && identityProvider.hasPassword(subject);
        if (ready) {
            identityProvider.requireAuthenticator(subject);
        } else {
            identityProvider.sendSetupEmail(subject);
        }
        return new Added(userId, ready);
    }

    void grantRole(UUID userId, Role role) {
        UUID companyId = requireManager();
        requireCompanyRoles(Set.of(role));
        requireNotSelf(userId);
        Member member = member(userId);
        if (!"ACTIVE".equals(member.status())) {
            throw new StaffManagementService.StaffRuleException(
                    "This person's TransitHub account is disabled. Contact TransitHub support.");
        }
        if (member.roles().contains(role.name())) {
            return;
        }
        users.grantCompanyRole(userId, role, companyId, actor());
        audit.record("company.role-granted", "UserAccount", userId, companyId, null, Map.of("role", role.name()));
    }

    void revokeRole(UUID userId, Role role, String reason) {
        UUID companyId = requireManager();
        requireCompanyRoles(Set.of(role));
        requireNotSelf(userId);
        lockAdministrators(companyId);
        if (role == Role.COMPANY_ADMINISTRATOR && activeAdministrators(companyId).equals(Set.of(userId))) {
            throw new StaffManagementService.StaffRuleException(
                    "This is the company's last administrator. Give the role to someone else first.");
        }
        if (revoke(userId, companyId, role.name(), reason) == 0) {
            throw new StaffManagementService.StaffRuleException("This person does not hold that role.");
        }
        audit.record("company.role-revoked", "UserAccount", userId, companyId, reason.strip(),
                Map.of("role", role.name()));
    }

    /** Takes away every role this person holds in the company. Their sign-in stays (other companies). */
    void remove(UUID userId, String reason) {
        UUID companyId = requireManager();
        requireNotSelf(userId);
        lockAdministrators(companyId);
        Member member = member(userId);
        if (member.roles().contains(Role.COMPANY_ADMINISTRATOR.name())
                && activeAdministrators(companyId).equals(Set.of(userId))) {
            throw new StaffManagementService.StaffRuleException(
                    "This is the company's last administrator. Give the role to someone else first.");
        }
        if (revoke(userId, companyId, null, reason) == 0) {
            throw new StaffManagementService.StaffRuleException("This person has no roles in the company.");
        }
        audit.record("company.staff-removed", "UserAccount", userId, companyId, reason.strip(),
                Map.of("roles", member.roles()));
    }

    void resendSetupEmail(UUID userId) {
        UUID companyId = requireManager();
        // Only for someone who works here now and hasn't finished setting up: the set-up
        // actions (new password, authenticator) would otherwise be forced on a former
        // employee's working account, perhaps used for another company.
        if (member(userId).roles().isEmpty()) {
            throw new StaffManagementService.StaffRuleException("This person no longer works for the company.");
        }
        String subject = subjectOf(userId);
        if (identityProvider.hasPassword(subject)) {
            throw new StaffManagementService.StaffRuleException(
                    "This person has already set up their account. They can reset a forgotten password on the sign-in page.");
        }
        identityProvider.sendSetupEmail(subject);
        audit.record("company.setup-email-sent", "UserAccount", userId, companyId, null, null);
    }

    // --- helpers ---------------------------------------------------------------

    private int revoke(UUID userId, UUID companyId, @Nullable String role, String reason) {
        return jdbc.sql("""
                UPDATE role_assignment
                   SET revoked_at = now(), revoked_by = :by, revoke_reason = :reason
                 WHERE user_id = :userId AND company_id = :companyId AND revoked_at IS NULL
                   AND (CAST(:role AS VARCHAR) IS NULL OR role_code = :role)
                """)
                .param("by", actor()).param("reason", reason.strip()).param("userId", userId)
                .param("companyId", companyId).param("role", role)
                .update();
    }

    /** Two administrators removing each other at the same moment must not both succeed. */
    private void lockAdministrators(UUID companyId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('transithub.company-administrators.' || :c))")
                .param("c", companyId.toString()).query().singleRow();
    }

    private Set<UUID> activeAdministrators(UUID companyId) {
        return new LinkedHashSet<>(jdbc.sql("""
                SELECT DISTINCT ra.user_id FROM role_assignment ra JOIN user_account u ON u.id = ra.user_id
                 WHERE ra.role_code = 'COMPANY_ADMINISTRATOR' AND ra.company_id = :companyId AND ra.revoked_at IS NULL
                   AND (ra.valid_until IS NULL OR ra.valid_until > now()) AND u.status = 'ACTIVE'
                """).param("companyId", companyId).query(UUID.class).list());
    }

    private Member member(UUID userId) {
        return list().stream().filter(m -> m.id().equals(userId)).findFirst()
                .orElseThrow(() -> new StaffManagementService.StaffRuleException("No staff member with this id."));
    }

    private String subjectOf(UUID userId) {
        return jdbc.sql("SELECT identity_subject FROM user_account WHERE id = :id").param("id", userId)
                .query(String.class).single();
    }

    private UUID requireManager() {
        authorization.require(Permission.COMPANY_USER_MANAGE);
        TenantScope scope = TenantContext.current();
        if (scope.kind() != TenantScope.Kind.COMPANY) {
            throw new AccessDeniedException("Company staff are managed from within the company.");
        }
        return scope.companyId();
    }

    private void requireNotSelf(UUID userId) {
        if (userId.equals(authorization.currentUserId().orElse(null))) {
            throw new StaffManagementService.StaffRuleException(
                    "You cannot change your own access. Ask another administrator.");
        }
    }

    private static void requireCompanyRoles(Set<Role> roles) {
        if (!COMPANY_ROLES.containsAll(roles)) {
            throw new StaffManagementService.StaffRuleException("Only company roles can be given here.");
        }
    }

    private String actor() {
        return authorization.currentUserId().map(UUID::toString)
                .orElseThrow(() -> new AccessDeniedException("Sign in first."));
    }
}
