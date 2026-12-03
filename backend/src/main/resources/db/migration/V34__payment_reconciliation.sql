-- Payment review fixes (3 December 2026): no payment is ever dropped without a trace.
--
--   NOT_SENT     the provider says it never got the request, and still had no record of it at
--                the end of the two-day watch: no money moved. Final.
--   UNRESOLVED   the provider got the request (or couldn't say) but gave no final answer in two
--                days: money may or may not have reached the company's account. Staff check
--                their statement and settle it with the passenger; those who approve refunds
--                are alerted. TransitHub stops asking.

ALTER TABLE payment DROP CONSTRAINT chk_payment_status;
ALTER TABLE payment ADD CONSTRAINT chk_payment_status
    CHECK (status IN ('REQUESTED', 'CONFIRMED', 'DECLINED', 'TIMED_OUT', 'UNMATCHED', 'NOT_SENT', 'UNRESOLVED'));
