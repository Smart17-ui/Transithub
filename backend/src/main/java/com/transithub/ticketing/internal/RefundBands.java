package com.transithub.ticketing.internal;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * The refund-policy rule (R2-6) on its own, so it can be tested without a database: a
 * cancellation gets the highest percentage among the bands whose "hours before departure"
 * it meets; after departure, or later than every band, nothing.
 */
final class RefundBands {

    private RefundBands() {
    }

    static int percent(List<FareService.Band> bands, Instant departureAt, Instant cancelledAt) {
        if (cancelledAt.isAfter(departureAt)) {
            return 0;
        }
        long wholeHoursBefore = Duration.between(cancelledAt, departureAt).toHours();
        return bands.stream()
                .filter(band -> wholeHoursBefore >= band.hoursBefore())
                .mapToInt(FareService.Band::percent)
                .max().orElse(0);
    }

    /** Share of a price in ngwee, rounded down to the ngwee (never more than was paid). */
    static long share(long priceNgwee, int percent) {
        return priceNgwee * percent / 100;
    }
}
