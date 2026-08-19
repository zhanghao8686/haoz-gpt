CREATE TABLE agent_conversation (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    agent_id BIGINT NOT NULL,
    workflow_source VARCHAR(16) NOT NULL,
    workflow_version BIGINT NOT NULL,
    session_id VARCHAR(128) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_conversation PRIMARY KEY (id),
    CONSTRAINT fk_agent_conversation_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT uk_agent_conversation_session
        UNIQUE (agent_id, workflow_source, workflow_version, session_id),
    CONSTRAINT ck_agent_conversation_source
        CHECK (workflow_source IN ('DRAFT', 'PUBLISHED')),
    CONSTRAINT ck_agent_conversation_version CHECK (workflow_version > 0)
);

COMMENT ON TABLE agent_conversation IS 'Agent 对话会话';
COMMENT ON COLUMN agent_conversation.id IS '对话会话主键';
COMMENT ON COLUMN agent_conversation.agent_id IS '所属 Agent 主键';
COMMENT ON COLUMN agent_conversation.workflow_source IS '工作流来源';
COMMENT ON COLUMN agent_conversation.workflow_version IS '工作流或发布版本';
COMMENT ON COLUMN agent_conversation.session_id IS '调用方会话标识';
COMMENT ON COLUMN agent_conversation.created_at IS '创建时间';
COMMENT ON COLUMN agent_conversation.updated_at IS '最近消息时间';

CREATE TABLE agent_message (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    conversation_id BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL,
    content TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_message PRIMARY KEY (id),
    CONSTRAINT fk_agent_message_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id) ON DELETE CASCADE,
    CONSTRAINT ck_agent_message_role CHECK (role IN ('USER', 'ASSISTANT')),
    CONSTRAINT ck_agent_message_content CHECK (LENGTH(content) BETWEEN 1 AND 20000)
);

CREATE INDEX idx_agent_message_conversation_created
    ON agent_message (conversation_id, id DESC);

COMMENT ON TABLE agent_message IS 'Agent 对话消息';
COMMENT ON COLUMN agent_message.id IS '对话消息主键';
COMMENT ON COLUMN agent_message.conversation_id IS '所属对话会话主键';
COMMENT ON COLUMN agent_message.role IS '消息角色';
COMMENT ON COLUMN agent_message.content IS '消息正文';
COMMENT ON COLUMN agent_message.created_at IS '创建时间';
