package com.transithub.ticketing.internal;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Unit: the refund policy (R2-6, AC-R2-FAR-03, AC-R2-REF-01). */
class RefundBandsTest {

    private static final Instant DEPARTURE = Instant.parse("2026-12-01T04:00:00Z");   // 06:00 in Lusaka
    /** Kafue Express: 24 h or more: everything back; 2 h or more: half; later: nothing. */
    private static final List<FareService.Band> KAFUE = List.of(new FareService.Band(24, 100), new FareService.Band(2, 50));

    @ParameterizedTest(name = "{0} minutes before departure -> {1}%")
    @CsvSource({
            "4320, 100",   // three days ahead
            "1440, 100",   // exactly 24 h
            "1439, 50",    // one minute short of 24 h
            "120, 50",     // exactly 2 h
            "119, 0",      // just under 2 h
            "0, 0",        // at departure
    })
    void theBestBandTheCancellationMeetsApplies(long minutesBefore, int expectedPercent) {
        Instant cancelledAt = DEPARTURE.minus(minutesBefore, ChronoUnit.MINUTES);
        assertThat(RefundBands.percent(KAFUE, DEPARTURE, cancelledAt)).isEqualTo(expectedPercent);
    }

    @Test
    void afterDepartureNothingComesBack() {
        assertThat(RefundBands.percent(KAFUE, DEPARTURE, DEPARTURE.plusSeconds(1))).isZero();
    }

    @Test
    void noPolicyMeansNoRefund() {
        assertThat(RefundBands.percent(List.of(), DEPARTURE, DEPARTURE.minus(10, ChronoUnit.DAYS))).isZero();
    }

    @Test
    void bandOrderDoesNotMatter() {
        List<FareService.Band> reversed = List.of(new FareService.Band(2, 50), new FareService.Band(24, 100));
        assertThat(RefundBands.percent(reversed, DEPARTURE, DEPARTURE.minus(30, ChronoUnit.HOURS))).isEqualTo(100);
    }

    @Test
    void sharesRoundDownToTheNgweeSoNobodyGetsMoreThanPaid() {
        assertThat(RefundBands.share(25_000, 50)).isEqualTo(12_500);     // K250 at 50 % = K125
        assertThat(RefundBands.share(12_345, 50)).isEqualTo(6_172);      // K123.45 at 50 % = K61.72 (not .725)
        assertThat(RefundBands.share(12_000, 100)).isEqualTo(12_000);
        assertThat(RefundBands.share(12_000, 0)).isZero();
    }
}
