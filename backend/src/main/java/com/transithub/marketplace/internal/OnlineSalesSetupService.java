package com.transithub.marketplace.internal;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.transithub.identity.Authorization;
import com.transithub.identity.Permission;
import com.transithub.identity.StaffDirectory;
import com.transithub.identity.StaffMember;
import com.transithub.onboarding.CompanyRecords;
import com.transithub.shared.audit.AuditRecorder;
import com.transithub.shared.id.UuidV7;
import com.transithub.shared.notification.NotificationOutbox;
import com.transithub.shared.security.SeparationOfDutiesException;

/**
 * Release 3 step 3a: what a company needs before its trips are sold online (spec §5.1).
 * <ul>
 *   <li>A payout account in the company's or a director's name, verified by a TransitHub
 *       Compliance Officer (BP-03 K). A new account replaces the old one, and online sales
 *       pause until the new one is verified.</li>
 *   <li>The company's own switch and its online cut-off (R3-5, R3-8).</li>
 *   <li>TransitHub's commission rate for the company, default {@value #DEFAULT_RATE}% (R3-9).</li>
 * </ul>
 * The company is <em>listed</em> (its trips can be sold online) only when it has switched
 * online sales on and its current payout account is verified.
 */
@Service
@Transactional
class OnlineSalesSetupService {

    static final String DEFAULT_RATE = "5.00";
    static final int DEFAULT_CUTOFF_MINUTES = 60;

    enum Method { MTN_MOMO, AIRTEL_MONEY, ZAMTEL_MONEY, BANK }

    enum HolderKind { COMPANY, DIRECTOR }

    record PayoutAccount(UUID id, Method method, String accountNumber, @Nullable String bankName, HolderKind holderKind,
                         String holderName, String status, Instant submittedAt, @Nullable Instant decidedAt,
                         @Nullable String decisionNote, long version) {
    }

    record Settings(boolean enabled, int cutoffMinutes, BigDecimal commissionRatePercent,
                    @Nullable PayoutAccount payoutAccount, @Nullable PayoutAccount lastRejected,
                    boolean listed, @Nullable String notListedBecause, long version) {
    }

    /** A payout account waiting for (or given) a decision, with what to check it against. */
    record Review(PayoutAccount account, UUID companyId, String companyCode, String legalName,
                  @Nullable String tradingName, @Nullable String companyPhone, List<CompanyRecords.Person> people) {
    }

    record CompanyRate(UUID companyId, String companyCode, String legalName, BigDecimal ratePercent,
                       boolean defaultRate, boolean listed) {
    }

    static class SetupRuleException extends RuntimeException {
        SetupRuleException(String message) {
            super(message);
        }
    }

    // Zambian mobile numbers: MTN 096/076, Airtel 097/077, Zamtel 095/075 (+260 and nine digits).
    private static final Pattern MTN = Pattern.compile("^\\+260(96|76)\\d{7}$");
    private static final Pattern AIRTEL = Pattern.compile("^\\+260(97|77)\\d{7}$");
    private static final Pattern ZAMTEL = Pattern.compile("^\\+260(95|75)\\d{7}$");
    private static final Pattern BANK_ACCOUNT = Pattern.compile("^\\d{6,20}$");

    private final JdbcClient jdbc;
    private final Authorization authorization;
    private final AuditRecorder audit;
    private final NotificationOutbox outbox;
    private final StaffDirectory staff;
    private final CompanyRecords companies;
    private final Clock clock;

    OnlineSalesSetupService(JdbcClient jdbc, Authorization authorization, AuditRecorder audit, NotificationOutbox outbox,
                            StaffDirectory staff, CompanyRecords companies, Clock clock) {
        this.jdbc = jdbc;
        this.authorization = authorization;
        this.audit = audit;
        this.outbox = outbox;
        this.staff = staff;
        this.companies = companies;
        this.clock = clock;
    }

    // --- the company's side ------------------------------------------------------

