ALTER TABLE queue_sessions
    DROP CONSTRAINT uq_queue_sessions_queue_date,
    ADD CONSTRAINT uq_queue_sessions_queue_start_at
        UNIQUE (queue_id, scheduled_start_at);
