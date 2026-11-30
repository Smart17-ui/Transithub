-- Release 3, step 3b: row-level security on the marketplace read model (V25).
--
-- Every table has row-level security (TenantIsolationSchemaTest). These tables hold only
-- public data, so anyone may read every row. Only TransitHub's publisher, which runs in
-- platform scope, may write: a company (or a public request) can never change what the
-- marketplace shows.
DO $$
DECLARE t TEXT;
BEGIN
    FOREACH t IN ARRAY ARRAY['marketplace_trip', 'marketplace_trip_stop', 'marketplace_fare', 'marketplace_seat_use'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR SELECT USING (true)', t || '_read', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR INSERT WITH CHECK (app_is_platform_scope())', t || '_insert', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR UPDATE USING (app_is_platform_scope()) WITH CHECK (app_is_platform_scope())',
                       t || '_update', t);
        EXECUTE format('CREATE POLICY %I ON %I FOR DELETE USING (app_is_platform_scope())', t || '_delete', t);
    END LOOP;
END
$$;
