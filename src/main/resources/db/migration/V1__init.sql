-- Initial schema for RBAC RAG, HITL approval workflow, and audit logging
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE users (
    id            BIGSERIAL PRIMARY KEY,
    username      VARCHAR(100) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    dept_code     VARCHAR(50)  NOT NULL,
    role_level    INT          NOT NULL,
    role_name     VARCHAR(50)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE documents (
    id             BIGSERIAL PRIMARY KEY,
    title          VARCHAR(255) NOT NULL,
    source_path    VARCHAR(500) NOT NULL,
    allowed_dept   VARCHAR(50)  NOT NULL,
    min_role_level INT          NOT NULL DEFAULT 10,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE document_chunks (
    id             BIGSERIAL PRIMARY KEY,
    document_id    BIGINT       NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    chunk_index    INT          NOT NULL,
    page_number    INT          NOT NULL DEFAULT 1,
    content        TEXT         NOT NULL,
    allowed_dept   VARCHAR(50)  NOT NULL,
    min_role_level INT          NOT NULL DEFAULT 10,
    embedding      vector(1024) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_document_chunks_doc_idx UNIQUE (document_id, chunk_index)
);

CREATE INDEX idx_document_chunks_rbac
    ON document_chunks (allowed_dept, min_role_level);

CREATE INDEX idx_document_chunks_embedding_hnsw
    ON document_chunks USING hnsw (embedding vector_cosine_ops);

CREATE TABLE approval_requests (
    id             BIGSERIAL PRIMARY KEY,
    requester_id   BIGINT       NOT NULL REFERENCES users(id),
    action_type    VARCHAR(100) NOT NULL,
    payload        JSONB        NOT NULL,
    status         VARCHAR(30)  NOT NULL DEFAULT 'PENDING',
    reviewer_id    BIGINT       REFERENCES users(id),
    review_comment TEXT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    reviewed_at    TIMESTAMPTZ,
    CONSTRAINT chk_approval_requests_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'))
);

CREATE INDEX idx_approval_requests_status_requester
    ON approval_requests (status, requester_id);

CREATE TABLE audit_logs (
    id                   BIGSERIAL PRIMARY KEY,
    user_id              BIGINT       REFERENCES users(id),
    username             VARCHAR(100) NOT NULL,
    dept_code            VARCHAR(50)  NOT NULL,
    role_level           INT          NOT NULL,
    query_text           TEXT         NOT NULL,
    referenced_chunk_ids BIGINT[]     NOT NULL DEFAULT '{}',
    response_text        TEXT,
    model_provider       VARCHAR(50)  NOT NULL,
    model_name           VARCHAR(100) NOT NULL,
    latency_ms           BIGINT,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_logs_created_at
    ON audit_logs (created_at DESC);
