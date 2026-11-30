-- Release 2, step 2b: a company's network and fleet (Release 2 spec §5.2, AC-R2-NET-01..03).
--
-- Stops, routes (an ordered list of stops with minutes from departure), bus types with
-- a seat layout, buses, and ticket offices. Every row belongs to one company: the
-- company sees and changes only its own; TransitHub's platform staff may read (support).
-- Nothing is deleted: things are retired (active = false).

CREATE TABLE stop (
    id          UUID PRIMARY KEY,
    company_id  UUID         NOT NULL REFERENCES companies (id),
    name        VARCHAR(100) NOT NULL,
    town        VARCHAR(100) NOT NULL,
    active      BOOLEAN      NOT NULL DEFAULT true,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_stop_name ON stop (company_id, lower(name));

-- A route's stops are fixed once created, so the positions that tickets refer to never
-- move. To change the stops, retire the route and create a new one.
CREATE TABLE route (
    id          UUID PRIMARY KEY,
    company_id  UUID         NOT NULL REFERENCES companies (id),
    name        VARCHAR(150) NOT NULL,
    active      BOOLEAN      NOT NULL DEFAULT true,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_route_name ON route (company_id, lower(name)) WHERE active;

CREATE TABLE route_stop (
    route_id            UUID     NOT NULL REFERENCES route (id),
    position            SMALLINT NOT NULL,          -- 0 = origin
    company_id          UUID     NOT NULL REFERENCES companies (id),
    stop_id             UUID     NOT NULL REFERENCES stop (id),
    minutes_from_start  INTEGER  NOT NULL,
    PRIMARY KEY (route_id, position),
    CONSTRAINT chk_route_stop_position CHECK (position >= 0),
    CONSTRAINT chk_route_stop_minutes CHECK (minutes_from_start >= 0),
    CONSTRAINT uq_route_stop_once UNIQUE (route_id, stop_id)
);

-- Seats are numbered 1..seat_count, row by row, left to right. seat_columns describes
-- one row: letters are seats, '-' is the aisle (e.g. 'AB-CD' for 2+2).
CREATE TABLE bus_type (
    id            UUID PRIMARY KEY,
    company_id    UUID         NOT NULL REFERENCES companies (id),
    name          VARCHAR(100) NOT NULL,
    seat_rows     SMALLINT     NOT NULL,
    seat_columns  VARCHAR(12)  NOT NULL,
    seat_count    SMALLINT     NOT NULL,
    active        BOOLEAN      NOT NULL DEFAULT true,
    created_at    TIMESTAMPTZ  NOT NULL,
    version       BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_bus_type_rows CHECK (seat_rows BETWEEN 1 AND 30),
    CONSTRAINT chk_bus_type_columns CHECK (seat_columns ~ '^[A-Z](-?[A-Z])*$'),
    CONSTRAINT chk_bus_type_seats CHECK (seat_count BETWEEN 1 AND 120)
);
CREATE UNIQUE INDEX uq_bus_type_name ON bus_type (company_id, lower(name));

CREATE TABLE bus (
    id                   UUID PRIMARY KEY,
    company_id           UUID        NOT NULL REFERENCES companies (id),
    registration_number  VARCHAR(20) NOT NULL,
    bus_type_id          UUID        NOT NULL REFERENCES bus_type (id),
    active               BOOLEAN     NOT NULL DEFAULT true,
    created_at           TIMESTAMPTZ NOT NULL,
    updated_at           TIMESTAMPTZ NOT NULL,
    version              BIGINT      NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_bus_registration ON bus (company_id, upper(registration_number));

CREATE TABLE ticket_office (
    id          UUID PRIMARY KEY,
    company_id  UUID         NOT NULL REFERENCES companies (id),
    name        VARCHAR(100) NOT NULL,
    stop_id     UUID         NOT NULL REFERENCES stop (id),
    active      BOOLEAN      NOT NULL DEFAULT true,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    version     BIGINT       NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_ticket_office_name ON ticket_office (company_id, lower(name));

-- Grants (no DELETE) and row-level security -----------------------------------
DO $$
DECLARE t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['stop', 'route', 'route_stop', 'bus_type', 'bus', 'ticket_office'] LOOP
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
