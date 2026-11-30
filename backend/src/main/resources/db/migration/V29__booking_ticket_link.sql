-- Release 3, step 3e: the passenger's ticket link (spec §5.3 AC-R3-TKT-01; BP-03 L).
--
-- When a booking is paid, the passenger gets one SMS with a secure link to their tickets.
-- The link carries its own secret, separate from the booking's access token: it can only
-- show the tickets, never pay, cancel or change anything. Only its SHA-256 hash is kept;
-- the secret itself travels sealed in the outbox and is removed once the SMS is sent.
ALTER TABLE booking ADD COLUMN ticket_link_hash CHAR(64);
CREATE UNIQUE INDEX uq_booking_ticket_link ON booking (ticket_link_hash) WHERE ticket_link_hash IS NOT NULL;
