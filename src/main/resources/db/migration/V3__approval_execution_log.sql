-- HITL post-approval execution log for v1.1 (Part 14): physical double-execution guard

CREATE TABLE approval_executions (
    id                  BIGSERIAL PRIMARY KEY,
    approval_request_id BIGINT       NOT NULL REFERENCES approval_requests(id) ON DELETE RESTRICT,
    action_type         VARCHAR(100) NOT NULL,
    executor_name       VARCHAR(100) NOT NULL,
    status              VARCHAR(30)  NOT NULL,
    detail              TEXT,
    executed_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_approval_executions_request_id
        UNIQUE (approval_request_id),
    CONSTRAINT chk_approval_executions_status
        CHECK (status = 'SUCCEEDED')
);

CREATE INDEX idx_approval_executions_executed_at
    ON approval_executions (executed_at DESC);
