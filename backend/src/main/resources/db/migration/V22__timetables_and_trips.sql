-- Release 2, step 2c: timetables and trips (Release 2 spec §5.4, decision R2-4).
--
-- A timetable entry (route, departure time, days of the week, bus type, validity)
-- creates trips 30 days ahead; a daily job keeps the horizon. A trip is one departure
-- on one day. Extra trips can be added by hand; trips are cancelled, never deleted.

CREATE TABLE timetable (
    id              UUID PRIMARY KEY,
    company_id      UUID        NOT NULL REFERENCES companies (id),
    route_id        UUID        NOT NULL REFERENCES route (id),
    departure_time  TIME        NOT NULL,
    days_of_week    VARCHAR(27) NOT NULL,      -- e.g. 'MON,WED,FRI'
    bus_type_id     UUID        NOT NULL REFERENCES bus_type (id),
    valid_from      DATE        NOT NULL,
    valid_until     DATE,
    active          BOOLEAN     NOT NULL DEFAULT true,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT chk_timetable_days CHECK (days_of_week ~ '^(MON|TUE|WED|THU|FRI|SAT|SUN)(,(MON|TUE|WED|THU|FRI|SAT|SUN))*$'),
    CONSTRAINT chk_timetable_validity CHECK (valid_until IS NULL OR valid_until >= valid_from)
);

CREATE TABLE trip (
    id             UUID PRIMARY KEY,
    company_id     UUID         NOT NULL REFERENCES companies (id),
    route_id       UUID         NOT NULL REFERENCES route (id),
    timetable_id   UUID         REFERENCES timetable (id),      -- NULL = extra trip
    service_date   DATE         NOT NULL,                       -- the day it departs (Zambia time)
    departure_at   TIMESTAMPTZ  NOT NULL,
    bus_type_id    UUID         NOT NULL REFERENCES bus_type (id),
    bus_id         UUID         REFERENCES bus (id),
    status         VARCHAR(20)  NOT NULL DEFAULT 'SCHEDULED',
    cancel_reason  VARCHAR(2000),
    cancelled_at   TIMESTAMPTZ,
    departed_at    TIMESTAMPTZ,
    created_at     TIMESTAMPTZ  NOT NULL,
    updated_at     TIMESTAMPTZ  NOT NULL,
    version        BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_trip_status CHECK (status IN ('SCHEDULED', 'DEPARTED', 'COMPLETED', 'CANCELLED')),
    CONSTRAINT chk_trip_cancelled CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL))
);

-- Generating twice never creates a trip twice (AC-R2-TRP-01).
CREATE UNIQUE INDEX uq_trip_per_timetable_day ON trip (timetable_id, service_date) WHERE timetable_id IS NOT NULL;
CREATE INDEX ix_trip_company_departure ON trip (company_id, departure_at);

DO $$
DECLARE t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['timetable', 'trip'] LOOP
        EXECUTE format('GRANT SELECT, INSERT, UPDATE ON %I TO transithub_runtime', t);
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
