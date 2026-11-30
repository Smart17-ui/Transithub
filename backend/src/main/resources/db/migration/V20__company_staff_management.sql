-- Release 2, step 2a: a Company Administrator manages their own company's staff
-- (Release 2 spec §3 and §5.1, decision R2-9).
--
-- Until now only platform staff could write accounts and role assignments (V6).
-- A company may now grant and revoke roles in ITS OWN company only; the database
-- enforces that, whatever the application asks for (ADR-0003).

CREATE POLICY role_assignment_company_insert ON role_assignment
    FOR INSERT WITH CHECK (company_id IS NOT NULL AND company_id = app_current_company_id());

CREATE POLICY role_assignment_company_update ON role_assignment
    FOR UPDATE USING (company_id = app_current_company_id())
    WITH CHECK (company_id = app_current_company_id());

-- Finding or creating the TransitHub user for a sign-in account. A company cannot see
-- accounts outside its own staff (row-level security), yet must be able to add someone
-- who already has an account (SS-15: reuse, never duplicate). This function runs with
-- the owner's rights and does only that: it returns the id and status for one subject,
-- creating the row when there is none. It never returns anyone's name or email.
CREATE FUNCTION app_ensure_user(p_new_id UUID, p_subject TEXT, p_email TEXT, p_name TEXT)
RETURNS TABLE (user_id UUID, user_status VARCHAR)
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    INSERT INTO user_account (id, identity_subject, email, display_name, status, created_at, updated_at)
    VALUES (p_new_id, p_subject, p_email, p_name, 'ACTIVE', now(), now())
    ON CONFLICT (identity_subject) DO NOTHING;

    RETURN QUERY SELECT u.id, u.status FROM user_account u WHERE u.identity_subject = p_subject;
END
$$;

REVOKE ALL ON FUNCTION app_ensure_user(UUID, TEXT, TEXT, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION app_ensure_user(UUID, TEXT, TEXT, TEXT) TO transithub_runtime;
