-- Release 4, step 3: a photo of each crew member (decision of 4 December 2026).
--
--   crew_photo   one photo per driver or conductor, so staff and passengers' contacts can tell
--                who is who. person_id is a driver.id or, for a conductor, a user_account.id.
--                The image itself is in the encrypted file store (R-17), like evidence; only
--                its key is here. A new photo replaces the old one.

CREATE TABLE crew_photo (
    company_id   UUID        NOT NULL REFERENCES companies (id),
    person_id    UUID        NOT NULL,
    storage_key  VARCHAR(64) NOT NULL,
    media_type   VARCHAR(30) NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (company_id, person_id)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON crew_photo TO transithub_runtime;
ALTER TABLE crew_photo ENABLE ROW LEVEL SECURITY;
CREATE POLICY crew_photo_read ON crew_photo FOR SELECT USING (company_id = app_current_company_id());
CREATE POLICY crew_photo_insert ON crew_photo FOR INSERT WITH CHECK (company_id = app_current_company_id());
CREATE POLICY crew_photo_update ON crew_photo FOR UPDATE USING (company_id = app_current_company_id())
    WITH CHECK (company_id = app_current_company_id());
CREATE POLICY crew_photo_delete ON crew_photo FOR DELETE USING (company_id = app_current_company_id());
