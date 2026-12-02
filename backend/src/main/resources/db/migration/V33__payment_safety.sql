-- Release 3 review fixes on the money path. Money that reaches a company's account must always end
-- in a ticket or in a refund that staff can see and pay back (R3-3, R3-14).
--
--   payment.provider_reference  may be empty for a moment: the payment row is saved BEFORE the
--                    prompt is sent, so a prompt never goes out without a record (our reference,
--                    the payment id, is sent with it and is used to find it again).
--   payment.last_checked_at  the background check takes the least recently checked payments first,
--                    so a few stuck payments can't hide newer ones.
--   TIMED_OUT        "we stopped waiting", not "it failed": the passenger may try again, and we keep
--                    asking the provider for two days. A late "paid" still becomes tickets or a refund.
--   UNMATCHED        money arrived but can't buy tickets (a second payment for a booking already
--                    paid, or an amount that doesn't match): refunded in full to the number that paid.
--   refund.payment_id  the payment a refund pays back; at most one live refund per payment.

ALTER TABLE payment ALTER COLUMN provider_reference DROP NOT NULL;
ALTER TABLE payment ADD COLUMN last_checked_at TIMESTAMPTZ;

ALTER TABLE payment DROP CONSTRAINT chk_payment_status;
ALTER TABLE payment ADD CONSTRAINT chk_payment_status
    CHECK (status IN ('REQUESTED', 'CONFIRMED', 'DECLINED', 'TIMED_OUT', 'UNMATCHED'));
ALTER TABLE payment DROP CONSTRAINT chk_payment_confirmed;
ALTER TABLE payment ADD CONSTRAINT chk_payment_confirmed
    CHECK ((status IN ('CONFIRMED', 'UNMATCHED')) = (transaction_id IS NOT NULL));

-- One prompt waiting at a time, and one payment that bought the tickets. A payment we stopped
-- waiting for may still be confirmed later while a newer one waits, so the two are separate rules.
DROP INDEX uq_payment_open_per_booking;
CREATE UNIQUE INDEX uq_payment_requested_per_booking ON payment (booking_id) WHERE status = 'REQUESTED';
CREATE UNIQUE INDEX uq_payment_confirmed_per_booking ON payment (booking_id) WHERE status = 'CONFIRMED';
DROP INDEX ix_payment_requested;
CREATE INDEX ix_payment_watch ON payment (last_checked_at NULLS FIRST, requested_at)
    WHERE status IN ('REQUESTED', 'TIMED_OUT');

ALTER TABLE refund ADD COLUMN payment_id UUID REFERENCES payment (id);
UPDATE refund r SET payment_id = p.id
  FROM payment p
 WHERE r.basis = 'LATE_PAYMENT' AND p.booking_id = r.booking_id AND p.status = 'CONFIRMED';
DROP INDEX uq_refund_per_booking;
CREATE UNIQUE INDEX uq_refund_per_payment ON refund (payment_id) WHERE payment_id IS NOT NULL AND status <> 'REFUSED';
ALTER TABLE refund DROP CONSTRAINT chk_refund_basis;
ALTER TABLE refund ADD CONSTRAINT chk_refund_basis
    CHECK (basis IN ('POLICY', 'TRIP_CANCELLED', 'LATE_PAYMENT', 'UNMATCHED_PAYMENT'));

-- R3-13: only TransitHub (platform scope) verifies or rejects a payout account. The company may
-- add an account (always SUBMITTED, undecided) and may only retire its own (REPLACED).
DROP POLICY company_payout_account_insert ON company_payout_account;
CREATE POLICY company_payout_account_insert ON company_payout_account FOR INSERT
    WITH CHECK (company_id = app_current_company_id() AND status = 'SUBMITTED' AND decided_by IS NULL
                AND decided_at IS NULL AND phone_check_with IS NULL AND phone_check_number IS NULL);
DROP POLICY company_payout_account_update ON company_payout_account;
CREATE POLICY company_payout_account_update ON company_payout_account FOR UPDATE
    USING (app_is_platform_scope() OR company_id = app_current_company_id())
    WITH CHECK (app_is_platform_scope() OR (company_id = app_current_company_id() AND status = 'REPLACED'));
