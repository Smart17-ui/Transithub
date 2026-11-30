package com.transithub.marketplace.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.transithub.shared.web.ProblemCodes;
import com.transithub.shared.web.SlidingWindowRateLimiter;

import jakarta.servlet.http.HttpServletRequest;

/** The public marketplace: no sign-in (spec §5.2). Rate-limited per network address (AC-R3-HLD-02). */
@RestController
class MarketplaceController {

    static final String SEARCH_RULE = "search-rule";
    static final String TOO_MANY_REQUESTS = "too-many-requests";
    private static final ZoneId ZAMBIA = ZoneId.of("Africa/Lusaka");

    private final MarketplaceSearch search;
    private final SlidingWindowRateLimiter limiter;
    private final Clock clock;

    MarketplaceController(MarketplaceSearch search, Clock clock,
                          @Value("${transithub.marketplace.searches-per-minute:60}") int perMinute) {
        this.search = search;
        this.clock = clock;
        this.limiter = new SlidingWindowRateLimiter(clock, perMinute, Duration.ofMinutes(1));
    }

    static class SearchRuleException extends RuntimeException {
        SearchRuleException(String message) {
            super(message);
        }
    }

    static class TooManyRequestsException extends RuntimeException {
    }

    @GetMapping("/api/v1/public/towns")
    List<String> towns(HttpServletRequest http) {
        limit(http);
        return search.towns();
    }

    @GetMapping("/api/v1/public/trips")
    List<MarketplaceSearch.Offer> trips(@RequestParam String from, @RequestParam String to,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                        HttpServletRequest http) {
        limit(http);
        if (from.isBlank() || to.isBlank() || from.length() > 100 || to.length() > 100) {
            throw new SearchRuleException("Choose where you are travelling from and to.");
        }
        if (from.strip().equalsIgnoreCase(to.strip())) {
            throw new SearchRuleException("Choose two different towns.");
        }
        LocalDate today = LocalDate.now(clock.withZone(ZAMBIA));
        if (date.isBefore(today) || date.isAfter(today.plusDays(MarketplacePublisher.HORIZON_DAYS))) {
            throw new SearchRuleException("Choose a date from today up to a month ahead.");
        }
        return search.search(from, to, date);
    }

    private void limit(HttpServletRequest http) {
        if (!limiter.tryAcquire(http.getRemoteAddr())) {
            throw new TooManyRequestsException();
        }
    }

    @ExceptionHandler(SearchRuleException.class)
    ProblemDetail rule(SearchRuleException e) {
        return ProblemCodes.problem(HttpStatus.UNPROCESSABLE_CONTENT, "Check your search", e.getMessage(), SEARCH_RULE);
    }

    @ExceptionHandler(TooManyRequestsException.class)
    ProblemDetail tooMany() {
        return ProblemCodes.problem(HttpStatus.TOO_MANY_REQUESTS, "Too many searches",
                "You have searched many times in a short while. Please wait a minute and try again.", TOO_MANY_REQUESTS);
    }
}
