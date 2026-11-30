package com.transithub.marketplace.internal;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ProblemCodes;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Release 3 §5.1: payout accounts, the online-sales switch and cut-off, and commission rates. */
@RestController
class OnlineSalesSetupController {

    static final String SETUP_RULE = "online-sales-rule";

    private final OnlineSalesSetupService setup;

    OnlineSalesSetupController(OnlineSalesSetupService setup) {
        this.setup = setup;
    }

    record SettingsUpdate(@NotNull Long version, boolean enabled, int cutoffMinutes) {
    }

    record PayoutAccountRequest(@NotNull OnlineSalesSetupService.Method method,
                                @NotBlank @Size(max = 40) String accountNumber,
                                @Nullable @Size(max = 100) String bankName,
                                @NotNull OnlineSalesSetupService.HolderKind holderKind,
                                @NotBlank @Size(max = 200) String holderName) {
    }

    record Decision(@NotNull Long version, boolean verify, @Nullable @Size(max = 2000) String note,
                    @Nullable @Size(max = 200) String phoneConfirmedWith) {
    }

    record RateRequest(@NotNull BigDecimal ratePercent) {
    }

    // --- the company --------------------------------------------------------------

    @GetMapping("/api/v1/company/online-sales")
    OnlineSalesSetupService.Settings settings() {
        return setup.settings();
    }

    @PutMapping("/api/v1/company/online-sales")
    OnlineSalesSetupService.Settings update(@Valid @RequestBody SettingsUpdate r) {
        return setup.updateSettings(r.version(), r.enabled(), r.cutoffMinutes());
    }

    @PostMapping("/api/v1/company/online-sales/payout-account")
    @ResponseStatus(HttpStatus.CREATED)
    OnlineSalesSetupService.PayoutAccount payoutAccount(@Valid @RequestBody PayoutAccountRequest r) {
        return setup.submitPayoutAccount(r.method(), r.accountNumber(), r.bankName(), r.holderKind(), r.holderName());
    }

    // --- TransitHub -----------------------------------------------------------------

    @GetMapping("/api/v1/payout-accounts")
    List<OnlineSalesSetupService.Review> waiting() {
        return setup.waiting();
    }

    @PostMapping("/api/v1/payout-accounts/{id}/decision")
    OnlineSalesSetupService.Review decide(@PathVariable UUID id, @Valid @RequestBody Decision r) {
        return setup.decide(id, r.version(), r.verify(), r.note(), r.phoneConfirmedWith());
    }

    @GetMapping("/api/v1/commission-rates")
    List<OnlineSalesSetupService.CompanyRate> rates() {
        return setup.rates();
    }

    @PutMapping("/api/v1/commission-rates/{companyId}")
    OnlineSalesSetupService.CompanyRate setRate(@PathVariable UUID companyId, @Valid @RequestBody RateRequest r) {
        return setup.setRate(companyId, r.ratePercent());
    }

    @ExceptionHandler(OnlineSalesSetupService.SetupRuleException.class)
    ProblemDetail rule(OnlineSalesSetupService.SetupRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not allowed", e.getMessage(), SETUP_RULE);
    }
}
