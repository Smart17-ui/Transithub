package com.transithub.ticketing.internal;

import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import com.transithub.shared.web.ConstraintViolationProblemMapper;
import com.transithub.shared.web.ProblemCodes;

/** Database rules of the ticket office, in words an agent understands. */
@Component
class TicketingConstraints implements ConstraintViolationProblemMapper {

    static final String SEAT_TAKEN = "seat-taken";

    @Override
    public Optional<ProblemDetail> map(String constraint) {
        return Optional.ofNullable(switch (constraint) {
            case "ex_ticket_seat" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Seat taken",
                    "Someone has just sold this seat for part of this journey. Choose another seat.", SEAT_TAKEN);
            case "ex_seat_claim" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Seat taken",
                    "Someone has just taken this seat for part of this journey. Choose another seat.", SEAT_TAKEN);
            case "uq_ticket_payment_reference" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Payment already used",
                    "This mobile-money transaction ID is already on another ticket. Check the ID on the passenger's phone.",
                    "payment-reference-used");
            case "uq_ticket_manual_receipt" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Receipt already entered",
                    "This manual receipt number has already been entered.", "manual-receipt-used");
            case "uq_shift_unfinished_per_agent" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Shift already open",
                    "You already have a shift that isn't finished. Close it first.", "shift-already-open");
            case "uq_fare" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Fare already set",
                    "A fare for this journey already starts on that date.", "fare-already-set");
            case "uq_refund_per_ticket" -> ProblemCodes.problem(HttpStatus.CONFLICT, "Refund already requested",
                    "This ticket already has a refund.", "refund-already-requested");
            default -> null;
        });
    }
}
