package com.transithub.ticketing.internal;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Unit: kwacha in the API, ngwee in the database, never floating point (A2). */
class KwachaTest {

    @Test
    void wholeAndDecimalKwachaBecomeNgwee() {
        assertThat(Kwacha.toNgwee(new BigDecimal("250"))).isEqualTo(25_000);
        assertThat(Kwacha.toNgwee(new BigDecimal("12.50"))).isEqualTo(1_250);
        assertThat(Kwacha.toNgwee(new BigDecimal("0.01"))).isEqualTo(1);
        assertThat(Kwacha.toNgwee(new BigDecimal("120.000"))).isEqualTo(12_000);
    }

    @Test
    void ngweeComeBackAsKwachaWithTwoDecimals() {
        assertThat(Kwacha.of(25_000)).isEqualByComparingTo("250.00");
        assertThat(Kwacha.of(1)).isEqualByComparingTo("0.01");
        assertThat(Kwacha.of(25_000).scale()).isEqualTo(2);
    }

    @Test
    void fractionsOfANgweeAndNegativeAmountsAreRefused() {
        assertThatThrownBy(() -> Kwacha.toNgwee(new BigDecimal("1.005"))).isInstanceOf(TicketingRuleException.class);
        assertThatThrownBy(() -> Kwacha.toNgwee(new BigDecimal("-5"))).isInstanceOf(TicketingRuleException.class);
    }

    @Test
    void roundTripKeepsTheAmount() {
        for (String amount : new String[] {"0.00", "0.99", "150.00", "999999.99"}) {
            assertThat(Kwacha.of(Kwacha.toNgwee(new BigDecimal(amount)))).isEqualByComparingTo(amount);
        }
    }
}
