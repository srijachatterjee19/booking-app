-- 1. Require every booking to reference a user and property.
ALTER TABLE booking
    ALTER COLUMN user_id
SET
NOT NULL;

ALTER TABLE booking
    ALTER COLUMN property_id
SET
NOT NULL;

-- 2. Enforce referential integrity.
ALTER TABLE booking
    ADD CONSTRAINT fk_booking_user
    FOREIGN KEY (user_id) REFERENCES users(id);

ALTER TABLE booking
    ADD CONSTRAINT fk_booking_property
    FOREIGN KEY (property_id) REFERENCES properties(id);

-- 3. Remove the duplicated name columns.
ALTER TABLE booking
    DROP COLUMN customer_name
,
DROP COLUMN property_name;