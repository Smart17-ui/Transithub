package com.transithub.ticketing.internal;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Kwacha in the API, ngwee in the database (A2): never floating point. */
final class Kwacha {

    private Kwacha() {
    }

    static long toNgwee(BigDecimal kwacha) {
        if (kwacha.signum() < 0 || kwacha.stripTrailingZeros().scale() > 2) {
            throw new TicketingRuleException("Amounts are in kwacha with at most two decimals, e.g. 250 or 12.50.");
        }
        return kwacha.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    }

    static BigDecimal of(long ngwee) {
        return BigDecimal.valueOf(ngwee, 2);
    }
}
