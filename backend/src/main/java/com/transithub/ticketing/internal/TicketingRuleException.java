package com.transithub.ticketing.internal;

/** A ticket-office rule was broken; the message tells the agent what to do (HTTP 422). */
class TicketingRuleException extends RuntimeException {

    TicketingRuleException(String message) {
        super(message);
    }
}
