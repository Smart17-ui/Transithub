-- Ticket office amendments R2-13 and R2-14 (Release 2 spec §9; product owner, 30 November 2026).
--
-- R2-13: two hours after departure time, a trip the conductor hasn't marked Departed is marked
--        Departed by TransitHub. The trip records that the conductor didn't record it.
-- R2-14: a supervisor may close an absent agent's shift on their behalf, with the cash they
--        counted and a reason. Whoever counted the cash never confirms it (another supervisor or
--        the Company Administrator does).

ALTER TABLE trip ADD COLUMN departure_recorded_by_system BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE trip ADD CONSTRAINT chk_trip_system_departure
    CHECK (NOT departure_recorded_by_system OR status IN ('DEPARTED', 'COMPLETED'));

ALTER TABLE sales_shift ADD COLUMN closed_on_behalf_by UUID REFERENCES user_account (id);
ALTER TABLE sales_shift ADD COLUMN closed_on_behalf_reason VARCHAR(2000);
ALTER TABLE sales_shift ADD CONSTRAINT chk_shift_on_behalf
    CHECK ((closed_on_behalf_by IS NULL) = (closed_on_behalf_reason IS NULL));
ALTER TABLE sales_shift ADD CONSTRAINT chk_shift_counter_not_confirmer
    CHECK (confirmed_by IS NULL OR closed_on_behalf_by IS NULL OR confirmed_by <> closed_on_behalf_by);
