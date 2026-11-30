-- Workspace decisions WS-1..3 (30 November 2026): a personal notifications inbox, a profile
-- and personal settings.
--
--   user_account.phone       the person's own phone (they change it themselves; WS-2)
--   user_setting             notification kinds hidden from the list, email alerts, and "read
--                            everything up to" for mark-all-as-read (WS-1, WS-3)
--   notification_receipt     one person's read / deleted marks on one notification. Deleting
--                            hides it from that person's list only: the audit event itself is
--                            permanent and append-only (ADR-0008).
--
-- These rows belong to a person, not a company. They are read and written only through the
-- signed-in person's own requests (platform scope, keyed by their user id). Settings may be
-- read in any scope, so a company's services can see who asked for email alerts.

ALTER TABLE user_account ADD COLUMN phone VARCHAR(20);

CREATE TABLE user_setting (
    user_id            UUID         PRIMARY KEY REFERENCES user_account (id),
    hidden_categories  VARCHAR(200) NOT NULL DEFAULT '',
    email_alerts       BOOLEAN      NOT NULL DEFAULT false,
    read_all_before    TIMESTAMPTZ,
    updated_at         TIMESTAMPTZ  NOT NULL
);

CREATE TABLE notification_receipt (
    user_id         UUID        NOT NULL REFERENCES user_account (id),
    audit_event_id  UUID        NOT NULL REFERENCES audit_event (id),
    read_at         TIMESTAMPTZ,
    dismissed_at    TIMESTAMPTZ,
    PRIMARY KEY (user_id, audit_event_id)
);

GRANT SELECT, INSERT, UPDATE ON user_setting, notification_receipt TO transithub_runtime;

ALTER TABLE user_setting ENABLE ROW LEVEL SECURITY;
CREATE POLICY user_setting_read ON user_setting FOR SELECT USING (true);
CREATE POLICY user_setting_insert ON user_setting FOR INSERT WITH CHECK (app_is_platform_scope());
CREATE POLICY user_setting_update ON user_setting FOR UPDATE USING (app_is_platform_scope()) WITH CHECK (app_is_platform_scope());

ALTER TABLE notification_receipt ENABLE ROW LEVEL SECURITY;
CREATE POLICY notification_receipt_read ON notification_receipt FOR SELECT USING (app_is_platform_scope());
CREATE POLICY notification_receipt_insert ON notification_receipt FOR INSERT WITH CHECK (app_is_platform_scope());
CREATE POLICY notification_receipt_update ON notification_receipt FOR UPDATE USING (app_is_platform_scope()) WITH CHECK (app_is_platform_scope());
