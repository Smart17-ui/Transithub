package com.transithub.operations.internal;

import java.util.Locale;

/**
 * A bus type's seat layout (AC-R2-NET-02) on its own, so it can be tested without a
 * database: one row is written as letters for seats and '-' for the aisle ("AB-CD" is
 * 2+2); seats are numbered 1..n row by row from the front.
 */
final class SeatLayout {

    static final int MAX_ROWS = 30;
    static final int MAX_SEATS = 120;

    private SeatLayout() {
    }

    /** Upper-case, trimmed; throws if it isn't letters with single aisles between them. */
    static String normalise(String columns) {
        String row = columns.strip().toUpperCase(Locale.ROOT);
        if (!row.matches("^[A-Z](-?[A-Z])*$")) {
            throw new NetworkService.NetworkRuleException(
                    "Describe one row with letters for seats and '-' for the aisle, e.g. AB-CD.");
        }
        return row;
    }

    static int seatsPerRow(String normalisedColumns) {
        return normalisedColumns.replace("-", "").length();
    }

    /** Total seats; throws when outside 1..30 rows or more than 120 seats. */
    static int seatCount(int rows, String normalisedColumns) {
        int total = rows * seatsPerRow(normalisedColumns);
        if (rows < 1 || rows > MAX_ROWS || total > MAX_SEATS) {
            throw new NetworkService.NetworkRuleException("A bus has between 1 and 30 rows and at most 120 seats.");
        }
        return total;
    }
}
