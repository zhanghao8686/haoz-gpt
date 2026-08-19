CREATE TABLE agent_publication (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    agent_id BIGINT NOT NULL,
    version_no BIGINT NOT NULL,
    draft_workflow_version BIGINT NOT NULL,
    schema_version INTEGER NOT NULL,
    snapshot_json JSONB NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
    published_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_publication PRIMARY KEY (id),
    CONSTRAINT fk_agent_publication_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_publication_version
        CHECK (version_no > 0 AND draft_workflow_version > 0 AND schema_version = 1),
    CONSTRAINT ck_agent_publication_status
        CHECK (status IN ('PUBLISHED', 'SUPERSEDED', 'OFFLINE')),
    CONSTRAINT uk_agent_publication_version UNIQUE (agent_id, version_no)
);

CREATE UNIQUE INDEX uk_agent_publication_current
    ON agent_publication (agent_id)
    WHERE status = 'PUBLISHED';

CREATE INDEX idx_agent_publication_agent_version
    ON agent_publication (agent_id, version_no DESC);

COMMENT ON TABLE agent_publication IS 'Agent 不可变发布版本';
COMMENT ON COLUMN agent_publication.id IS '发布版本主键';
COMMENT ON COLUMN agent_publication.agent_id IS '所属 Agent 主键';
COMMENT ON COLUMN agent_publication.version_no IS 'Agent 内递增发布版本号';
COMMENT ON COLUMN agent_publication.draft_workflow_version IS '发布来源工作流草稿版本';
COMMENT ON COLUMN agent_publication.schema_version IS '工作流 JSON 结构版本';
COMMENT ON COLUMN agent_publication.snapshot_json IS '发布时固化的完整运行快照';
COMMENT ON COLUMN agent_publication.status IS '发布版本状态';
COMMENT ON COLUMN agent_publication.published_at IS '发布时间';
COMMENT ON COLUMN agent_publication.updated_at IS '状态更新时间';

CREATE TABLE agent_api_token (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    agent_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    token_digest CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT pk_agent_api_token PRIMARY KEY (id),
    CONSTRAINT fk_agent_api_token_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_api_token_status CHECK (status IN ('ACTIVE', 'REVOKED')),
    CONSTRAINT ck_agent_api_token_revocation CHECK (
        (status = 'ACTIVE' AND revoked_at IS NULL)
        OR (status = 'REVOKED' AND revoked_at IS NOT NULL)
    ),
    CONSTRAINT uk_agent_api_token_digest UNIQUE (token_digest)
);

CREATE INDEX idx_agent_api_token_agent_created
    ON agent_api_token (agent_id, created_at DESC);

COMMENT ON TABLE agent_api_token IS '已发布 Agent 开放 API 访问令牌';
COMMENT ON COLUMN agent_api_token.id IS '访问令牌主键';
COMMENT ON COLUMN agent_api_token.agent_id IS '授权的 Agent 主键';
COMMENT ON COLUMN agent_api_token.name IS '访问令牌名称';
COMMENT ON COLUMN agent_api_token.token_prefix IS '用于管理员识别的令牌前缀';
COMMENT ON COLUMN agent_api_token.token_digest IS '访问令牌 SHA-256 摘要';
COMMENT ON COLUMN agent_api_token.status IS '访问令牌状态';
COMMENT ON COLUMN agent_api_token.created_at IS '创建时间';
COMMENT ON COLUMN agent_api_token.revoked_at IS '撤销时间';
