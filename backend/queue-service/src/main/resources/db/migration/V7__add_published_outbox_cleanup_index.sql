CREATE INDEX idx_outbox_events_published_cleanup
    ON outbox_events(published_at, id)
    WHERE published_at IS NOT NULL
      AND claim_token IS NULL
      AND claim_expires_at IS NULL;
