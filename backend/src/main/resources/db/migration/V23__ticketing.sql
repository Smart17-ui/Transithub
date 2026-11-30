-- Release 2, steps 2d-2g: the ticket office (Release 2 spec §5.3, §5.5-5.8;
-- decisions R2-1..R2-3, R2-5..R2-8, R2-10..R2-12; R-20 segment selling).
--
-- Money is stored in ngwee (1 kwacha = 100 ngwee), never as floating point (A2).
-- Stretches are route positions: a ticket from position 0 to 3 occupies its seat on
-- the three legs 0-1, 1-2 and 2-3, so the same seat can be sold 0-1 and 1-3.

CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Whether passengers on a route must give an NRC or passport number (company decides, R-15).
ALTER TABLE route ADD COLUMN requires_passenger_id BOOLEAN NOT NULL DEFAULT false;

-- Fares (R2-5): per route and ordered pair of positions, adult and child, from a date.
-- Never updated: a new price is a new row with a later valid_from.
CREATE TABLE fare (
    id              UUID PRIMARY KEY,
    company_id      UUID        NOT NULL REFERENCES companies (id),
    route_id        UUID        NOT NULL REFERENCES route (id),
    from_position   SMALLINT    NOT NULL,
    to_position     SMALLINT    NOT NULL,
    passenger_type  VARCHAR(10) NOT NULL,
    amount_ngwee    BIGINT      NOT NULL,
    valid_from      DATE        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    created_by      VARCHAR(100) NOT NULL,
    CONSTRAINT chk_fare_stretch CHECK (from_position >= 0 AND to_position > from_position),
    CONSTRAINT chk_fare_type CHECK (passenger_type IN ('ADULT', 'CHILD')),
    CONSTRAINT chk_fare_amount CHECK (amount_ngwee > 0),
    CONSTRAINT uq_fare UNIQUE (route_id, from_position, to_position, passenger_type, valid_from)
);

-- Refund policy (R2-6): bands like [{"hoursBefore":24,"percent":100},{"hoursBefore":2,"percent":50}].
CREATE TABLE refund_policy (
    company_id  UUID PRIMARY KEY REFERENCES companies (id),
    bands       JSONB       NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    updated_by  VARCHAR(100) NOT NULL,
    version     BIGINT      NOT NULL DEFAULT 0
);

-- Shifts (R2-7, R2-10): one agent at one office; one unfinished shift per agent.
CREATE TABLE sales_shift (
    id                   UUID PRIMARY KEY,
    company_id           UUID         NOT NULL REFERENCES companies (id),
    agent_user_id        UUID         NOT NULL REFERENCES user_account (id),
    office_id            UUID         NOT NULL REFERENCES ticket_office (id),
    status               VARCHAR(10)  NOT NULL DEFAULT 'OPEN',
    opened_at            TIMESTAMPTZ  NOT NULL,
    declared_cash_ngwee  BIGINT,
    declared_at          TIMESTAMPTZ,
    expected_cash_ngwee  BIGINT,
    confirmed_by         UUID REFERENCES user_account (id),
    confirmed_at         TIMESTAMPTZ,
    difference_reason    VARCHAR(2000),
    version              BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_shift_status CHECK (status IN ('OPEN', 'CLOSING', 'CLOSED')),
    CONSTRAINT chk_shift_declared CHECK ((status = 'OPEN') = (declared_at IS NULL)),
    CONSTRAINT chk_shift_confirmed CHECK ((status = 'CLOSED') = (confirmed_at IS NOT NULL)),
    CONSTRAINT chk_shift_not_own CHECK (confirmed_by IS NULL OR confirmed_by <> agent_user_id)
);
CREATE UNIQUE INDEX uq_shift_unfinished_per_agent ON sales_shift (agent_user_id) WHERE status <> 'CLOSED';

CREATE SEQUENCE ticket_reference_seq;
GRANT USAGE, SELECT ON SEQUENCE ticket_reference_seq TO transithub_runtime;

