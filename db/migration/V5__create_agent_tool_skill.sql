CREATE TABLE agent_tool (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    tool_type VARCHAR(16) NOT NULL DEFAULT 'HTTP',
    http_method VARCHAR(8) NOT NULL,
    url_template VARCHAR(2000) NOT NULL,
    allowed_hosts JSONB NOT NULL,
    request_headers JSONB NOT NULL DEFAULT '{}'::JSONB,
    parameter_schema JSONB NOT NULL DEFAULT '{}'::JSONB,
    request_body_template JSONB NOT NULL DEFAULT '{}'::JSONB,
    response_json_pointer VARCHAR(500),
    connect_timeout_ms INTEGER NOT NULL DEFAULT 5000,
    read_timeout_ms INTEGER NOT NULL DEFAULT 30000,
    max_response_bytes INTEGER NOT NULL DEFAULT 1048576,
    max_output_bytes INTEGER NOT NULL DEFAULT 262144,
    credential_header VARCHAR(100),
    encrypted_credential TEXT,
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_tool PRIMARY KEY (id),
    CONSTRAINT uk_agent_tool_name UNIQUE (name),
    CONSTRAINT ck_agent_tool_type CHECK (tool_type IN ('HTTP')),
    CONSTRAINT ck_agent_tool_method
        CHECK (http_method IN ('GET', 'POST', 'PUT', 'PATCH', 'DELETE')),
    CONSTRAINT ck_agent_tool_connect_timeout
        CHECK (connect_timeout_ms BETWEEN 100 AND 5000),
    CONSTRAINT ck_agent_tool_read_timeout
        CHECK (read_timeout_ms BETWEEN 100 AND 30000),
    CONSTRAINT ck_agent_tool_response_limit
        CHECK (max_response_bytes BETWEEN 1 AND 1048576),
    CONSTRAINT ck_agent_tool_output_limit
        CHECK (max_output_bytes BETWEEN 1 AND 262144),
    CONSTRAINT ck_agent_tool_credential_pair CHECK (
        (credential_header IS NULL AND encrypted_credential IS NULL)
        OR (credential_header IS NOT NULL AND encrypted_credential IS NOT NULL)
    ),
    CONSTRAINT ck_agent_tool_status CHECK (status IN ('ENABLED', 'DISABLED'))
);

COMMENT ON TABLE agent_tool IS 'Agent 注册工具';
COMMENT ON COLUMN agent_tool.id IS '工具主键';
COMMENT ON COLUMN agent_tool.name IS '工具名称';
COMMENT ON COLUMN agent_tool.description IS '工具说明';
COMMENT ON COLUMN agent_tool.tool_type IS '工具类型';
COMMENT ON COLUMN agent_tool.http_method IS 'HTTP 请求方法';
COMMENT ON COLUMN agent_tool.url_template IS 'HTTP 目标地址模板';
COMMENT ON COLUMN agent_tool.allowed_hosts IS '工具声明允许访问的主机列表';
COMMENT ON COLUMN agent_tool.request_headers IS '不含服务端凭证的请求头模板';
COMMENT ON COLUMN agent_tool.parameter_schema IS '调用参数声明';
COMMENT ON COLUMN agent_tool.request_body_template IS '请求体模板';
COMMENT ON COLUMN agent_tool.response_json_pointer IS '响应 JSON 提取指针';
COMMENT ON COLUMN agent_tool.connect_timeout_ms IS '连接超时毫秒数';
COMMENT ON COLUMN agent_tool.read_timeout_ms IS '读取超时毫秒数';
COMMENT ON COLUMN agent_tool.max_response_bytes IS '响应体最大字节数';
COMMENT ON COLUMN agent_tool.max_output_bytes IS '节点保留输出最大字节数';
COMMENT ON COLUMN agent_tool.credential_header IS '服务端凭证注入请求头名称';
COMMENT ON COLUMN agent_tool.encrypted_credential IS '服务端加密保存的工具凭证';
COMMENT ON COLUMN agent_tool.status IS '工具启停状态';
COMMENT ON COLUMN agent_tool.created_at IS '创建时间';
COMMENT ON COLUMN agent_tool.updated_at IS '更新时间';

CREATE TABLE agent_skill (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    manifest JSONB NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
    validation_result VARCHAR(16) NOT NULL DEFAULT 'VALID',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_skill PRIMARY KEY (id),
    CONSTRAINT uk_agent_skill_name UNIQUE (name),
    CONSTRAINT ck_agent_skill_status CHECK (status IN ('ENABLED', 'DISABLED')),
    CONSTRAINT ck_agent_skill_validation CHECK (validation_result IN ('VALID'))
);

COMMENT ON TABLE agent_skill IS 'Agent 声明式技能';
COMMENT ON COLUMN agent_skill.id IS '技能主键';
COMMENT ON COLUMN agent_skill.name IS '技能名称';
COMMENT ON COLUMN agent_skill.description IS '技能说明';
COMMENT ON COLUMN agent_skill.manifest IS '只包含提示词、知识库和注册工具引用的声明';
COMMENT ON COLUMN agent_skill.status IS '技能启停状态';
COMMENT ON COLUMN agent_skill.validation_result IS '技能声明校验结果';
COMMENT ON COLUMN agent_skill.created_at IS '创建时间';
COMMENT ON COLUMN agent_skill.updated_at IS '更新时间';

CREATE TABLE agent_draft_tool (
    agent_id BIGINT NOT NULL,
    tool_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_draft_tool PRIMARY KEY (agent_id, tool_id),
    CONSTRAINT fk_agent_draft_tool_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_draft_tool_tool
        FOREIGN KEY (tool_id) REFERENCES agent_tool (id) ON DELETE RESTRICT
);

COMMENT ON TABLE agent_draft_tool IS 'Agent 草稿绑定的工具';
COMMENT ON COLUMN agent_draft_tool.agent_id IS 'Agent 主键';
COMMENT ON COLUMN agent_draft_tool.tool_id IS '工具主键';
COMMENT ON COLUMN agent_draft_tool.created_at IS '绑定创建时间';

CREATE TABLE agent_draft_skill (
    agent_id BIGINT NOT NULL,
    skill_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_draft_skill PRIMARY KEY (agent_id, skill_id),
    CONSTRAINT fk_agent_draft_skill_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_draft_skill_skill
        FOREIGN KEY (skill_id) REFERENCES agent_skill (id) ON DELETE RESTRICT
);

COMMENT ON TABLE agent_draft_skill IS 'Agent 草稿绑定的技能';
COMMENT ON COLUMN agent_draft_skill.agent_id IS 'Agent 主键';
COMMENT ON COLUMN agent_draft_skill.skill_id IS '技能主键';
COMMENT ON COLUMN agent_draft_skill.created_at IS '绑定创建时间';
