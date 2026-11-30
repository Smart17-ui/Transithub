-- Release 3, step 3a: what a company needs before its trips are sold online
-- (Release 3 spec §5.1, AC-R3-SET-01..03; decisions R3-5, R3-8, R3-9; BP-03 K).
--
--   company_payout_account  where online ticket money is paid: an account in the company's
--                           or a director's name, verified by a TransitHub Compliance Officer.
--   company_online_sales    the company's own switch and its online cut-off.
--   company_commission_rate TransitHub's commission on online tickets (set by TransitHub).
--
-- Nothing is deleted. A new payout account replaces the old one (REPLACED), and history stays.

CREATE TABLE company_payout_account (
    id              UUID PRIMARY KEY,
    company_id      UUID         NOT NULL REFERENCES companies (id),
    method          VARCHAR(20)  NOT NULL,
    account_number  VARCHAR(40)  NOT NULL,       -- +260… for mobile money; digits for a bank
    bank_name       VARCHAR(100),
    holder_kind     VARCHAR(10)  NOT NULL,       -- COMPANY or DIRECTOR
    holder_name     VARCHAR(200) NOT NULL,
    status          VARCHAR(12)  NOT NULL DEFAULT 'SUBMITTED',
    submitted_by    UUID         NOT NULL,
    submitted_at    TIMESTAMPTZ  NOT NULL,
    decided_by      UUID,
    decided_at      TIMESTAMPTZ,
    decision_note   VARCHAR(2000),
    replaced_at     TIMESTAMPTZ,
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_payout_method CHECK (method IN ('MTN_MOMO', 'AIRTEL_MONEY', 'BANK')),
    CONSTRAINT chk_payout_bank CHECK ((method = 'BANK') = (bank_name IS NOT NULL)),
    CONSTRAINT chk_payout_holder_kind CHECK (holder_kind IN ('COMPANY', 'DIRECTOR')),
    CONSTRAINT chk_payout_status CHECK (status IN ('SUBMITTED', 'VERIFIED', 'REJECTED', 'REPLACED')),
    CONSTRAINT chk_payout_decided CHECK ((status IN ('VERIFIED', 'REJECTED')) = (decided_at IS NOT NULL)
                                         OR status = 'REPLACED'),
    CONSTRAINT chk_payout_rejection_reason CHECK (status <> 'REJECTED' OR decision_note IS NOT NULL)
);
-- At most one current account (waiting or verified) per company.
CREATE UNIQUE INDEX uq_payout_current ON company_payout_account (company_id) WHERE status IN ('SUBMITTED', 'VERIFIED');
CREATE INDEX ix_payout_waiting ON company_payout_account (submitted_at) WHERE status = 'SUBMITTED';

CREATE TABLE company_online_sales (
    company_id      UUID        PRIMARY KEY REFERENCES companies (id),
    enabled         BOOLEAN     NOT NULL DEFAULT false,
    cutoff_minutes  SMALLINT    NOT NULL DEFAULT 60,
    updated_by      UUID        NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT chk_online_cutoff CHECK (cutoff_minutes BETWEEN 30 AND 180)
);

CREATE TABLE company_commission_rate (
    company_id    UUID         PRIMARY KEY REFERENCES companies (id),
    rate_percent  NUMERIC(5,2) NOT NULL,
    set_by        UUID         NOT NULL,
    set_at        TIMESTAMPTZ  NOT NULL,
    version       BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_commission_rate CHECK (rate_percent >= 0 AND rate_percent <= 30)
);

GRANT SELECT, INSERT, UPDATE ON company_payout_account, company_online_sales, company_commission_rate
    TO transithub_runtime;

-- Row-level security ---------------------------------------------------------------
-- Payout accounts: the company adds and replaces its own; TransitHub reads all and
-- records the verification decision.
ALTER TABLE company_payout_account ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_payout_account_read ON company_payout_account FOR SELECT
    USING (app_is_platform_scope() OR company_id = app_current_company_id());
CREATE POLICY company_payout_account_insert ON company_payout_account FOR INSERT
    WITH CHECK (company_id = app_current_company_id());
CREATE POLICY company_payout_account_update ON company_payout_account FOR UPDATE
    USING (app_is_platform_scope() OR company_id = app_current_company_id())
    WITH CHECK (app_is_platform_scope() OR company_id = app_current_company_id());

-- Online-sales settings: the company's own; TransitHub reads.
ALTER TABLE company_online_sales ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_online_sales_read ON company_online_sales FOR SELECT
    USING (app_is_platform_scope() OR company_id = app_current_company_id());
CREATE POLICY company_online_sales_insert ON company_online_sales FOR INSERT
    WITH CHECK (company_id = app_current_company_id());
CREATE POLICY company_online_sales_update ON company_online_sales FOR UPDATE
    USING (company_id = app_current_company_id()) WITH CHECK (company_id = app_current_company_id());

-- Commission rate: set by TransitHub only; the company reads its own.
ALTER TABLE company_commission_rate ENABLE ROW LEVEL SECURITY;
CREATE POLICY company_commission_rate_read ON company_commission_rate FOR SELECT
    USING (app_is_platform_scope() OR company_id = app_current_company_id());
CREATE POLICY company_commission_rate_insert ON company_commission_rate FOR INSERT
    WITH CHECK (app_is_platform_scope());
CREATE POLICY company_commission_rate_update ON company_commission_rate FOR UPDATE
    USING (app_is_platform_scope()) WITH CHECK (app_is_platform_scope());