CREATE TABLE ticket (
    id                  UUID PRIMARY KEY,
    company_id          UUID          NOT NULL REFERENCES companies (id),
    reference           VARCHAR(20)   NOT NULL,
    trip_id             UUID          NOT NULL REFERENCES trip (id),
    from_position       SMALLINT      NOT NULL,
    to_position         SMALLINT      NOT NULL,
    seat_number         SMALLINT      NOT NULL,
    passenger_name      VARCHAR(200)  NOT NULL,
    passenger_phone     VARCHAR(20),
    passenger_id_number VARCHAR(50),
    passenger_type      VARCHAR(10)   NOT NULL,
    price_ngwee         BIGINT        NOT NULL,
    payment_method      VARCHAR(20)   NOT NULL,
    payment_reference   VARCHAR(50),
    manual_receipt_number VARCHAR(30),
    shift_id            UUID          REFERENCES sales_shift (id),     -- NULL for a free move (R2-12)
    sold_by             UUID          NOT NULL REFERENCES user_account (id),
    sold_at             TIMESTAMPTZ   NOT NULL,
    status              VARCHAR(12)   NOT NULL DEFAULT 'ISSUED',
    moved_from_ticket_id UUID         REFERENCES ticket (id),
    boarded_at          TIMESTAMPTZ,
    boarded_by          UUID          REFERENCES user_account (id),
    cancelled_at        TIMESTAMPTZ,
    cancelled_by        UUID          REFERENCES user_account (id),
    cancel_reason       VARCHAR(2000),
    version             BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uq_ticket_reference UNIQUE (reference),
    CONSTRAINT chk_ticket_stretch CHECK (from_position >= 0 AND to_position > from_position),
    CONSTRAINT chk_ticket_seat CHECK (seat_number >= 1),
    CONSTRAINT chk_ticket_type CHECK (passenger_type IN ('ADULT', 'CHILD')),
    CONSTRAINT chk_ticket_price CHECK (price_ngwee >= 0),
    CONSTRAINT chk_ticket_payment CHECK (payment_method IN ('CASH', 'MTN_MOMO', 'AIRTEL_MONEY', 'MOVED')),
    CONSTRAINT chk_ticket_payment_reference CHECK ((payment_method IN ('MTN_MOMO', 'AIRTEL_MONEY')) = (payment_reference IS NOT NULL)),
    CONSTRAINT chk_ticket_status CHECK (status IN ('ISSUED', 'BOARDED', 'NO_SHOW', 'CANCELLED', 'MOVED')),
    -- R-20 / AC-R2-SAL-02: a seat is never sold twice for overlapping stretches of a trip.
    CONSTRAINT ex_ticket_seat EXCLUDE USING gist (
        trip_id WITH =, seat_number WITH =, int4range(from_position, to_position) WITH &&
    ) WHERE (status IN ('ISSUED', 'BOARDED'))
);
CREATE UNIQUE INDEX uq_ticket_payment_reference ON ticket (company_id, payment_method, payment_reference)
    WHERE payment_reference IS NOT NULL;
CREATE UNIQUE INDEX uq_ticket_manual_receipt ON ticket (company_id, manual_receipt_number)
    WHERE manual_receipt_number IS NOT NULL;
CREATE INDEX ix_ticket_trip ON ticket (trip_id);
CREATE INDEX ix_ticket_shift ON ticket (shift_id);

-- Refunds (R2-6, R2-12): requested by an agent, approved by a supervisor (not the
-- requester), then paid in cash from a shift or to mobile money with a reference.
CREATE TABLE refund (
    id                 UUID PRIMARY KEY,
    company_id         UUID          NOT NULL REFERENCES companies (id),
    ticket_id          UUID          NOT NULL REFERENCES ticket (id),
    amount_ngwee       BIGINT        NOT NULL,
    basis              VARCHAR(20)   NOT NULL,          -- POLICY or TRIP_CANCELLED (full refund)
    status             VARCHAR(10)   NOT NULL DEFAULT 'REQUESTED',
    requested_by       UUID          NOT NULL REFERENCES user_account (id),
    requested_at       TIMESTAMPTZ   NOT NULL,
    decided_by         UUID          REFERENCES user_account (id),
    decided_at         TIMESTAMPTZ,
    decision_note      VARCHAR(2000),
    paid_method        VARCHAR(20),
    paid_reference     VARCHAR(50),
    paid_shift_id      UUID          REFERENCES sales_shift (id),
    paid_by            UUID          REFERENCES user_account (id),
    paid_at            TIMESTAMPTZ,
    version            BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT chk_refund_amount CHECK (amount_ngwee >= 0),
    CONSTRAINT chk_refund_basis CHECK (basis IN ('POLICY', 'TRIP_CANCELLED')),
    CONSTRAINT chk_refund_status CHECK (status IN ('REQUESTED', 'APPROVED', 'REFUSED', 'PAID')),
    CONSTRAINT chk_refund_not_own CHECK (decided_by IS NULL OR decided_by <> requested_by),
    CONSTRAINT chk_refund_paid CHECK ((status = 'PAID') = (paid_at IS NOT NULL)),
    CONSTRAINT chk_refund_paid_method CHECK (paid_method IS NULL OR paid_method IN ('CASH', 'MTN_MOMO', 'AIRTEL_MONEY')),
    CONSTRAINT chk_refund_cash_from_shift CHECK (paid_method IS DISTINCT FROM 'CASH' OR paid_shift_id IS NOT NULL)
);
CREATE UNIQUE INDEX uq_refund_per_ticket ON refund (ticket_id) WHERE status <> 'REFUSED';

-- Grants (no DELETE; fares are insert-only) and row-level security --------------
GRANT SELECT, INSERT ON fare TO transithub_runtime;
GRANT SELECT, INSERT, UPDATE ON refund_policy, sales_shift, ticket, refund TO transithub_runtime;

DO $$
DECLARE t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['fare', 'refund_policy', 'sales_shift', 'ticket', 'refund'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR SELECT USING (app_is_platform_scope() OR company_id = app_current_company_id())',
                       t || '_read', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR INSERT WITH CHECK (company_id = app_current_company_id())',
                       t || '_insert', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR UPDATE USING (company_id = app_current_company_id()) '
                       'WITH CHECK (company_id = app_current_company_id())', t || '_update', t);
    END LOOP;
END
$$;
