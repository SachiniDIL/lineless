ALTER TABLE businesses
    RENAME COLUMN owner_user_id TO created_by_user_id;

ALTER TABLE queues
    ADD CONSTRAINT uq_queues_id_business_id UNIQUE (id, business_id);

CREATE TABLE business_admin_assignments (
    id UUID PRIMARY KEY,
    business_id UUID NOT NULL,
    admin_user_id UUID NOT NULL,
    created_by_user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_by_user_id UUID,
    revoked_at TIMESTAMPTZ,

    CONSTRAINT fk_business_admin_assignments_business
        FOREIGN KEY (business_id) REFERENCES businesses(id),
    CONSTRAINT uq_business_admin_assignments_id_business
        UNIQUE (id, business_id),
    CONSTRAINT chk_business_admin_assignments_revocation_pair
        CHECK ((revoked_by_user_id IS NULL) = (revoked_at IS NULL)),
    CONSTRAINT chk_business_admin_assignments_revoked_after_created
        CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE UNIQUE INDEX uq_business_admin_assignments_active_user
    ON business_admin_assignments(admin_user_id)
    WHERE revoked_at IS NULL;

CREATE INDEX idx_business_admin_assignments_business_active
    ON business_admin_assignments(business_id)
    WHERE revoked_at IS NULL;

CREATE TABLE queue_admin_business_assignments (
    id UUID PRIMARY KEY,
    business_id UUID NOT NULL,
    admin_user_id UUID NOT NULL,
    created_by_user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_by_user_id UUID,
    revoked_at TIMESTAMPTZ,

    CONSTRAINT fk_queue_admin_business_assignments_business
        FOREIGN KEY (business_id) REFERENCES businesses(id),
    CONSTRAINT uq_queue_admin_business_assignments_id_business
        UNIQUE (id, business_id),
    CONSTRAINT chk_queue_admin_business_assignments_revocation_pair
        CHECK ((revoked_by_user_id IS NULL) = (revoked_at IS NULL)),
    CONSTRAINT chk_queue_admin_business_assignments_revoked_after_created
        CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE UNIQUE INDEX uq_queue_admin_business_assignments_active_user
    ON queue_admin_business_assignments(admin_user_id)
    WHERE revoked_at IS NULL;

CREATE INDEX idx_queue_admin_business_assignments_business_active
    ON queue_admin_business_assignments(business_id)
    WHERE revoked_at IS NULL;

CREATE TABLE queue_admin_assignments (
    id UUID PRIMARY KEY,
    queue_admin_business_assignment_id UUID NOT NULL,
    business_id UUID NOT NULL,
    queue_id UUID NOT NULL,
    created_by_user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_by_user_id UUID,
    revoked_at TIMESTAMPTZ,

    CONSTRAINT fk_queue_admin_assignments_business
        FOREIGN KEY (business_id) REFERENCES businesses(id),
    CONSTRAINT fk_queue_admin_assignments_parent_business
        FOREIGN KEY (queue_admin_business_assignment_id, business_id)
        REFERENCES queue_admin_business_assignments(id, business_id),
    CONSTRAINT fk_queue_admin_assignments_queue_business
        FOREIGN KEY (queue_id, business_id) REFERENCES queues(id, business_id),
    CONSTRAINT chk_queue_admin_assignments_revocation_pair
        CHECK ((revoked_by_user_id IS NULL) = (revoked_at IS NULL)),
    CONSTRAINT chk_queue_admin_assignments_revoked_after_created
        CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE UNIQUE INDEX uq_queue_admin_assignments_active_parent_queue
    ON queue_admin_assignments(queue_admin_business_assignment_id, queue_id)
    WHERE revoked_at IS NULL;

CREATE INDEX idx_queue_admin_assignments_business_active
    ON queue_admin_assignments(business_id)
    WHERE revoked_at IS NULL;

CREATE INDEX idx_queue_admin_assignments_queue_active
    ON queue_admin_assignments(queue_id)
    WHERE revoked_at IS NULL;

CREATE OR REPLACE FUNCTION enforce_admin_same_business_assignment()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
DECLARE
    v_user_id UUID;
BEGIN
    -- Both parent assignment tables use this user-scoped transaction lock.
    -- Lock both active identities for user-changing updates in a stable order.
    FOR v_user_id IN
        SELECT user_id
        FROM (
            VALUES
                (CASE
                    WHEN TG_OP = 'UPDATE' AND OLD.revoked_at IS NULL
                    THEN OLD.admin_user_id
                 END),
                (CASE WHEN NEW.revoked_at IS NULL THEN NEW.admin_user_id END)
        ) AS assignment_users(user_id)
        WHERE user_id IS NOT NULL
        GROUP BY user_id
        ORDER BY user_id
    LOOP
        PERFORM pg_advisory_xact_lock(
            hashtextextended(v_user_id::TEXT, 73190421)
        );
    END LOOP;

    IF NEW.revoked_at IS NULL THEN
        IF TG_TABLE_NAME = 'business_admin_assignments' THEN
            IF EXISTS (
                SELECT 1
                FROM queue_admin_business_assignments assignment
                WHERE assignment.admin_user_id = NEW.admin_user_id
                  AND assignment.revoked_at IS NULL
                  AND assignment.business_id <> NEW.business_id
            ) THEN
                RAISE EXCEPTION
                    'An administrator cannot have active assignments in different businesses'
                    USING ERRCODE = '23514';
            END IF;
        ELSE
            IF EXISTS (
                SELECT 1
                FROM business_admin_assignments assignment
                WHERE assignment.admin_user_id = NEW.admin_user_id
                  AND assignment.revoked_at IS NULL
                  AND assignment.business_id <> NEW.business_id
            ) THEN
                RAISE EXCEPTION
                    'An administrator cannot have active assignments in different businesses'
                    USING ERRCODE = '23514';
            END IF;
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_business_admin_assignments_same_business
    BEFORE INSERT OR UPDATE ON business_admin_assignments
    FOR EACH ROW
    EXECUTE FUNCTION enforce_admin_same_business_assignment();

CREATE TRIGGER trg_queue_admin_business_assignments_same_business
    BEFORE INSERT OR UPDATE ON queue_admin_business_assignments
    FOR EACH ROW
    EXECUTE FUNCTION enforce_admin_same_business_assignment();

CREATE OR REPLACE FUNCTION prevent_assignment_reactivation()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_TABLE_NAME IN (
        'business_admin_assignments',
        'queue_admin_business_assignments'
    ) THEN
        IF NEW.id IS DISTINCT FROM OLD.id
           OR NEW.business_id IS DISTINCT FROM OLD.business_id
           OR NEW.admin_user_id IS DISTINCT FROM OLD.admin_user_id
           OR NEW.created_by_user_id IS DISTINCT FROM OLD.created_by_user_id
           OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
            RAISE EXCEPTION 'Assignment identity and scope fields are immutable'
                USING ERRCODE = '23514';
        END IF;
    ELSE
        IF NEW.id IS DISTINCT FROM OLD.id
           OR NEW.queue_admin_business_assignment_id
                IS DISTINCT FROM OLD.queue_admin_business_assignment_id
           OR NEW.business_id IS DISTINCT FROM OLD.business_id
           OR NEW.queue_id IS DISTINCT FROM OLD.queue_id
           OR NEW.created_by_user_id IS DISTINCT FROM OLD.created_by_user_id
           OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
            RAISE EXCEPTION 'Assignment identity and scope fields are immutable'
                USING ERRCODE = '23514';
        END IF;
    END IF;

    IF OLD.revoked_at IS NOT NULL AND NEW.revoked_at IS NULL THEN
        RAISE EXCEPTION 'Revoked assignments cannot be reactivated; create a new assignment'
            USING ERRCODE = '23514';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_business_admin_assignments_no_reactivation
    BEFORE UPDATE ON business_admin_assignments
    FOR EACH ROW
    EXECUTE FUNCTION prevent_assignment_reactivation();

CREATE TRIGGER trg_queue_admin_business_assignments_no_reactivation
    BEFORE UPDATE ON queue_admin_business_assignments
    FOR EACH ROW
    EXECUTE FUNCTION prevent_assignment_reactivation();

CREATE TRIGGER trg_queue_admin_assignments_no_reactivation
    BEFORE UPDATE ON queue_admin_assignments
    FOR EACH ROW
    EXECUTE FUNCTION prevent_assignment_reactivation();
