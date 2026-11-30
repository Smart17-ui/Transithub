-- Release 3, step 3d: paying for an online booking and issuing its tickets
-- (spec §5.3, AC-R3-PAY-01..03, AC-R3-TKT-01; R3-1, R3-3; BP-03 D, F, I).
--
--   payment          a mobile-money collection request for a booking, and its outcome as the
--                    provider reports it. Pending is never paid (D).
--   ticket.channel   COUNTER or ONLINE on every ticket (BP-03 E, I); online tickets keep
--                    their booking and TransitHub's commission at the time of sale (R3-7, R-41).
--   refund.booking_id  a late payment for a full bus is refunded in full without tickets (R3-3).
--   "TransitHub online": the seller recorded on online tickets (no staff member sold them).
--                    A disabled account: nobody can sign in as it.

INSERT INTO user_account (id, identity_subject, email, display_name, status, created_at, updated_at)
VALUES ('00000000-0000-7000-8000-000000000001', 'transithub:online-sales', NULL, 'TransitHub online', 'DISABLED', now(), now());

CREATE TABLE payment (
    id                  UUID PRIMARY KEY,
    company_id          UUID         NOT NULL REFERENCES companies (id),
    booking_id          UUID         NOT NULL REFERENCES booking (id),
    provider            VARCHAR(30)  NOT NULL,              -- the adapter, e.g. SIMULATED
    network             VARCHAR(20)  NOT NULL,              -- MTN_MOMO, AIRTEL_MONEY or ZAMTEL_MONEY
    payer_phone         VARCHAR(20)  NOT NULL,
    amount_ngwee        BIGINT       NOT NULL,
    provider_reference  VARCHAR(100) NOT NULL,              -- our request at the provider
    transaction_id      VARCHAR(100),                       -- the provider's, once confirmed
    status              VARCHAR(12)  NOT NULL DEFAULT 'REQUESTED',
    requested_at        TIMESTAMPTZ  NOT NULL,
    settled_at          TIMESTAMPTZ,
    failure_reason      VARCHAR(500),
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_payment_network CHECK (network IN ('MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY')),
    CONSTRAINT chk_payment_status CHECK (status IN ('REQUESTED', 'CONFIRMED', 'DECLINED', 'TIMED_OUT')),
    CONSTRAINT chk_payment_amount CHECK (amount_ngwee > 0),
    CONSTRAINT chk_payment_confirmed CHECK ((status = 'CONFIRMED') = (transaction_id IS NOT NULL)),
    CONSTRAINT uq_payment_provider_reference UNIQUE (provider, provider_reference)
);
-- One payment in progress or confirmed per booking: a second confirmed payment is impossible.
CREATE UNIQUE INDEX uq_payment_open_per_booking ON payment (booking_id) WHERE status IN ('REQUESTED', 'CONFIRMED');
CREATE INDEX ix_payment_requested ON payment (requested_at) WHERE status = 'REQUESTED';

ALTER TABLE booking DROP CONSTRAINT chk_booking_status;
ALTER TABLE booking ADD CONSTRAINT chk_booking_status
    CHECK (status IN ('HELD', 'PAYING', 'PAID', 'EXPIRED', 'FAILED', 'RELEASED', 'REFUND_DUE'));
CREATE INDEX ix_booking_paying ON booking (company_id) WHERE status = 'PAYING';

ALTER TABLE ticket ADD COLUMN channel VARCHAR(10) NOT NULL DEFAULT 'COUNTER';
ALTER TABLE ticket ADD COLUMN booking_id UUID REFERENCES booking (id);
ALTER TABLE ticket ADD COLUMN commission_ngwee BIGINT NOT NULL DEFAULT 0;
ALTER TABLE ticket ADD CONSTRAINT chk_ticket_channel CHECK (channel IN ('COUNTER', 'ONLINE'));
ALTER TABLE ticket ADD CONSTRAINT chk_ticket_online
    CHECK ((channel = 'ONLINE') = (booking_id IS NOT NULL) AND (channel = 'ONLINE' OR commission_ngwee = 0));
