-- Transactional outbox: one row per domain event, written in the same
-- transaction as the booking change it describes.
-- No foreign key to booking: the event must outlive any later change to
-- the row, and aggregate_id is a generic identifier for any aggregate type.
CREATE TABLE outbox_event (
    event_id UUID PRIMARY KEY,
    aggregate_type VARCHAR(255) NOT NULL,
    aggregate_id VARCHAR(255) NOT NULL,
    event_type VARCHAR(255) NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    published_at TIMESTAMP WITH TIME ZONE
);