    @Transactional(readOnly = true)
    Settings settings() {
        UUID companyId = authorization.requireInCompany(Permission.ONLINE_SALES_MANAGE);
        return settingsOf(companyId);
    }

    PayoutAccount submitPayoutAccount(Method method, String accountNumber, @Nullable String bankName,
                                      HolderKind holderKind, String holderName) {
        UUID companyId = authorization.requireInCompany(Permission.ONLINE_SALES_MANAGE);
        String number = normaliseAccount(method, accountNumber);
        String bank = method == Method.BANK ? required(bankName, "Enter the bank's name.") : null;
        String holder = required(holderName, "Enter the name the account is held in.");
        lockCompany(companyId);
        jdbc.sql("""
                UPDATE company_payout_account SET status = 'REPLACED', replaced_at = :now, version = version + 1
                 WHERE company_id = :c AND status IN ('SUBMITTED', 'VERIFIED')
                """).param("now", now()).param("c", companyId).update();
        UUID id = UuidV7.generate();
        jdbc.sql("""
                INSERT INTO company_payout_account (id, company_id, method, account_number, bank_name, holder_kind,
                                                    holder_name, submitted_by, submitted_at)
                VALUES (:id, :c, :method, :number, :bank, :kind, :holder, :me, :now)
                """)
                .param("id", id).param("c", companyId).param("method", method.name()).param("number", number)
                .param("bank", bank).param("kind", holderKind.name()).param("holder", holder).param("me", me())
                .param("now", now()).update();
        audit.record("online-sales.payout-account-submitted", "PayoutAccount", id, companyId, null,
                Map.of("method", method.name(), "holderKind", holderKind.name()));
        String companyName = companies.find(companyId).map(CompanyRecords.CompanyRecord::legalName).orElse("");
        for (StaffMember officer : staff.platformHoldersOf(Permission.PAYOUT_VERIFY)) {
            outbox.enqueue(officer.id().toString(), "payout.submitted", Map.of("companyName", companyName), null);
        }
        // R3-13: a stolen login must not change where the money goes unnoticed. Every
        // administrator and the company's primary contact hear about it straight away.
        Map<String, String> alert = Map.of("companyName", companyName, "method", method.name(),
                "accountEnding", number.substring(Math.max(0, number.length() - 3)));
        for (UUID admin : staff.companyHoldersOf(companyId, Permission.ONLINE_SALES_MANAGE)) {
            outbox.enqueue(admin.toString(), "payout.changed", alert, companyId);
        }
        outbox.enqueue("company-contact:" + companyId, "payout.changed", alert, companyId);
        return account(id);
    }

    Settings updateSettings(long version, boolean enabled, int cutoffMinutes) {
        UUID companyId = authorization.requireInCompany(Permission.ONLINE_SALES_MANAGE);
        if (cutoffMinutes < 30 || cutoffMinutes > 180) {
            throw new SetupRuleException("Online sales must close between 30 minutes and 3 hours before departure.");
        }
        if (enabled && current(companyId).filter(a -> "VERIFIED".equals(a.status())).isEmpty()) {
            throw new SetupRuleException("Online sales can be switched on once TransitHub has verified your payout account.");
        }
        int updated;
        if (version < 0) {   // first time: no settings row yet
            updated = jdbc.sql("""
                    INSERT INTO company_online_sales (company_id, enabled, cutoff_minutes, updated_by, updated_at)
                    VALUES (:c, :enabled, :cutoff, :me, :now) ON CONFLICT (company_id) DO NOTHING
                    """)
                    .param("c", companyId).param("enabled", enabled).param("cutoff", cutoffMinutes).param("me", me())
                    .param("now", now()).update();
        } else {
            updated = jdbc.sql("""
                    UPDATE company_online_sales SET enabled = :enabled, cutoff_minutes = :cutoff, updated_by = :me,
                           updated_at = :now, version = version + 1
                     WHERE company_id = :c AND version = :version
                    """)
                    .param("enabled", enabled).param("cutoff", cutoffMinutes).param("me", me()).param("now", now())
                    .param("c", companyId).param("version", version).update();
        }
        if (updated == 0) {
            throw new OptimisticLockingFailureException("The online-sales settings were changed by someone else.");
        }
        audit.record(enabled ? "online-sales.switched-on" : "online-sales.switched-off", "Company", companyId, companyId,
                null, Map.of("cutoffMinutes", cutoffMinutes));
        return settingsOf(companyId);
    }

