-- Durable server-side sync outcomes for the offline activity/history view.
-- Apply through the reviewed migration process after backup and rehearsal.
CREATE TABLE offline_sync_history (
    operation_id uuid PRIMARY KEY,
    farm_id bigint NOT NULL,
    user_id bigint NOT NULL,
    entity_type varchar(64) NOT NULL,
    batch_id bigint NOT NULL,
    occurred_at timestamptz NOT NULL,
    queued_at timestamptz NOT NULL,
    status varchar(16) NOT NULL CHECK (status IN ('PENDING', 'SYNCED', 'FAILED')),
    synced_at timestamptz,
    server_id bigint,
    last_error_message varchar(1000),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_offline_sync_history_synced_at CHECK (status <> 'SYNCED' OR synced_at IS NOT NULL)
);

CREATE INDEX idx_offline_sync_history_scope
    ON offline_sync_history(farm_id, user_id, updated_at DESC);

-- History includes command details and error text, so it remains backend-only.
ALTER TABLE offline_sync_history ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE offline_sync_history FROM PUBLIC;
