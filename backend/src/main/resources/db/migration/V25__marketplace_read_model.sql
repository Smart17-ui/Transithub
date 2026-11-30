-- Release 3, step 3b: the marketplace's public read model (ADR-0015, R-40; spec §5.2).
--
-- Public search never reads company tables. A publisher copies what passengers may see,
-- and nothing more, into these platform-owned tables: listed companies' sellable trips,
-- the towns they stop at, the fares per stretch, and which seats are taken on which
-- stretch (seat numbers only, no passenger data). It is rebuilt often, so it is slightly
-- behind the truth; booking re-checks seats against the real inventory (3c).
--
-- No row-level security: everything here is public. Only the publisher writes.

CREATE TABLE marketplace_trip (
    trip_id            UUID         PRIMARY KEY,
    company_id         UUID         NOT NULL,
    company_name       VARCHAR(200) NOT NULL,
    route_name         VARCHAR(150) NOT NULL,
    departure_at       TIMESTAMPTZ  NOT NULL,     -- from the first stop
    online_closes_at   TIMESTAMPTZ  NOT NULL,     -- departure minus the company's cut-off
    seat_count         SMALLINT     NOT NULL,
    requires_passenger_id BOOLEAN   NOT NULL,
    published_at       TIMESTAMPTZ  NOT NULL
);
CREATE INDEX ix_marketplace_trip_departure ON marketplace_trip (departure_at);

CREATE TABLE marketplace_trip_stop (
    trip_id             UUID         NOT NULL REFERENCES marketplace_trip (trip_id) ON DELETE CASCADE,
    position            SMALLINT     NOT NULL,
    stop_name           VARCHAR(100) NOT NULL,
    town                VARCHAR(100) NOT NULL,
    minutes_from_start  INTEGER      NOT NULL,
    PRIMARY KEY (trip_id, position)
);
CREATE INDEX ix_marketplace_stop_town ON marketplace_trip_stop (lower(town));

CREATE TABLE marketplace_fare (
    trip_id        UUID     NOT NULL REFERENCES marketplace_trip (trip_id) ON DELETE CASCADE,
    from_position  SMALLINT NOT NULL,
    to_position    SMALLINT NOT NULL,
    adult_ngwee    BIGINT   NOT NULL,
    child_ngwee    BIGINT,
    PRIMARY KEY (trip_id, from_position, to_position)
);

CREATE TABLE marketplace_seat_use (
    trip_id        UUID     NOT NULL REFERENCES marketplace_trip (trip_id) ON DELETE CASCADE,
    seat_number    SMALLINT NOT NULL,
    from_position  SMALLINT NOT NULL,
    to_position    SMALLINT NOT NULL
);
CREATE INDEX ix_marketplace_seat_use_trip ON marketplace_seat_use (trip_id);

-- Derived data, rebuilt by the publisher: it may delete what it rebuilds.
GRANT SELECT, INSERT, UPDATE, DELETE ON marketplace_trip, marketplace_trip_stop, marketplace_fare, marketplace_seat_use
    TO transithub_runtime;
