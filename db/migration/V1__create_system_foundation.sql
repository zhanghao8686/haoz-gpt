CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

CREATE TABLE sys_user (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    username VARCHAR(64) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    last_login_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_user PRIMARY KEY (id),
    CONSTRAINT uk_sys_user_username UNIQUE (username),
    CONSTRAINT ck_sys_user_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

COMMENT ON TABLE sys_user IS '系统管理员用户';
COMMENT ON COLUMN sys_user.id IS '用户主键';
COMMENT ON COLUMN sys_user.username IS '管理员登录名';
COMMENT ON COLUMN sys_user.password_hash IS '管理员密码哈希';
COMMENT ON COLUMN sys_user.status IS '用户状态';
COMMENT ON COLUMN sys_user.last_login_at IS '最后登录时间';
COMMENT ON COLUMN sys_user.created_at IS '创建时间';
COMMENT ON COLUMN sys_user.updated_at IS '更新时间';

CREATE TABLE sys_ai_provider (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    provider_type VARCHAR(32) NOT NULL,
    base_url VARCHAR(512) NOT NULL,
    encrypted_api_key TEXT NOT NULL,
    extension_config JSONB NOT NULL DEFAULT '{}'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_ai_provider PRIMARY KEY (id),
    CONSTRAINT uk_sys_ai_provider_name UNIQUE (name),
    CONSTRAINT ck_sys_ai_provider_type
        CHECK (provider_type IN ('OPENAI_COMPATIBLE', 'BAILIAN')),
    CONSTRAINT ck_sys_ai_provider_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

COMMENT ON TABLE sys_ai_provider IS '人工智能模型供应商';
COMMENT ON COLUMN sys_ai_provider.id IS '供应商主键';
COMMENT ON COLUMN sys_ai_provider.name IS '供应商名称';
COMMENT ON COLUMN sys_ai_provider.provider_type IS '供应商类型';
COMMENT ON COLUMN sys_ai_provider.base_url IS '供应商接口基础地址';
COMMENT ON COLUMN sys_ai_provider.encrypted_api_key IS '加密后的接口密钥';
COMMENT ON COLUMN sys_ai_provider.extension_config IS '区域和工作空间等扩展配置';
COMMENT ON COLUMN sys_ai_provider.status IS '供应商状态';
COMMENT ON COLUMN sys_ai_provider.created_at IS '创建时间';
COMMENT ON COLUMN sys_ai_provider.updated_at IS '更新时间';

CREATE TABLE sys_model_config (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    provider_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    capability VARCHAR(16) NOT NULL,
    model_name VARCHAR(128) NOT NULL,
    embedding_dimension INTEGER,
    endpoint_override VARCHAR(512),
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_model_config PRIMARY KEY (id),
    CONSTRAINT fk_sys_model_config_provider
        FOREIGN KEY (provider_id) REFERENCES sys_ai_provider (id) ON DELETE RESTRICT,
    CONSTRAINT uk_sys_model_config_provider_capability_model
        UNIQUE (provider_id, capability, model_name),
    CONSTRAINT ck_sys_model_config_capability
        CHECK (capability IN ('CHAT', 'EMBEDDING', 'RERANK')),
    CONSTRAINT ck_sys_model_config_embedding_dimension CHECK (
        (capability = 'EMBEDDING' AND embedding_dimension > 0)
        OR (capability <> 'EMBEDDING' AND embedding_dimension IS NULL)
    ),
    CONSTRAINT ck_sys_model_config_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

COMMENT ON TABLE sys_model_config IS '人工智能模型配置';
COMMENT ON COLUMN sys_model_config.id IS '模型配置主键';
COMMENT ON COLUMN sys_model_config.provider_id IS '所属供应商主键';
COMMENT ON COLUMN sys_model_config.name IS '模型配置名称';
COMMENT ON COLUMN sys_model_config.capability IS '模型能力';
COMMENT ON COLUMN sys_model_config.model_name IS '供应商模型名称';
COMMENT ON COLUMN sys_model_config.embedding_dimension IS '嵌入模型向量维度';
COMMENT ON COLUMN sys_model_config.endpoint_override IS '模型专用接口地址';
COMMENT ON COLUMN sys_model_config.status IS '模型配置状态';
COMMENT ON COLUMN sys_model_config.created_at IS '创建时间';
COMMENT ON COLUMN sys_model_config.updated_at IS '更新时间';

CREATE TABLE sys_audit_log (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    operator_user_id BIGINT,
    operation VARCHAR(64) NOT NULL,
    target_type VARCHAR(64) NOT NULL,
    target_id VARCHAR(128),
    result VARCHAR(16) NOT NULL,
    reason VARCHAR(512),
    request_id VARCHAR(64),
    detail JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_audit_log PRIMARY KEY (id),
    CONSTRAINT fk_sys_audit_log_operator_user
        FOREIGN KEY (operator_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT ck_sys_audit_log_result CHECK (result IN ('SUCCESS', 'FAILURE'))
);

COMMENT ON TABLE sys_audit_log IS '系统审计日志';
COMMENT ON COLUMN sys_audit_log.id IS '审计日志主键';
COMMENT ON COLUMN sys_audit_log.operator_user_id IS '操作用户主键';
COMMENT ON COLUMN sys_audit_log.operation IS '操作名称';
COMMENT ON COLUMN sys_audit_log.target_type IS '操作目标类型';
COMMENT ON COLUMN sys_audit_log.target_id IS '操作目标标识';
COMMENT ON COLUMN sys_audit_log.result IS '操作结果';
COMMENT ON COLUMN sys_audit_log.reason IS '操作结果原因';
COMMENT ON COLUMN sys_audit_log.request_id IS '请求标识';
COMMENT ON COLUMN sys_audit_log.detail IS '已脱敏的操作详情';
COMMENT ON COLUMN sys_audit_log.created_at IS '创建时间';
