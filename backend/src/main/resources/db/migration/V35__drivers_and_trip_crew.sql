-- Release 4, step 1: drivers and who drives each trip (decisions R4-1..R4-4, 3 December 2026).
--
--   driver            the company's drivers: a record of a person, not a sign-in (an employee
--                     is not a login account). Licence and PSV permit expiry dates decide which
--                     trips a driver may take (R4-4). Never deleted: taken off the list.
--   trip.driver_id    who drives the trip. A trip departs only with a bus and a driver (R4-2).
--   *_alerted_at      when the company was last told about a trip with no bus or driver, or a
--                     driver whose papers run out, so each alert is sent once per step.
--
-- Clashes (one bus or driver on two trips at the same time, R4-3) are checked when a bus or
-- driver is put on a trip, with the bus or driver row locked, so two managers can't both win.

CREATE TABLE driver (
    id                  UUID PRIMARY KEY,
    company_id          UUID         NOT NULL REFERENCES companies (id),
    employee_number     VARCHAR(30)  NOT NULL,
    full_name           VARCHAR(150) NOT NULL,
    phone               VARCHAR(20)  NOT NULL,
    licence_number      VARCHAR(30)  NOT NULL,
    licence_class       VARCHAR(10)  NOT NULL,
    licence_expires_on  DATE         NOT NULL,
    psv_expires_on      DATE         NOT NULL,
    active              BOOLEAN      NOT NULL DEFAULT true,
    papers_alerted_on   DATE,
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL,
    version             BIGINT       NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uq_driver_employee_number ON driver (company_id, upper(employee_number));

ALTER TABLE trip ADD COLUMN driver_id UUID REFERENCES driver (id);
ALTER TABLE trip ADD COLUMN crew_alert_step SMALLINT NOT NULL DEFAULT 0;   -- 0 none, 1 = 12 hours, 2 = 2 hours
CREATE INDEX ix_trip_driver ON trip (driver_id, departure_at) WHERE driver_id IS NOT NULL;
CREATE INDEX ix_trip_bus ON trip (bus_id, departure_at) WHERE bus_id IS NOT NULL;

GRANT SELECT, INSERT, UPDATE ON driver TO transithub_runtime;
ALTER TABLE driver ENABLE ROW LEVEL SECURITY;
CREATE POLICY driver_read ON driver FOR SELECT USING (app_is_platform_scope() OR company_id = app_current_company_id());
CREATE POLICY driver_insert ON driver FOR INSERT WITH CHECK (company_id = app_current_company_id());
CREATE POLICY driver_update ON driver FOR UPDATE USING (company_id = app_current_company_id())
    WITH CHECK (company_id = app_current_company_id());
