CREATE TABLE agent_channel (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    channel_key VARCHAR(64) NOT NULL,
    name VARCHAR(100) NOT NULL,
    channel_type VARCHAR(24) NOT NULL,
    agent_id BIGINT NOT NULL,
    publication_mode VARCHAR(16) NOT NULL DEFAULT 'CURRENT',
    publication_id BIGINT,
    status VARCHAR(16) NOT NULL DEFAULT 'DISABLED',
    access_policy VARCHAR(24) NOT NULL DEFAULT 'ANONYMOUS',
    welcome_message TEXT,
    fallback_message TEXT,
    rate_limit_per_minute INTEGER,
    daily_quota INTEGER,
    ip_allowlist JSONB NOT NULL DEFAULT '[]'::JSONB,
    domain_allowlist JSONB NOT NULL DEFAULT '[]'::JSONB,
    config_schema_version INTEGER NOT NULL DEFAULT 1,
    config_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    encrypted_secret TEXT,
    self_check_status VARCHAR(16) NOT NULL DEFAULT 'UNTESTED',
    last_self_checked_at TIMESTAMP WITH TIME ZONE,
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_channel PRIMARY KEY (id),
    CONSTRAINT uk_agent_channel_key UNIQUE (channel_key),
    CONSTRAINT fk_agent_channel_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_channel_publication
        FOREIGN KEY (publication_id) REFERENCES agent_publication (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_channel_type CHECK (
        channel_type IN (
            'WEB',
            'H5',
            'EMBED',
            'OPEN_API',
            'WE_COM',
            'DINGTALK',
            'WECHAT_OFFICIAL',
            'WECHAT_MINI_PROGRAM'
        )
    ),
    CONSTRAINT ck_agent_channel_publication CHECK (
        (publication_mode = 'CURRENT' AND publication_id IS NULL)
        OR (publication_mode = 'PINNED' AND publication_id IS NOT NULL)
    ),
    CONSTRAINT ck_agent_channel_status
        CHECK (status IN ('ENABLED', 'DISABLED')),
    CONSTRAINT ck_agent_channel_access_policy CHECK (
        access_policy IN (
            'ANONYMOUS',
            'LIGHT_IDENTITY',
            'API_KEY',
            'SIGNED_CALLBACK'
        )
    ),
    CONSTRAINT ck_agent_channel_limits CHECK (
        (rate_limit_per_minute IS NULL OR rate_limit_per_minute > 0)
        AND (daily_quota IS NULL OR daily_quota > 0)
    ),
    CONSTRAINT ck_agent_channel_json CHECK (
        jsonb_typeof(ip_allowlist) = 'array'
        AND jsonb_typeof(domain_allowlist) = 'array'
        AND jsonb_typeof(config_json) = 'object'
        AND config_schema_version > 0
    ),
    CONSTRAINT ck_agent_channel_self_check CHECK (
        self_check_status IN ('UNTESTED', 'SUCCEEDED', 'FAILED')
    )
);

CREATE INDEX idx_agent_channel_management
    ON agent_channel (
        agent_id, status, channel_type, updated_at DESC, id DESC
    );

COMMENT ON TABLE agent_channel IS 'Agent 多渠道发布和访问策略';
COMMENT ON COLUMN agent_channel.id IS '渠道主键';
COMMENT ON COLUMN agent_channel.channel_key IS '公开访问稳定标识';
COMMENT ON COLUMN agent_channel.name IS '渠道名称';
COMMENT ON COLUMN agent_channel.channel_type IS '渠道类型';
COMMENT ON COLUMN agent_channel.agent_id IS '绑定的 Agent 主键';
COMMENT ON COLUMN agent_channel.publication_mode IS '发布版本选择方式';
COMMENT ON COLUMN agent_channel.publication_id IS '固定发布版本主键';
COMMENT ON COLUMN agent_channel.status IS '渠道启停状态';
COMMENT ON COLUMN agent_channel.access_policy IS '渠道访问策略';
COMMENT ON COLUMN agent_channel.welcome_message IS '渠道欢迎语';
COMMENT ON COLUMN agent_channel.fallback_message IS '渠道不可用或兜底话术';
COMMENT ON COLUMN agent_channel.rate_limit_per_minute IS '每分钟请求上限，空为不限制';
COMMENT ON COLUMN agent_channel.daily_quota IS '每日请求额度，空为不限制';
COMMENT ON COLUMN agent_channel.ip_allowlist IS 'IP 或 CIDR 白名单';
COMMENT ON COLUMN agent_channel.domain_allowlist IS '来源域名白名单';
COMMENT ON COLUMN agent_channel.config_schema_version IS '渠道配置结构版本';
COMMENT ON COLUMN agent_channel.config_json IS '渠道非敏感配置';
COMMENT ON COLUMN agent_channel.encrypted_secret IS '渠道凭证密文';
COMMENT ON COLUMN agent_channel.self_check_status IS '渠道最近自检状态';
COMMENT ON COLUMN agent_channel.last_self_checked_at IS '渠道最近自检时间';
COMMENT ON COLUMN agent_channel.error_summary IS '渠道最近脱敏错误';
COMMENT ON COLUMN agent_channel.created_at IS '创建时间';
COMMENT ON COLUMN agent_channel.updated_at IS '更新时间';
COMMENT ON CONSTRAINT uk_agent_channel_key ON agent_channel
    IS '限制公开渠道标识全局唯一';
COMMENT ON CONSTRAINT fk_agent_channel_agent ON agent_channel
    IS '渠道绑定的 Agent';
COMMENT ON CONSTRAINT fk_agent_channel_publication ON agent_channel
    IS '渠道固定的不可变发布版本';
COMMENT ON CONSTRAINT ck_agent_channel_type ON agent_channel
    IS '限制渠道类型';
COMMENT ON CONSTRAINT ck_agent_channel_publication ON agent_channel
    IS '限制当前版本和固定版本的字段组合';
COMMENT ON CONSTRAINT ck_agent_channel_status ON agent_channel
    IS '限制渠道启停状态';
COMMENT ON CONSTRAINT ck_agent_channel_access_policy ON agent_channel
    IS '限制渠道访问策略';
COMMENT ON CONSTRAINT ck_agent_channel_limits ON agent_channel
    IS '限制渠道限流和额度必须大于零';
COMMENT ON CONSTRAINT ck_agent_channel_json ON agent_channel
    IS '限制渠道白名单和配置的 JSON 结构';
COMMENT ON CONSTRAINT ck_agent_channel_self_check ON agent_channel
    IS '限制渠道自检状态';
COMMENT ON INDEX idx_agent_channel_management
    IS '按 Agent、状态、类型和更新时间分页管理渠道';

CREATE TABLE agent_channel_knowledge_base (
    channel_id BIGINT NOT NULL,
    knowledge_base_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_channel_knowledge_base
        PRIMARY KEY (channel_id, knowledge_base_id),
    CONSTRAINT fk_agent_channel_knowledge_channel
        FOREIGN KEY (channel_id) REFERENCES agent_channel (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_channel_knowledge_base
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE RESTRICT
);

COMMENT ON TABLE agent_channel_knowledge_base IS '渠道允许使用的知识库子集';
COMMENT ON COLUMN agent_channel_knowledge_base.channel_id IS '渠道主键';
COMMENT ON COLUMN agent_channel_knowledge_base.knowledge_base_id IS '知识库主键';
COMMENT ON COLUMN agent_channel_knowledge_base.created_at IS '创建时间';
COMMENT ON CONSTRAINT fk_agent_channel_knowledge_channel
    ON agent_channel_knowledge_base IS '知识库子集所属渠道';
COMMENT ON CONSTRAINT fk_agent_channel_knowledge_base
    ON agent_channel_knowledge_base IS '渠道允许使用的知识库';

CREATE TABLE sys_api_key (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    key_prefix VARCHAR(20) NOT NULL,
    key_digest CHAR(64) NOT NULL,
    scopes JSONB NOT NULL DEFAULT '[]'::JSONB,
    resource_scope JSONB NOT NULL DEFAULT '{}'::JSONB,
    rate_limit_per_minute INTEGER,
    daily_quota INTEGER,
    ip_allowlist JSONB NOT NULL DEFAULT '[]'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    expires_at TIMESTAMP WITH TIME ZONE,
    last_used_at TIMESTAMP WITH TIME ZONE,
    legacy_agent_token_id BIGINT,
    created_by_user_id BIGINT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    revoked_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT pk_sys_api_key PRIMARY KEY (id),
    CONSTRAINT uk_sys_api_key_digest UNIQUE (key_digest),
    CONSTRAINT fk_sys_api_key_legacy_token
        FOREIGN KEY (legacy_agent_token_id)
        REFERENCES agent_api_token (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_api_key_created_user
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT ck_sys_api_key_json CHECK (
        jsonb_typeof(scopes) = 'array'
        AND jsonb_typeof(resource_scope) = 'object'
        AND jsonb_typeof(ip_allowlist) = 'array'
    ),
    CONSTRAINT ck_sys_api_key_limits CHECK (
        (rate_limit_per_minute IS NULL OR rate_limit_per_minute > 0)
        AND (daily_quota IS NULL OR daily_quota > 0)
    ),
    CONSTRAINT ck_sys_api_key_status
        CHECK (status IN ('ACTIVE', 'DISABLED', 'REVOKED')),
    CONSTRAINT ck_sys_api_key_revocation CHECK (
        (status = 'REVOKED' AND revoked_at IS NOT NULL)
        OR (status IN ('ACTIVE', 'DISABLED') AND revoked_at IS NULL)
    ),
    CONSTRAINT ck_sys_api_key_owner CHECK (
        legacy_agent_token_id IS NOT NULL OR created_by_user_id IS NOT NULL
    )
);

CREATE UNIQUE INDEX uk_sys_api_key_legacy
    ON sys_api_key (legacy_agent_token_id)
    WHERE legacy_agent_token_id IS NOT NULL;

CREATE INDEX idx_sys_api_key_status_expiry
    ON sys_api_key (status, expires_at, id);

CREATE INDEX idx_sys_api_key_prefix
    ON sys_api_key (key_prefix);

COMMENT ON TABLE sys_api_key IS '平台级开放 API 凭证';
COMMENT ON COLUMN sys_api_key.id IS 'API Key 主键';
COMMENT ON COLUMN sys_api_key.name IS 'API Key 名称';
COMMENT ON COLUMN sys_api_key.key_prefix IS '管理识别前缀';
COMMENT ON COLUMN sys_api_key.key_digest IS 'API Key SHA-256 摘要';
COMMENT ON COLUMN sys_api_key.scopes IS '授权 Scope 字符串数组';
COMMENT ON COLUMN sys_api_key.resource_scope IS 'Agent 和知识库资源范围';
COMMENT ON COLUMN sys_api_key.rate_limit_per_minute IS '每分钟请求上限';
COMMENT ON COLUMN sys_api_key.daily_quota IS '每日请求额度';
COMMENT ON COLUMN sys_api_key.ip_allowlist IS 'IP 或 CIDR 白名单';
COMMENT ON COLUMN sys_api_key.status IS 'API Key 状态';
COMMENT ON COLUMN sys_api_key.expires_at IS 'API Key 过期时间';
COMMENT ON COLUMN sys_api_key.last_used_at IS '最近成功使用时间';
COMMENT ON COLUMN sys_api_key.legacy_agent_token_id IS '来源旧 Agent Token 主键';
COMMENT ON COLUMN sys_api_key.created_by_user_id IS '创建管理员主键';
COMMENT ON COLUMN sys_api_key.created_at IS '创建时间';
COMMENT ON COLUMN sys_api_key.updated_at IS '更新时间';
COMMENT ON COLUMN sys_api_key.revoked_at IS '撤销时间';
COMMENT ON CONSTRAINT uk_sys_api_key_digest ON sys_api_key
    IS '限制 API Key 摘要唯一';
COMMENT ON CONSTRAINT fk_sys_api_key_legacy_token ON sys_api_key
    IS '平台 Key 对应的旧 Agent Token';
COMMENT ON CONSTRAINT fk_sys_api_key_created_user ON sys_api_key
    IS '平台 Key 创建管理员';
COMMENT ON CONSTRAINT ck_sys_api_key_json ON sys_api_key
    IS '限制 Scope、资源范围和 IP 白名单的 JSON 结构';
COMMENT ON CONSTRAINT ck_sys_api_key_limits ON sys_api_key
    IS '限制 API Key 限流和额度必须大于零';
COMMENT ON CONSTRAINT ck_sys_api_key_status ON sys_api_key
    IS '限制 API Key 状态';
COMMENT ON CONSTRAINT ck_sys_api_key_revocation ON sys_api_key
    IS '限制 API Key 状态和撤销时间一致';
COMMENT ON CONSTRAINT ck_sys_api_key_owner ON sys_api_key
    IS '限制平台 Key 必须有创建管理员或旧 Token 来源';
COMMENT ON INDEX uk_sys_api_key_legacy
    IS '限制一条旧 Agent Token 只迁移一次';
COMMENT ON INDEX idx_sys_api_key_status_expiry
    IS '按状态和过期时间校验 API Key';
COMMENT ON INDEX idx_sys_api_key_prefix
    IS '按管理识别前缀查询 API Key';

INSERT INTO sys_api_key (
    name,
    key_prefix,
    key_digest,
    scopes,
    resource_scope,
    status,
    legacy_agent_token_id,
    created_at,
    updated_at,
    revoked_at
)
SELECT
    legacy.name,
    legacy.token_prefix,
    legacy.token_digest,
    '["AGENT_CHAT"]'::JSONB,
    jsonb_build_object('agentIds', jsonb_build_array(legacy.agent_id)),
    legacy.status,
    legacy.id,
    legacy.created_at,
    COALESCE(legacy.revoked_at, legacy.created_at),
    legacy.revoked_at
FROM agent_api_token legacy
WHERE NOT EXISTS (
    SELECT 1
    FROM sys_api_key current_key
    WHERE current_key.legacy_agent_token_id = legacy.id
)
ON CONFLICT (key_digest) DO NOTHING;

INSERT INTO agent_channel (
    channel_key,
    name,
    channel_type,
    agent_id,
    publication_mode,
    status,
    access_policy
)
SELECT
    'legacy-web-' || agent.id,
    LEFT(agent.name || ' 兼容 Web', 100),
    'WEB',
    agent.id,
    'CURRENT',
    'ENABLED',
    'ANONYMOUS'
FROM agent_definition agent
WHERE EXISTS (
    SELECT 1
    FROM agent_publication publication
    WHERE publication.agent_id = agent.id
      AND publication.status = 'PUBLISHED'
)
  AND NOT EXISTS (
      SELECT 1
      FROM agent_channel channel_entry
      WHERE channel_entry.channel_key = 'legacy-web-' || agent.id
  )
ON CONFLICT (channel_key) DO NOTHING;

CREATE TABLE sys_api_usage_window (
    api_key_id BIGINT NOT NULL,
    window_type VARCHAR(8) NOT NULL,
    window_start TIMESTAMP WITH TIME ZONE NOT NULL,
    request_count INTEGER NOT NULL DEFAULT 0,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_api_usage_window
        PRIMARY KEY (api_key_id, window_type, window_start),
    CONSTRAINT fk_sys_api_usage_key
        FOREIGN KEY (api_key_id) REFERENCES sys_api_key (id) ON DELETE CASCADE,
    CONSTRAINT ck_sys_api_usage_window_type
        CHECK (window_type IN ('MINUTE', 'DAY')),
    CONSTRAINT ck_sys_api_usage_window_count
        CHECK (request_count >= 0)
);

COMMENT ON TABLE sys_api_usage_window IS 'API Key 限流和每日额度计数窗口';
COMMENT ON COLUMN sys_api_usage_window.api_key_id IS 'API Key 主键';
COMMENT ON COLUMN sys_api_usage_window.window_type IS '额度窗口类型';
COMMENT ON COLUMN sys_api_usage_window.window_start IS 'UTC 窗口开始时间';
COMMENT ON COLUMN sys_api_usage_window.request_count IS '已占用请求数量';
COMMENT ON COLUMN sys_api_usage_window.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_sys_api_usage_key ON sys_api_usage_window
    IS '额度窗口所属 API Key';
COMMENT ON CONSTRAINT ck_sys_api_usage_window_type ON sys_api_usage_window
    IS '限制额度窗口类型';
COMMENT ON CONSTRAINT ck_sys_api_usage_window_count ON sys_api_usage_window
    IS '限制请求数量不能为负数';

CREATE TABLE sys_api_idempotency_record (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    api_key_id BIGINT NOT NULL,
    endpoint_code VARCHAR(100) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_digest CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PROCESSING',
    resource_type VARCHAR(64),
    resource_id VARCHAR(128),
    response_status INTEGER,
    response_summary JSONB,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_api_idempotency_record PRIMARY KEY (id),
    CONSTRAINT uk_sys_api_idempotency
        UNIQUE (api_key_id, endpoint_code, idempotency_key),
    CONSTRAINT fk_sys_api_idempotency_key
        FOREIGN KEY (api_key_id) REFERENCES sys_api_key (id) ON DELETE CASCADE,
    CONSTRAINT ck_sys_api_idempotency_status
        CHECK (status IN ('PROCESSING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_sys_api_idempotency_response CHECK (
        response_summary IS NULL OR jsonb_typeof(response_summary) = 'object'
    )
);

CREATE INDEX idx_sys_api_idempotency_expiry
    ON sys_api_idempotency_record (expires_at);

COMMENT ON TABLE sys_api_idempotency_record IS '开放写请求幂等记录';
COMMENT ON COLUMN sys_api_idempotency_record.id IS '幂等记录主键';
COMMENT ON COLUMN sys_api_idempotency_record.api_key_id IS 'API Key 主键';
COMMENT ON COLUMN sys_api_idempotency_record.endpoint_code IS '稳定接口编码';
COMMENT ON COLUMN sys_api_idempotency_record.idempotency_key IS '调用方幂等键';
COMMENT ON COLUMN sys_api_idempotency_record.request_digest IS '规范化请求摘要';
COMMENT ON COLUMN sys_api_idempotency_record.status IS '幂等处理状态';
COMMENT ON COLUMN sys_api_idempotency_record.resource_type IS '结果资源类型';
COMMENT ON COLUMN sys_api_idempotency_record.resource_id IS '结果资源标识';
COMMENT ON COLUMN sys_api_idempotency_record.response_status IS '可重放响应状态码';
COMMENT ON COLUMN sys_api_idempotency_record.response_summary IS '可重放非敏感结果摘要';
COMMENT ON COLUMN sys_api_idempotency_record.expires_at IS '幂等记录过期时间';
COMMENT ON COLUMN sys_api_idempotency_record.created_at IS '创建时间';
COMMENT ON COLUMN sys_api_idempotency_record.updated_at IS '更新时间';
COMMENT ON CONSTRAINT uk_sys_api_idempotency ON sys_api_idempotency_record
    IS '限制同一 API Key 和接口的幂等键唯一';
COMMENT ON CONSTRAINT fk_sys_api_idempotency_key ON sys_api_idempotency_record
    IS '幂等记录所属 API Key';
COMMENT ON CONSTRAINT ck_sys_api_idempotency_status ON sys_api_idempotency_record
    IS '限制幂等处理状态';
COMMENT ON CONSTRAINT ck_sys_api_idempotency_response ON sys_api_idempotency_record
    IS '限制响应摘要必须是 JSON 对象';
COMMENT ON INDEX idx_sys_api_idempotency_expiry
    IS '按过期时间清理幂等记录';

CREATE TABLE sys_open_api_access_log (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    access_type VARCHAR(16) NOT NULL,
    api_key_id BIGINT,
    channel_id BIGINT,
    agent_id BIGINT,
    knowledge_base_id BIGINT,
    conversation_id BIGINT,
    run_id BIGINT,
    request_id VARCHAR(64) NOT NULL,
    trace_id VARCHAR(64) NOT NULL,
    external_event_id VARCHAR(128),
    idempotency_key VARCHAR(128),
    request_digest CHAR(64),
    http_method VARCHAR(8) NOT NULL,
    path_template VARCHAR(300) NOT NULL,
    response_status INTEGER,
    risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW',
    duration_ms BIGINT,
    error_type VARCHAR(64),
    error_summary VARCHAR(512),
    subject_key_hash CHAR(64),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_open_api_access_log PRIMARY KEY (id),
    CONSTRAINT uk_sys_open_api_access_request UNIQUE (request_id),
    CONSTRAINT fk_sys_open_api_access_key
        FOREIGN KEY (api_key_id) REFERENCES sys_api_key (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_open_api_access_channel
        FOREIGN KEY (channel_id) REFERENCES agent_channel (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_open_api_access_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_open_api_access_knowledge
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_open_api_access_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_open_api_access_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id) ON DELETE SET NULL,
    CONSTRAINT ck_sys_open_api_access_type
        CHECK (access_type IN ('PUBLIC', 'CHANNEL', 'OPEN_API', 'CALLBACK')),
    CONSTRAINT ck_sys_open_api_access_risk
        CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT ck_sys_open_api_access_duration
        CHECK (duration_ms IS NULL OR duration_ms >= 0)
);

CREATE UNIQUE INDEX uk_sys_open_api_access_external_event
    ON sys_open_api_access_log (channel_id, external_event_id)
    WHERE external_event_id IS NOT NULL;

CREATE INDEX idx_sys_open_api_access_key
    ON sys_open_api_access_log (api_key_id, created_at DESC, id DESC);

CREATE INDEX idx_sys_open_api_access_channel
    ON sys_open_api_access_log (channel_id, created_at DESC, id DESC);

CREATE INDEX idx_sys_open_api_access_trace
    ON sys_open_api_access_log (trace_id);

CREATE INDEX idx_sys_open_api_access_path_status
    ON sys_open_api_access_log (
        path_template, response_status, created_at DESC
    );

COMMENT ON TABLE sys_open_api_access_log IS '公开渠道、官方回调和开放 API 访问日志';
COMMENT ON COLUMN sys_open_api_access_log.id IS '访问日志主键';
COMMENT ON COLUMN sys_open_api_access_log.access_type IS '访问类型';
COMMENT ON COLUMN sys_open_api_access_log.api_key_id IS '平台 API Key 主键';
COMMENT ON COLUMN sys_open_api_access_log.channel_id IS '渠道主键';
COMMENT ON COLUMN sys_open_api_access_log.agent_id IS 'Agent 主键';
COMMENT ON COLUMN sys_open_api_access_log.knowledge_base_id IS '知识库主键';
COMMENT ON COLUMN sys_open_api_access_log.conversation_id IS '会话主键';
COMMENT ON COLUMN sys_open_api_access_log.run_id IS 'Agent 运行主键';
COMMENT ON COLUMN sys_open_api_access_log.request_id IS '请求标识';
COMMENT ON COLUMN sys_open_api_access_log.trace_id IS 'Trace 标识';
COMMENT ON COLUMN sys_open_api_access_log.external_event_id IS '官方渠道外部事件标识';
COMMENT ON COLUMN sys_open_api_access_log.idempotency_key IS '开放写请求幂等键';
COMMENT ON COLUMN sys_open_api_access_log.request_digest IS '请求摘要';
COMMENT ON COLUMN sys_open_api_access_log.http_method IS 'HTTP 方法';
COMMENT ON COLUMN sys_open_api_access_log.path_template IS '脱敏接口路径模板';
COMMENT ON COLUMN sys_open_api_access_log.response_status IS 'HTTP 响应状态码';
COMMENT ON COLUMN sys_open_api_access_log.risk_level IS '访问风险等级';
COMMENT ON COLUMN sys_open_api_access_log.duration_ms IS '请求耗时毫秒数';
COMMENT ON COLUMN sys_open_api_access_log.error_type IS '稳定错误类型';
COMMENT ON COLUMN sys_open_api_access_log.error_summary IS '脱敏失败原因';
COMMENT ON COLUMN sys_open_api_access_log.subject_key_hash IS '访问主体不可逆哈希';
COMMENT ON COLUMN sys_open_api_access_log.created_at IS '请求时间';
COMMENT ON CONSTRAINT uk_sys_open_api_access_request ON sys_open_api_access_log
    IS '限制 Request ID 唯一';
COMMENT ON CONSTRAINT fk_sys_open_api_access_key ON sys_open_api_access_log
    IS '访问日志关联平台 API Key';
COMMENT ON CONSTRAINT fk_sys_open_api_access_channel ON sys_open_api_access_log
    IS '访问日志关联渠道';
COMMENT ON CONSTRAINT fk_sys_open_api_access_agent ON sys_open_api_access_log
    IS '访问日志关联 Agent';
COMMENT ON CONSTRAINT fk_sys_open_api_access_knowledge ON sys_open_api_access_log
    IS '访问日志关联知识库';
COMMENT ON CONSTRAINT fk_sys_open_api_access_conversation ON sys_open_api_access_log
    IS '访问日志关联会话';
COMMENT ON CONSTRAINT fk_sys_open_api_access_run ON sys_open_api_access_log
    IS '访问日志关联 Agent 运行';
COMMENT ON CONSTRAINT ck_sys_open_api_access_type ON sys_open_api_access_log
    IS '限制访问类型';
COMMENT ON CONSTRAINT ck_sys_open_api_access_risk ON sys_open_api_access_log
    IS '限制访问风险等级';
COMMENT ON CONSTRAINT ck_sys_open_api_access_duration ON sys_open_api_access_log
    IS '限制请求耗时不能为负数';
COMMENT ON INDEX uk_sys_open_api_access_external_event
    IS '按渠道和外部事件标识去重官方回调';
COMMENT ON INDEX idx_sys_open_api_access_key
    IS '按 API Key 和时间查询访问日志';
COMMENT ON INDEX idx_sys_open_api_access_channel
    IS '按渠道和时间查询访问日志';
COMMENT ON INDEX idx_sys_open_api_access_trace
    IS '按 Trace 标识排查访问链路';
COMMENT ON INDEX idx_sys_open_api_access_path_status
    IS '按接口路径和响应状态统计访问';

CREATE TABLE sys_webhook_subscription (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    api_key_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    callback_url VARCHAR(2000) NOT NULL,
    event_types JSONB NOT NULL DEFAULT '[]'::JSONB,
    encrypted_signing_secret TEXT NOT NULL,
    allowed_hosts JSONB NOT NULL DEFAULT '[]'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'DISABLED',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_webhook_subscription PRIMARY KEY (id),
    CONSTRAINT uk_sys_webhook_subscription_name UNIQUE (api_key_id, name),
    CONSTRAINT fk_sys_webhook_subscription_key
        FOREIGN KEY (api_key_id) REFERENCES sys_api_key (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_webhook_subscription_json CHECK (
        jsonb_typeof(event_types) = 'array'
        AND jsonb_typeof(allowed_hosts) = 'array'
    ),
    CONSTRAINT ck_sys_webhook_subscription_status
        CHECK (status IN ('ENABLED', 'DISABLED'))
);

COMMENT ON TABLE sys_webhook_subscription IS '开放平台 Webhook 订阅';
COMMENT ON COLUMN sys_webhook_subscription.id IS 'Webhook 订阅主键';
COMMENT ON COLUMN sys_webhook_subscription.api_key_id IS '所属 API Key 主键';
COMMENT ON COLUMN sys_webhook_subscription.name IS 'Webhook 订阅名称';
COMMENT ON COLUMN sys_webhook_subscription.callback_url IS 'Webhook 回调地址';
COMMENT ON COLUMN sys_webhook_subscription.event_types IS '订阅事件类型数组';
COMMENT ON COLUMN sys_webhook_subscription.encrypted_signing_secret IS '签名密钥密文';
COMMENT ON COLUMN sys_webhook_subscription.allowed_hosts IS '允许的回调主机数组';
COMMENT ON COLUMN sys_webhook_subscription.status IS 'Webhook 订阅状态';
COMMENT ON COLUMN sys_webhook_subscription.created_at IS '创建时间';
COMMENT ON COLUMN sys_webhook_subscription.updated_at IS '更新时间';
COMMENT ON CONSTRAINT uk_sys_webhook_subscription_name
    ON sys_webhook_subscription IS '限制同一 API Key 的订阅名称唯一';
COMMENT ON CONSTRAINT fk_sys_webhook_subscription_key
    ON sys_webhook_subscription IS 'Webhook 订阅所属 API Key';
COMMENT ON CONSTRAINT ck_sys_webhook_subscription_json
    ON sys_webhook_subscription IS '限制事件和主机列表必须是 JSON 数组';
COMMENT ON CONSTRAINT ck_sys_webhook_subscription_status
    ON sys_webhook_subscription IS '限制 Webhook 订阅状态';

CREATE TABLE sys_webhook_delivery (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    subscription_id BIGINT NOT NULL,
    event_id VARCHAR(64) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload_summary JSONB NOT NULL DEFAULT '{}'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMP WITH TIME ZONE,
    lease_until TIMESTAMP WITH TIME ZONE,
    worker_id VARCHAR(100),
    http_status INTEGER,
    error_summary VARCHAR(512),
    delivered_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_webhook_delivery PRIMARY KEY (id),
    CONSTRAINT uk_sys_webhook_delivery_event UNIQUE (subscription_id, event_id),
    CONSTRAINT fk_sys_webhook_delivery_subscription
        FOREIGN KEY (subscription_id)
        REFERENCES sys_webhook_subscription (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_webhook_delivery_payload
        CHECK (jsonb_typeof(payload_summary) = 'object'),
    CONSTRAINT ck_sys_webhook_delivery_status CHECK (
        status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')
    ),
    CONSTRAINT ck_sys_webhook_delivery_attempt
        CHECK (attempt_count >= 0)
);

CREATE INDEX idx_sys_webhook_delivery_claim
    ON sys_webhook_delivery (status, available_at, lease_until, id);

COMMENT ON TABLE sys_webhook_delivery IS 'Webhook 异步投递任务';
COMMENT ON COLUMN sys_webhook_delivery.id IS 'Webhook 投递主键';
COMMENT ON COLUMN sys_webhook_delivery.subscription_id IS 'Webhook 订阅主键';
COMMENT ON COLUMN sys_webhook_delivery.event_id IS '平台事件标识';
COMMENT ON COLUMN sys_webhook_delivery.event_type IS '平台事件类型';
COMMENT ON COLUMN sys_webhook_delivery.payload_summary IS '可投递事件负载';
COMMENT ON COLUMN sys_webhook_delivery.status IS 'Webhook 投递状态';
COMMENT ON COLUMN sys_webhook_delivery.attempt_count IS '投递尝试次数';
COMMENT ON COLUMN sys_webhook_delivery.available_at IS '最早投递时间';
COMMENT ON COLUMN sys_webhook_delivery.claimed_at IS '工作线程领取时间';
COMMENT ON COLUMN sys_webhook_delivery.lease_until IS '工作线程租约截止时间';
COMMENT ON COLUMN sys_webhook_delivery.worker_id IS '工作线程标识';
COMMENT ON COLUMN sys_webhook_delivery.http_status IS '最近 HTTP 状态码';
COMMENT ON COLUMN sys_webhook_delivery.error_summary IS '最近脱敏错误';
COMMENT ON COLUMN sys_webhook_delivery.delivered_at IS '成功投递时间';
COMMENT ON COLUMN sys_webhook_delivery.created_at IS '创建时间';
COMMENT ON COLUMN sys_webhook_delivery.updated_at IS '更新时间';
COMMENT ON CONSTRAINT uk_sys_webhook_delivery_event ON sys_webhook_delivery
    IS '限制同一订阅的事件只投递一次';
COMMENT ON CONSTRAINT fk_sys_webhook_delivery_subscription
    ON sys_webhook_delivery IS 'Webhook 投递所属订阅';
COMMENT ON CONSTRAINT ck_sys_webhook_delivery_payload ON sys_webhook_delivery
    IS '限制 Webhook 负载必须是 JSON 对象';
COMMENT ON CONSTRAINT ck_sys_webhook_delivery_status ON sys_webhook_delivery
    IS '限制 Webhook 投递状态';
COMMENT ON CONSTRAINT ck_sys_webhook_delivery_attempt ON sys_webhook_delivery
    IS '限制 Webhook 尝试次数不能为负数';
COMMENT ON INDEX idx_sys_webhook_delivery_claim
    IS '按状态、可用时间和租约领取 Webhook 任务';

ALTER TABLE agent_conversation
    ADD COLUMN channel_id BIGINT,
    ADD COLUMN subject_type VARCHAR(16) NOT NULL DEFAULT 'ANONYMOUS',
    ADD COLUMN subject_key_hash CHAR(64),
    ADD COLUMN subject_display_name VARCHAR(100),
    ADD COLUMN external_conversation_id VARCHAR(128),
    ADD COLUMN service_status VARCHAR(20) NOT NULL DEFAULT 'BOT',
    ADD COLUMN assigned_user_id BIGINT,
    ADD CONSTRAINT fk_agent_conversation_channel
        FOREIGN KEY (channel_id) REFERENCES agent_channel (id) ON DELETE RESTRICT,
    ADD CONSTRAINT fk_agent_conversation_assigned_user
        FOREIGN KEY (assigned_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_agent_conversation_subject_type
        CHECK (subject_type IN ('ADMIN', 'ANONYMOUS', 'EXTERNAL')),
    ADD CONSTRAINT ck_agent_conversation_service_status
        CHECK (service_status IN ('BOT', 'WAITING_HUMAN', 'HUMAN', 'ENDED')),
    ADD CONSTRAINT ck_agent_conversation_assignment CHECK (
        service_status <> 'HUMAN' OR assigned_user_id IS NOT NULL
    );

UPDATE agent_conversation
SET subject_type = CASE
    WHEN owner_user_id IS NOT NULL THEN 'ADMIN'
    WHEN conversation_scope = 'OPEN_API' THEN 'EXTERNAL'
    ELSE 'ANONYMOUS'
END;

ALTER TABLE agent_conversation
    DROP CONSTRAINT ck_agent_conversation_scope,
    ADD CONSTRAINT ck_agent_conversation_scope CHECK (
        conversation_scope IN (
            'DEBUG', 'PORTAL', 'PUBLIC', 'OPEN_API', 'CHANNEL'
        )
    );

CREATE UNIQUE INDEX uk_agent_conversation_external
    ON agent_conversation (channel_id, external_conversation_id)
    WHERE external_conversation_id IS NOT NULL;

CREATE INDEX idx_agent_conversation_service
    ON agent_conversation (service_status, updated_at DESC, id DESC);

COMMENT ON COLUMN agent_conversation.channel_id IS '会话来源渠道主键';
COMMENT ON COLUMN agent_conversation.subject_type IS '会话访问主体类型';
COMMENT ON COLUMN agent_conversation.subject_key_hash IS '访问主体不可逆哈希';
COMMENT ON COLUMN agent_conversation.subject_display_name IS '访问主体展示名';
COMMENT ON COLUMN agent_conversation.external_conversation_id IS '官方渠道外部会话标识';
COMMENT ON COLUMN agent_conversation.service_status IS '会话客服服务状态';
COMMENT ON COLUMN agent_conversation.assigned_user_id IS '当前接管管理员主键';
COMMENT ON CONSTRAINT fk_agent_conversation_channel ON agent_conversation
    IS '会话来源渠道';
COMMENT ON CONSTRAINT fk_agent_conversation_assigned_user ON agent_conversation
    IS '会话当前接管管理员';
COMMENT ON CONSTRAINT ck_agent_conversation_scope ON agent_conversation
    IS '限制会话场景取值';
COMMENT ON CONSTRAINT ck_agent_conversation_subject_type ON agent_conversation
    IS '限制会话访问主体类型';
COMMENT ON CONSTRAINT ck_agent_conversation_service_status ON agent_conversation
    IS '限制会话客服服务状态';
COMMENT ON CONSTRAINT ck_agent_conversation_assignment ON agent_conversation
    IS '限制人工接管状态必须指定管理员';
COMMENT ON INDEX uk_agent_conversation_external
    IS '按渠道和外部会话标识去重官方会话';
COMMENT ON INDEX idx_agent_conversation_service
    IS '按客服状态和最近活动时间查询会话';

ALTER TABLE agent_message
    DROP CONSTRAINT ck_agent_message_role,
    ADD COLUMN sender_user_id BIGINT,
    ADD CONSTRAINT fk_agent_message_sender_user
        FOREIGN KEY (sender_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_agent_message_role
        CHECK (role IN ('USER', 'ASSISTANT', 'HUMAN')),
    ADD CONSTRAINT ck_agent_message_sender CHECK (
        (role = 'HUMAN' AND sender_user_id IS NOT NULL)
        OR (role IN ('USER', 'ASSISTANT') AND sender_user_id IS NULL)
    );

COMMENT ON COLUMN agent_message.sender_user_id IS '人工消息发送管理员主键';
COMMENT ON CONSTRAINT fk_agent_message_sender_user ON agent_message
    IS '人工消息发送管理员';
COMMENT ON CONSTRAINT ck_agent_message_role ON agent_message
    IS '限制对话消息角色';
COMMENT ON CONSTRAINT ck_agent_message_sender ON agent_message
    IS '限制只有人工消息可以记录发送管理员';

ALTER TABLE agent_run
    ADD COLUMN channel_id BIGINT,
    ADD COLUMN api_key_id BIGINT,
    ADD CONSTRAINT fk_agent_run_channel
        FOREIGN KEY (channel_id) REFERENCES agent_channel (id) ON DELETE SET NULL,
    ADD CONSTRAINT fk_agent_run_api_key
        FOREIGN KEY (api_key_id) REFERENCES sys_api_key (id) ON DELETE SET NULL;

CREATE INDEX idx_agent_run_channel_started
    ON agent_run (channel_id, started_at DESC, id DESC);

CREATE INDEX idx_agent_run_api_key_started
    ON agent_run (api_key_id, started_at DESC, id DESC);

COMMENT ON COLUMN agent_run.channel_id IS '运行来源渠道主键';
COMMENT ON COLUMN agent_run.api_key_id IS '运行来源平台 API Key 主键';
COMMENT ON CONSTRAINT fk_agent_run_channel ON agent_run
    IS '运行来源渠道，渠道删除后保留运行';
COMMENT ON CONSTRAINT fk_agent_run_api_key ON agent_run
    IS '运行来源平台 API Key，Key 删除后保留运行';
COMMENT ON INDEX idx_agent_run_channel_started
    IS '按渠道和开始时间查询 Agent 运行';
COMMENT ON INDEX idx_agent_run_api_key_started
    IS '按 API Key 和开始时间查询 Agent 运行';

CREATE TABLE agent_channel_reply_delivery (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    channel_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    run_id BIGINT NOT NULL,
    message_id BIGINT,
    encrypted_delivery_context TEXT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'WAITING_RESULT',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMP WITH TIME ZONE,
    lease_until TIMESTAMP WITH TIME ZONE,
    worker_id VARCHAR(100),
    http_status INTEGER,
    error_summary VARCHAR(512),
    delivered_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_channel_reply_delivery PRIMARY KEY (id),
    CONSTRAINT uk_agent_channel_reply_delivery_run UNIQUE (run_id),
    CONSTRAINT fk_agent_channel_reply_delivery_channel
        FOREIGN KEY (channel_id)
        REFERENCES agent_channel (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_channel_reply_delivery_conversation
        FOREIGN KEY (conversation_id)
        REFERENCES agent_conversation (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_channel_reply_delivery_run
        FOREIGN KEY (run_id)
        REFERENCES agent_run (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_channel_reply_delivery_message
        FOREIGN KEY (message_id)
        REFERENCES agent_message (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_channel_reply_delivery_status CHECK (
        status IN (
            'WAITING_RESULT', 'PENDING', 'RUNNING',
            'SUCCEEDED', 'FAILED', 'CANCELLED'
        )
    ),
    CONSTRAINT ck_agent_channel_reply_delivery_attempt
        CHECK (attempt_count >= 0),
    CONSTRAINT ck_agent_channel_reply_delivery_message CHECK (
        (status = 'WAITING_RESULT' AND message_id IS NULL)
        OR (status <> 'WAITING_RESULT' AND message_id IS NOT NULL)
    ),
    CONSTRAINT ck_agent_channel_reply_delivery_lease CHECK (
        (
            status = 'RUNNING'
            AND claimed_at IS NOT NULL
            AND lease_until IS NOT NULL
            AND worker_id IS NOT NULL
        )
        OR (
            status <> 'RUNNING'
            AND lease_until IS NULL
            AND worker_id IS NULL
        )
    ),
    CONSTRAINT ck_agent_channel_reply_delivery_success CHECK (
        (status = 'SUCCEEDED' AND delivered_at IS NOT NULL)
        OR (status <> 'SUCCEEDED' AND delivered_at IS NULL)
    )
);

CREATE INDEX idx_agent_channel_reply_delivery_claim
    ON agent_channel_reply_delivery (
        status, available_at, lease_until, id
    );

COMMENT ON TABLE agent_channel_reply_delivery
    IS '官方渠道回复异步投递任务';
COMMENT ON COLUMN agent_channel_reply_delivery.id
    IS '官方回复投递主键';
COMMENT ON COLUMN agent_channel_reply_delivery.channel_id
    IS '来源渠道主键';
COMMENT ON COLUMN agent_channel_reply_delivery.conversation_id
    IS '来源会话主键';
COMMENT ON COLUMN agent_channel_reply_delivery.run_id
    IS '来源 Agent 运行主键';
COMMENT ON COLUMN agent_channel_reply_delivery.message_id
    IS '待发送助手消息主键';
COMMENT ON COLUMN agent_channel_reply_delivery.encrypted_delivery_context
    IS '加密的外部收件人与事件级回复路由';
COMMENT ON COLUMN agent_channel_reply_delivery.status
    IS '官方回复投递状态';
COMMENT ON COLUMN agent_channel_reply_delivery.attempt_count
    IS '已执行尝试次数';
COMMENT ON COLUMN agent_channel_reply_delivery.available_at
    IS '最早投递时间';
COMMENT ON COLUMN agent_channel_reply_delivery.claimed_at
    IS '最近领取时间';
COMMENT ON COLUMN agent_channel_reply_delivery.lease_until
    IS '领取租约截止时间';
COMMENT ON COLUMN agent_channel_reply_delivery.worker_id
    IS '领取工作线程标识';
COMMENT ON COLUMN agent_channel_reply_delivery.http_status
    IS '最近官方平台 HTTP 状态码';
COMMENT ON COLUMN agent_channel_reply_delivery.error_summary
    IS '最近脱敏失败原因';
COMMENT ON COLUMN agent_channel_reply_delivery.delivered_at
    IS '成功投递时间';
COMMENT ON COLUMN agent_channel_reply_delivery.created_at
    IS '创建时间';
COMMENT ON COLUMN agent_channel_reply_delivery.updated_at
    IS '更新时间';
COMMENT ON CONSTRAINT uk_agent_channel_reply_delivery_run
    ON agent_channel_reply_delivery
    IS '限制同一次 Agent 运行只创建一个官方回复任务';
COMMENT ON CONSTRAINT fk_agent_channel_reply_delivery_channel
    ON agent_channel_reply_delivery
    IS '官方回复任务所属渠道';
COMMENT ON CONSTRAINT fk_agent_channel_reply_delivery_conversation
    ON agent_channel_reply_delivery
    IS '官方回复任务所属会话';
COMMENT ON CONSTRAINT fk_agent_channel_reply_delivery_run
    ON agent_channel_reply_delivery
    IS '官方回复任务所属 Agent 运行';
COMMENT ON CONSTRAINT fk_agent_channel_reply_delivery_message
    ON agent_channel_reply_delivery
    IS '官方回复任务关联助手消息';
COMMENT ON CONSTRAINT ck_agent_channel_reply_delivery_status
    ON agent_channel_reply_delivery
    IS '限制官方回复任务状态';
COMMENT ON CONSTRAINT ck_agent_channel_reply_delivery_attempt
    ON agent_channel_reply_delivery
    IS '限制官方回复尝试次数不能为负数';
COMMENT ON CONSTRAINT ck_agent_channel_reply_delivery_message
    ON agent_channel_reply_delivery
    IS '限制等待结果阶段没有助手消息，其余状态必须关联消息';
COMMENT ON CONSTRAINT ck_agent_channel_reply_delivery_lease
    ON agent_channel_reply_delivery
    IS '限制只有运行中任务持有完整租约';
COMMENT ON CONSTRAINT ck_agent_channel_reply_delivery_success
    ON agent_channel_reply_delivery
    IS '限制成功任务必须记录投递时间';
COMMENT ON INDEX idx_agent_channel_reply_delivery_claim
    IS '按状态、可用时间和租约领取官方回复任务';