    // --- TransitHub's side ---------------------------------------------------------

    /** Payout accounts waiting for a decision, oldest first, each with the company's record. */
    @Transactional(readOnly = true)
    List<Review> waiting() {
        authorization.require(Permission.PAYOUT_VERIFY);
        requirePlatform();
        return jdbc.sql("SELECT id FROM company_payout_account WHERE status = 'SUBMITTED' ORDER BY submitted_at")
                .query(UUID.class).list().stream().map(this::review).toList();
    }

    /**
     * @param phoneConfirmedWith when verifying: who at the company confirmed the account when the
     *                           officer phoned the number from its approved application (R3-13)
     */
    Review decide(UUID accountId, long version, boolean verify, @Nullable String note, @Nullable String phoneConfirmedWith) {
        authorization.require(Permission.PAYOUT_VERIFY);
        requirePlatform();
        UUID submittedBy = jdbc.sql("SELECT submitted_by FROM company_payout_account WHERE id = :id")
                .param("id", accountId).query(UUID.class).optional()
                .orElseThrow(() -> new SetupRuleException("Unknown payout account."));
        if (submittedBy.equals(me())) {
            throw new SeparationOfDutiesException("You added this payout account, so another officer must verify it.");
        }
        String reason = note == null || note.isBlank() ? null : note.strip();
        if (!verify && reason == null) {
            throw new SetupRuleException("Say why the account is rejected, so the company can put it right.");
        }
        String confirmedWith = phoneConfirmedWith == null || phoneConfirmedWith.isBlank() ? null : phoneConfirmedWith.strip();
        String calledNumber = null;
        if (verify) {
            if (confirmedWith == null) {
                throw new SetupRuleException("Phone the company on the number from its approved application first, "
                        + "and record who confirmed the account.");
            }
            UUID companyId = jdbc.sql("SELECT company_id FROM company_payout_account WHERE id = :id").param("id", accountId)
                    .query(UUID.class).single();
            calledNumber = companies.find(companyId).map(CompanyRecords.CompanyRecord::contactPhone)
                    .filter(phone -> !phone.isBlank())
                    .orElseThrow(() -> new SetupRuleException("The company has no phone number on its approved application. "
                            + "Ask our team to add it before verifying."));
        }
        int updated = jdbc.sql("""
                UPDATE company_payout_account SET status = :status, decided_by = :me, decided_at = :now,
                       decision_note = :note, phone_check_with = :with, phone_check_number = :number,
                       version = version + 1
                 WHERE id = :id AND version = :version AND status = 'SUBMITTED'
                """)
                .param("status", verify ? "VERIFIED" : "REJECTED").param("me", me()).param("now", now())
                .param("note", reason).param("with", confirmedWith).param("number", calledNumber)
                .param("id", accountId).param("version", version).update();
        if (updated == 0) {
            throw new OptimisticLockingFailureException("This payout account was changed or already decided.");
        }
        Review review = review(accountId);
        audit.record(verify ? "online-sales.payout-account-verified" : "online-sales.payout-account-rejected",
                "PayoutAccount", accountId, review.companyId(), reason,
                verify ? Map.of("phoneConfirmedWith", confirmedWith, "phoneCalled", calledNumber) : null);
        outbox.enqueue(submittedBy.toString(), verify ? "payout.verified" : "payout.rejected",
                reason == null ? Map.of("companyName", review.legalName())
                        : Map.of("companyName", review.legalName(), "reason", reason),
                review.companyId());
        return review;
    }

