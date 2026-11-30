package com.transithub.ticketing.internal;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ProblemCodes;

/** Release 3 §5.5: TransitHub's monthly commission statement, for the company and for TransitHub. */
@RestController
class CommissionStatementController {

    private final CommissionStatementService statements;

    CommissionStatementController(CommissionStatementService statements) {
        this.statements = statements;
    }

    @GetMapping("/api/v1/ticketing/commission-statement")
    CommissionStatementService.Statement own(@RequestParam String month) {
        return statements.forCompany(month(month));
    }

    @GetMapping("/api/v1/commission-statements")
    List<CommissionStatementService.CompanyRow> all(@RequestParam String month) {
        return statements.allCompanies(month(month));
    }

    @GetMapping("/api/v1/commission-statements/{companyId}")
    CommissionStatementService.Statement one(@PathVariable UUID companyId, @RequestParam String month) {
        return statements.forPlatform(companyId, month(month));
    }

    private static YearMonth month(String month) {
        YearMonth parsed = CommissionStatementService.parse(month);
        if (parsed == null) {
            throw new TicketingRuleException("Choose a month, for example 2026-11.");
        }
        return parsed;
    }

    @ExceptionHandler(TicketingRuleException.class)
    ProblemDetail rule(TicketingRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Not possible", e.getMessage(),
                TicketingController.TICKETING_RULE);
    }
}
