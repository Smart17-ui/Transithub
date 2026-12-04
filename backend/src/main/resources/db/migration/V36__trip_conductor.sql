-- Release 4, step 2: the conductor on each trip (decision of 4 December 2026).
--
--   trip.conductor_id   the staff member (a sign-in with the Conductor role in this company) who
--                       works the trip. Optional: a trip may leave without one. Like a driver, a
--                       conductor can't be on two trips on the road at the same time (R4-3).
--
-- Together with trip.driver_id this is the trip's crew.

ALTER TABLE trip ADD COLUMN conductor_id UUID REFERENCES user_account (id);
CREATE INDEX ix_trip_conductor ON trip (conductor_id, departure_at) WHERE conductor_id IS NOT NULL;
