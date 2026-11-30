package com.transithub.operations.internal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Unit: bus seat layouts (AC-R2-NET-02). */
class SeatLayoutTest {

    @ParameterizedTest(name = "{0} rows of {1} = {2} seats")
    @CsvSource({
            "15, AB-CD, 60",     // the Kafue Express coach, 2+2
            "12, AB-CDE, 60",    // 2+3 commuter layout
            "10, A-BC, 30",      // 1+2 luxury
            "1, A, 1",
            "30, AB-CD, 120",    // the largest allowed
    })
    void seatsAreRowsTimesSeatsPerRow(int rows, String columns, int seats) {
        assertThat(SeatLayout.seatCount(rows, SeatLayout.normalise(columns))).isEqualTo(seats);
    }

    @Test
    void lowerCaseAndSpacesAreTidied() {
        assertThat(SeatLayout.normalise("  ab-cd ")).isEqualTo("AB-CD");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-AB", "AB-", "A--B", "A B", "12-34", "AB_CD"})
    void malformedRowsAreRefused(String columns) {
        assertThatThrownBy(() -> SeatLayout.normalise(columns)).isInstanceOf(NetworkService.NetworkRuleException.class);
    }

    @Test
    void tooManyRowsOrSeatsAreRefused() {
        assertThatThrownBy(() -> SeatLayout.seatCount(31, "AB")).isInstanceOf(NetworkService.NetworkRuleException.class);
        assertThatThrownBy(() -> SeatLayout.seatCount(0, "AB")).isInstanceOf(NetworkService.NetworkRuleException.class);
        assertThatThrownBy(() -> SeatLayout.seatCount(25, "ABC-DE")).isInstanceOf(NetworkService.NetworkRuleException.class);
    }
}
