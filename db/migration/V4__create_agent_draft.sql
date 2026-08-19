CREATE TABLE agent_definition (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    model_config_id BIGINT NOT NULL,
    system_prompt TEXT NOT NULL,
    draft_version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_definition PRIMARY KEY (id),
    CONSTRAINT fk_agent_definition_model
        FOREIGN KEY (model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT uk_agent_definition_name UNIQUE (name),
    CONSTRAINT ck_agent_definition_status CHECK (status IN ('DRAFT', 'ARCHIVED')),
    CONSTRAINT ck_agent_definition_draft_version CHECK (draft_version >= 0)
);

COMMENT ON TABLE agent_definition IS 'Agent 草稿定义';
COMMENT ON COLUMN agent_definition.id IS 'Agent 主键';
COMMENT ON COLUMN agent_definition.name IS 'Agent 名称';
COMMENT ON COLUMN agent_definition.description IS 'Agent 说明';
COMMENT ON COLUMN agent_definition.status IS 'Agent 草稿状态';
COMMENT ON COLUMN agent_definition.model_config_id IS '默认对话模型配置主键';
COMMENT ON COLUMN agent_definition.system_prompt IS 'Agent 系统提示词';
COMMENT ON COLUMN agent_definition.draft_version IS '当前工作流草稿版本';
COMMENT ON COLUMN agent_definition.created_at IS '创建时间';
COMMENT ON COLUMN agent_definition.updated_at IS '更新时间';

CREATE TABLE agent_draft_knowledge_base (
    agent_id BIGINT NOT NULL,
    knowledge_base_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_draft_knowledge_base PRIMARY KEY (agent_id, knowledge_base_id),
    CONSTRAINT fk_agent_draft_knowledge_base_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_draft_knowledge_base_knowledge
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE RESTRICT
);

COMMENT ON TABLE agent_draft_knowledge_base IS 'Agent 草稿允许使用的知识库';
COMMENT ON COLUMN agent_draft_knowledge_base.agent_id IS 'Agent 主键';
COMMENT ON COLUMN agent_draft_knowledge_base.knowledge_base_id IS '知识库主键';
COMMENT ON COLUMN agent_draft_knowledge_base.created_at IS '关联创建时间';

CREATE TABLE agent_workflow_draft (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    agent_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    schema_version INTEGER NOT NULL,
    workflow_json JSONB NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_workflow_draft PRIMARY KEY (id),
    CONSTRAINT fk_agent_workflow_draft_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE CASCADE,
    CONSTRAINT uk_agent_workflow_draft_version UNIQUE (agent_id, version),
    CONSTRAINT ck_agent_workflow_draft_version CHECK (version > 0),
    CONSTRAINT ck_agent_workflow_draft_schema_version CHECK (schema_version = 1)
);

CREATE INDEX idx_agent_workflow_draft_latest
    ON agent_workflow_draft (agent_id, version DESC);

COMMENT ON TABLE agent_workflow_draft IS 'Agent 版本化工作流草稿';
COMMENT ON COLUMN agent_workflow_draft.id IS '工作流草稿主键';
COMMENT ON COLUMN agent_workflow_draft.agent_id IS '所属 Agent 主键';
COMMENT ON COLUMN agent_workflow_draft.version IS 'Agent 内递增草稿版本';
COMMENT ON COLUMN agent_workflow_draft.schema_version IS '工作流 JSON 结构版本';
COMMENT ON COLUMN agent_workflow_draft.workflow_json IS '工作流节点、位置、配置和连线 JSON';
COMMENT ON COLUMN agent_workflow_draft.created_at IS '草稿保存时间';
