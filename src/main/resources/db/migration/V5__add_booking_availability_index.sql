CREATE INDEX idx_booking_property_status_checkin
ON booking (property_id, status, check_in_date);