    @Transactional(readOnly = true)
    List<CompanyRate> rates() {
        authorization.require(Permission.COMMISSION_MANAGE);
        requirePlatform();
        return jdbc.sql("""
                SELECT c.id, c.company_code, c.legal_name, r.rate_percent,
                       (s.enabled AND EXISTS (SELECT 1 FROM company_payout_account p
                                               WHERE p.company_id = c.id AND p.status = 'VERIFIED')) AS listed
                  FROM companies c
                  LEFT JOIN company_commission_rate r ON r.company_id = c.id
                  LEFT JOIN company_online_sales s ON s.company_id = c.id
                 WHERE c.operational_status = 'ACTIVE'
                 ORDER BY c.legal_name
                """)
                .query((rs, n) -> new CompanyRate(rs.getObject("id", UUID.class), rs.getString("company_code"),
                        rs.getString("legal_name"),
                        rs.getBigDecimal("rate_percent") == null ? new BigDecimal(DEFAULT_RATE) : rs.getBigDecimal("rate_percent"),
                        rs.getBigDecimal("rate_percent") == null, rs.getBoolean("listed")))
                .list();
    }

    CompanyRate setRate(UUID companyId, BigDecimal ratePercent) {
        authorization.require(Permission.COMMISSION_MANAGE);
        requirePlatform();
        if (ratePercent.signum() < 0 || ratePercent.compareTo(new BigDecimal("30")) > 0 || ratePercent.scale() > 2) {
            throw new SetupRuleException("The commission is a percentage from 0 to 30, with at most two decimals.");
        }
        BigDecimal rate = ratePercent.setScale(2, RoundingMode.UNNECESSARY);
        if (companies.find(companyId).isEmpty()) {
            throw new SetupRuleException("Unknown company.");
        }
        jdbc.sql("""
                INSERT INTO company_commission_rate (company_id, rate_percent, set_by, set_at)
                VALUES (:c, :rate, :me, :now)
                ON CONFLICT (company_id) DO UPDATE SET rate_percent = :rate, set_by = :me, set_at = :now,
                       version = company_commission_rate.version + 1
                """).param("c", companyId).param("rate", rate).param("me", me()).param("now", now()).update();
        audit.record("online-sales.commission-rate-set", "Company", companyId, companyId, null,
                Map.of("ratePercent", rate.toPlainString()));
        return rates().stream().filter(r -> r.companyId().equals(companyId)).findFirst().orElseThrow();
    }

    // --- helpers -----------------------------------------------------------------

    private Settings settingsOf(UUID companyId) {
        record Row(boolean enabled, int cutoff, long version) {
        }
        Optional<Row> row = jdbc.sql("SELECT enabled, cutoff_minutes, version FROM company_online_sales WHERE company_id = :c")
                .param("c", companyId)
                .query((rs, n) -> new Row(rs.getBoolean("enabled"), rs.getInt("cutoff_minutes"), rs.getLong("version")))
                .optional();
        BigDecimal rate = jdbc.sql("SELECT rate_percent FROM company_commission_rate WHERE company_id = :c")
                .param("c", companyId).query(BigDecimal.class).optional().orElse(new BigDecimal(DEFAULT_RATE));
        Optional<PayoutAccount> current = current(companyId);
        Optional<PayoutAccount> rejected = jdbc.sql("""
                SELECT id FROM company_payout_account WHERE company_id = :c AND status = 'REJECTED'
                 ORDER BY decided_at DESC LIMIT 1
                """).param("c", companyId).query(UUID.class).optional().map(this::account)
                // Only worth showing while nothing newer is waiting or verified.
                .filter(r -> current.isEmpty() || current.get().submittedAt().isBefore(r.submittedAt()));
        boolean enabled = row.map(Row::enabled).orElse(false);
        boolean verified = current.filter(a -> "VERIFIED".equals(a.status())).isPresent();
        String why = !enabled ? "Online sales are switched off."
                : verified ? null
                : current.isPresent() ? "Paused until TransitHub verifies your new payout account."
                : "Add a payout account.";
        return new Settings(enabled, row.map(Row::cutoff).orElse(DEFAULT_CUTOFF_MINUTES), rate, current.orElse(null),
                rejected.orElse(null), enabled && verified, why, row.map(Row::version).orElse(-1L));
    }