-- A counter's mobile-money transaction ID is used once; an online payment covers all its booking's tickets.
DROP INDEX uq_ticket_payment_reference;
CREATE UNIQUE INDEX uq_ticket_payment_reference ON ticket (company_id, payment_method, payment_reference)
    WHERE payment_reference IS NOT NULL AND channel = 'COUNTER';
CREATE INDEX ix_ticket_booking ON ticket (booking_id) WHERE booking_id IS NOT NULL;

ALTER TABLE refund ALTER COLUMN ticket_id DROP NOT NULL;
ALTER TABLE refund ADD COLUMN booking_id UUID REFERENCES booking (id);
ALTER TABLE refund ADD CONSTRAINT chk_refund_for CHECK ((ticket_id IS NULL) <> (booking_id IS NULL));
ALTER TABLE refund DROP CONSTRAINT chk_refund_basis;
ALTER TABLE refund ADD CONSTRAINT chk_refund_basis CHECK (basis IN ('POLICY', 'TRIP_CANCELLED', 'LATE_PAYMENT'));
CREATE UNIQUE INDEX uq_refund_per_booking ON refund (booking_id) WHERE booking_id IS NOT NULL AND status <> 'REFUSED';

GRANT SELECT, INSERT, UPDATE ON payment TO transithub_runtime;
ALTER TABLE payment ENABLE ROW LEVEL SECURITY;
CREATE POLICY payment_read ON payment FOR SELECT USING (app_is_platform_scope() OR company_id = app_current_company_id());
CREATE POLICY payment_insert ON payment FOR INSERT WITH CHECK (company_id = app_current_company_id());
CREATE POLICY payment_update ON payment FOR UPDATE USING (company_id = app_current_company_id())
    WITH CHECK (company_id = app_current_company_id());

-- R3-15: Zamtel Money as a third mobile-money network, wherever money is taken or paid back.
ALTER TABLE company_payout_account DROP CONSTRAINT chk_payout_method;
ALTER TABLE company_payout_account ADD CONSTRAINT chk_payout_method CHECK (method IN ('MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY', 'BANK'));
ALTER TABLE ticket DROP CONSTRAINT chk_ticket_payment;
ALTER TABLE ticket ADD CONSTRAINT chk_ticket_payment CHECK (payment_method IN ('CASH', 'MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY', 'MOVED'));
ALTER TABLE ticket DROP CONSTRAINT chk_ticket_payment_reference;
ALTER TABLE ticket ADD CONSTRAINT chk_ticket_payment_reference
    CHECK ((payment_method IN ('MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY')) = (payment_reference IS NOT NULL));
ALTER TABLE refund DROP CONSTRAINT chk_refund_paid_method;
ALTER TABLE refund ADD CONSTRAINT chk_refund_paid_method
    CHECK (paid_method IS NULL OR paid_method IN ('CASH', 'MTN_MOMO', 'AIRTEL_MONEY', 'ZAMTEL_MONEY'));

-- R3-13: a payout account is verified only after a Compliance Officer has phoned the company
-- on the number from its approved application; who confirmed it, and on which number, is kept.
-- (NOT VALID: accounts verified before this rule keep their record as it was.)
ALTER TABLE company_payout_account ADD COLUMN phone_check_with VARCHAR(200);
ALTER TABLE company_payout_account ADD COLUMN phone_check_number VARCHAR(30);
ALTER TABLE company_payout_account ADD CONSTRAINT chk_payout_phone_check
    CHECK (status <> 'VERIFIED' OR (phone_check_with IS NOT NULL AND phone_check_number IS NOT NULL)) NOT VALID;

-- AC-R3-SEC-01: each payment records the verified payout account it was collected for.
ALTER TABLE payment ADD COLUMN payout_account_id UUID NOT NULL REFERENCES company_payout_account (id);

-- R3-14: an online refund is paid back only to the number that paid; the number is kept.
ALTER TABLE refund ADD COLUMN paid_to VARCHAR(20);
