CREATE TABLE user_roles (
    user_id UUID NOT NULL,
    role VARCHAR(32) NOT NULL,
    granted_by_user_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT pk_user_roles
        PRIMARY KEY (user_id, role),

    CONSTRAINT fk_user_roles_user
        FOREIGN KEY (user_id)
            REFERENCES users(id)
            ON DELETE CASCADE,

    CONSTRAINT fk_user_roles_granted_by
        FOREIGN KEY (granted_by_user_id)
            REFERENCES users(id)
            ON DELETE SET NULL,

    CONSTRAINT chk_user_roles_role
        CHECK (role IN ('USER', 'ADMIN', 'BUSINESS_ADMIN', 'QUEUE_ADMIN'))
);

CREATE INDEX idx_user_roles_role
    ON user_roles(role);

INSERT INTO user_roles (user_id, role)
SELECT id, 'USER'
FROM users
ON CONFLICT (user_id, role) DO NOTHING;

INSERT INTO user_roles (user_id, role)
SELECT id, 'ADMIN'
FROM users
WHERE role = 'ADMIN'
ON CONFLICT (user_id, role) DO NOTHING;

ALTER TABLE users
    DROP COLUMN role;