    private Optional<PayoutAccount> current(UUID companyId) {
        return jdbc.sql("SELECT id FROM company_payout_account WHERE company_id = :c AND status IN ('SUBMITTED', 'VERIFIED')")
                .param("c", companyId).query(UUID.class).optional().map(this::account);
    }

    private PayoutAccount account(UUID id) {
        return jdbc.sql("""
                SELECT id, method, account_number, bank_name, holder_kind, holder_name, status, submitted_at,
                       decided_at, decision_note, version
                  FROM company_payout_account WHERE id = :id
                """).param("id", id)
                .query((rs, n) -> new PayoutAccount(rs.getObject("id", UUID.class), Method.valueOf(rs.getString("method")),
                        rs.getString("account_number"), rs.getString("bank_name"),
                        HolderKind.valueOf(rs.getString("holder_kind")), rs.getString("holder_name"), rs.getString("status"),
                        rs.getTimestamp("submitted_at").toInstant(),
                        rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant(),
                        rs.getString("decision_note"), rs.getLong("version")))
                .single();
    }

    private Review review(UUID accountId) {
        UUID companyId = jdbc.sql("SELECT company_id FROM company_payout_account WHERE id = :id").param("id", accountId)
                .query(UUID.class).single();
        CompanyRecords.CompanyRecord company = companies.find(companyId).orElseThrow();
        return new Review(account(accountId), companyId, company.companyCode(), company.legalName(), company.tradingName(),
                company.contactPhone(), company.people());
    }

    /** Two administrators adding accounts at the same moment must not both become current. */
    private void lockCompany(UUID companyId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtext('transithub.payout-account.' || :c))")
                .param("c", companyId.toString()).query().singleRow();
    }

    static String normaliseAccount(Method method, String raw) {
        String compact = raw == null ? "" : raw.replaceAll("[\\s-]", "");
        if (method == Method.BANK) {
            if (!BANK_ACCOUNT.matcher(compact).matches()) {
                throw new SetupRuleException("A bank account number has 6 to 20 digits.");
            }
            return compact;
        }
        String phone = compact.startsWith("+260") ? compact
                : compact.startsWith("260") ? "+" + compact
                : compact.startsWith("0") ? "+260" + compact.substring(1)
                : compact;
        Pattern expected = method == Method.MTN_MOMO ? MTN : method == Method.AIRTEL_MONEY ? AIRTEL : ZAMTEL;
        if (!expected.matcher(phone).matches()) {
            throw new SetupRuleException(switch (method) {
                case MTN_MOMO -> "An MTN MoMo number starts with 096 or 076 and has 10 digits.";
                case AIRTEL_MONEY -> "An Airtel Money number starts with 097 or 077 and has 10 digits.";
                default -> "A Zamtel Money number starts with 095 or 075 and has 10 digits.";
            });
        }
        return phone;
    }

    private static String required(@Nullable String value, String message) {
        if (value == null || value.isBlank()) {
            throw new SetupRuleException(message);
        }
        return value.strip().replaceAll("\\s+", " ");
    }

    private void requirePlatform() {
        if (com.transithub.shared.tenancy.TenantContext.current().kind()
                != com.transithub.shared.tenancy.TenantScope.Kind.PLATFORM) {
            throw new AccessDeniedException("This is TransitHub staff work.");
        }
    }

    private UUID me() {
        return authorization.currentUserId().orElseThrow(() -> new AccessDeniedException("Sign in first."));
    }

    private Timestamp now() {
        return Timestamp.from(clock.instant());
    }
}
