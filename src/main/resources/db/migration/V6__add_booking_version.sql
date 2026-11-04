-- Version column for optimistic locking (@Version on Booking).
-- Existing bookings start at version 0.
ALTER TABLE booking
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
