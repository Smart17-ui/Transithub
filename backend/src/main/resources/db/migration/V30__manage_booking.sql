-- Release 3, step 3f: the passenger manages their own booking (spec §5.4, AC-R3-MNG-01..03;
-- R3-6, R3-12; BP-03 G, H, J).
--
-- booking_access_code  a one-time SMS code to the booking's phone (6 digits, 10 minutes, at most
--                      5 tries), and, once the code is right, a short-lived manage session.
--                      Only hashes are kept: the code travels sealed in the outbox.
-- ticket_name_change   every name change on a ticket, before and after (R3-12: kept in the history).

CREATE TABLE booking_access_code (
    id                  UUID PRIMARY KEY,
    company_id          UUID        NOT NULL REFERENCES companies (id),
    booking_id          UUID        NOT NULL REFERENCES booking (id),
    code_hash           CHAR(64)    NOT NULL,
    expires_at          TIMESTAMPTZ NOT NULL,
    attempts            SMALLINT    NOT NULL DEFAULT 0,
    used_at             TIMESTAMPTZ,
    session_hash        CHAR(64),
    session_expires_at  TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_access_code_session CHECK ((session_hash IS NULL) = (session_expires_at IS NULL))
);
CREATE INDEX ix_access_code_booking ON booking_access_code (booking_id, created_at);
CREATE UNIQUE INDEX uq_access_code_session ON booking_access_code (session_hash) WHERE session_hash IS NOT NULL;

CREATE TABLE ticket_name_change (
    id               UUID PRIMARY KEY,
    company_id       UUID         NOT NULL REFERENCES companies (id),
    ticket_id        UUID         NOT NULL REFERENCES ticket (id),
    old_name         VARCHAR(200) NOT NULL,
    new_name         VARCHAR(200) NOT NULL,
    old_id_number    VARCHAR(50),
    new_id_number    VARCHAR(50),
    changed_at       TIMESTAMPTZ  NOT NULL
);
CREATE INDEX ix_name_change_ticket ON ticket_name_change (ticket_id);

GRANT SELECT, INSERT, UPDATE ON booking_access_code TO transithub_runtime;
GRANT SELECT, INSERT ON ticket_name_change TO transithub_runtime;
DO $$
DECLARE t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['booking_access_code', 'ticket_name_change'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR SELECT USING (app_is_platform_scope() OR company_id = app_current_company_id())',
                       t || '_read', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR INSERT WITH CHECK (company_id = app_current_company_id())',
                       t || '_insert', t);
    END LOOP;
END
$$;
CREATE POLICY booking_access_code_update ON booking_access_code FOR UPDATE
    USING (company_id = app_current_company_id()) WITH CHECK (company_id = app_current_company_id());
