-- 1. Add the stay date columns.
ALTER TABLE booking
    ADD COLUMN check_in_date DATE,
    ADD COLUMN check_out_date DATE;

-- 2. Backfill existing bookings so the columns can be made required.
-- Existing rows have no real dates, so anchor them on the migration date
-- and keep their stored number of nights.
UPDATE booking
SET check_in_date = CURRENT_DATE,
    check_out_date = CURRENT_DATE + number_of_nights
WHERE check_in_date IS NULL;

-- 3. Require both dates.
ALTER TABLE booking
    ALTER COLUMN check_in_date SET NOT NULL,
    ALTER COLUMN check_out_date SET NOT NULL;

-- 4. Check-out must be after check-in.
ALTER TABLE booking
    ADD CONSTRAINT booking_stay_dates_check
    CHECK (check_out_date > check_in_date);
