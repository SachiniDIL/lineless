ALTER TABLE outbox_events
    ADD COLUMN claim_token UUID,
    ADD COLUMN claim_expires_at TIMESTAMPTZ,
    ADD CONSTRAINT chk_outbox_events_claim_pair
        CHECK ((claim_token IS NULL) = (claim_expires_at IS NULL));

CREATE INDEX idx_outbox_events_claimable
    ON outbox_events(claim_expires_at, created_at)
    WHERE published_at IS NULL;

CREATE INDEX idx_outbox_events_unpublished_aggregate_order
    ON outbox_events(aggregate_type, aggregate_id, created_at, id)
    WHERE published_at IS NULL;
