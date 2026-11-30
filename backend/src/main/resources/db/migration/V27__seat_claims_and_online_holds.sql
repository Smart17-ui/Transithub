-- Release 3, step 3c: online seat holds that share one inventory with the counter
-- (BP-03 B and C, R-20; spec §5.2 AC-R3-HLD-01/02; decisions R3-2, R3-4).
--
-- A seat on a stretch of a trip can be claimed once: by a ticket (counter or, from 3d,
-- online) or by an online hold during checkout. The rule lives in ONE table, seat_claim,
-- with one exclusion constraint, so neither channel can take a seat the other has.
--
--   * Tickets claim seats automatically: a trigger keeps seat_claim in step with each
--     ticket's status (ISSUED and BOARDED hold the seat), so ticket code is unchanged.
--   * A hold is a claim that expires (held_until). Before any new claim on a trip, its
--     expired holds are released, so an expired hold never blocks a seat.
--
-- A booking is the passenger's online order: one trip, one stretch, 1-6 seats, one phone.
-- It belongs to the bus company (company_id), like every ticket (R-40).

CREATE TABLE booking (
    id                 UUID PRIMARY KEY,
    company_id         UUID         NOT NULL REFERENCES companies (id),
    reference          VARCHAR(12)  NOT NULL,
    trip_id            UUID         NOT NULL REFERENCES trip (id),
    from_position      SMALLINT     NOT NULL,
    to_position        SMALLINT     NOT NULL,
    contact_phone      VARCHAR(20)  NOT NULL,             -- +260…, for SMS, codes and refunds
    total_ngwee        BIGINT       NOT NULL,
    status             VARCHAR(10)  NOT NULL DEFAULT 'HELD',
    held_until         TIMESTAMPTZ  NOT NULL,
    access_token_hash  CHAR(64)     NOT NULL,             -- the passenger's browser proves it with the token
    created_at         TIMESTAMPTZ  NOT NULL,
    closed_at          TIMESTAMPTZ,                       -- when it stopped being HELD/PAYING
    version            BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uq_booking_reference UNIQUE (reference),
    CONSTRAINT chk_booking_stretch CHECK (from_position >= 0 AND to_position > from_position),
    CONSTRAINT chk_booking_status CHECK (status IN ('HELD', 'PAYING', 'PAID', 'EXPIRED', 'FAILED', 'RELEASED')),
    CONSTRAINT chk_booking_total CHECK (total_ngwee > 0)
);
CREATE INDEX ix_booking_open ON booking (held_until) WHERE status IN ('HELD', 'PAYING');
CREATE INDEX ix_booking_phone_open ON booking (contact_phone) WHERE status IN ('HELD', 'PAYING');

CREATE TABLE booking_passenger (
    id                   UUID PRIMARY KEY,
    booking_id           UUID         NOT NULL REFERENCES booking (id),
    company_id           UUID         NOT NULL REFERENCES companies (id),
    seat_number          SMALLINT     NOT NULL,
    passenger_name       VARCHAR(200) NOT NULL,
    passenger_type       VARCHAR(10)  NOT NULL,
    passenger_id_number  VARCHAR(50),
    price_ngwee          BIGINT       NOT NULL,
    CONSTRAINT uq_booking_seat UNIQUE (booking_id, seat_number),
    CONSTRAINT chk_booking_passenger_type CHECK (passenger_type IN ('ADULT', 'CHILD')),
    CONSTRAINT chk_booking_passenger_price CHECK (price_ngwee > 0)
);
CREATE INDEX ix_booking_passenger_booking ON booking_passenger (booking_id);

CREATE TABLE seat_claim (
    id                    UUID PRIMARY KEY,
    company_id            UUID        NOT NULL REFERENCES companies (id),
    trip_id               UUID        NOT NULL REFERENCES trip (id),
    seat_number           SMALLINT    NOT NULL,
    from_position         SMALLINT    NOT NULL,
    to_position           SMALLINT    NOT NULL,
    ticket_id             UUID        REFERENCES ticket (id),
    booking_passenger_id  UUID        REFERENCES booking_passenger (id),
    expires_at            TIMESTAMPTZ,                    -- holds only
    active                BOOLEAN     NOT NULL DEFAULT true,
    CONSTRAINT chk_seat_claim_owner CHECK ((ticket_id IS NULL) <> (booking_passenger_id IS NULL)),
    CONSTRAINT chk_seat_claim_expiry CHECK ((booking_passenger_id IS NOT NULL) = (expires_at IS NOT NULL)),
    CONSTRAINT ex_seat_claim EXCLUDE USING gist (
        trip_id WITH =, seat_number WITH =, int4range(from_position, to_position) WITH &&
    ) WHERE (active)
);
CREATE UNIQUE INDEX uq_seat_claim_ticket ON seat_claim (ticket_id) WHERE ticket_id IS NOT NULL;
CREATE INDEX ix_seat_claim_trip ON seat_claim (trip_id) WHERE active;

-- Before a seat is claimed on a trip, holds on that trip whose time is up let go.
CREATE FUNCTION seat_claim_release_expired() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    UPDATE seat_claim SET active = false
     WHERE trip_id = NEW.trip_id AND active AND expires_at IS NOT NULL AND expires_at <= clock_timestamp();
    RETURN NEW;
END
$$;
CREATE TRIGGER trg_seat_claim_release_expired BEFORE INSERT ON seat_claim
    FOR EACH ROW EXECUTE FUNCTION seat_claim_release_expired();

-- A ticket holds its seat while ISSUED or BOARDED.
CREATE FUNCTION ticket_seat_claim_sync() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.status IN ('ISSUED', 'BOARDED') THEN
            INSERT INTO seat_claim (id, company_id, trip_id, seat_number, from_position, to_position, ticket_id)
            VALUES (uuidv7(), NEW.company_id, NEW.trip_id, NEW.seat_number, NEW.from_position, NEW.to_position, NEW.id);
        END IF;
    ELSIF NEW.status IS DISTINCT FROM OLD.status THEN
        UPDATE seat_claim SET active = (NEW.status IN ('ISSUED', 'BOARDED')) WHERE ticket_id = NEW.id;
    END IF;
    RETURN NEW;
END
$$;
CREATE TRIGGER trg_ticket_seat_claim AFTER INSERT OR UPDATE OF status ON ticket
    FOR EACH ROW EXECUTE FUNCTION ticket_seat_claim_sync();

-- Existing tickets claim their seats.
INSERT INTO seat_claim (id, company_id, trip_id, seat_number, from_position, to_position, ticket_id, active)
SELECT uuidv7(), company_id, trip_id, seat_number, from_position, to_position, id, status IN ('ISSUED', 'BOARDED')
  FROM ticket;

-- Grants (no DELETE) and row-level security: the company's own; TransitHub reads.
GRANT SELECT, INSERT, UPDATE ON booking, booking_passenger, seat_claim TO transithub_runtime;
DO $$
DECLARE t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['booking', 'booking_passenger', 'seat_claim'] LOOP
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
