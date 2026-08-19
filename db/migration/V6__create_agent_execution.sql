CREATE TABLE agent_run (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    agent_id BIGINT NOT NULL,
    workflow_source VARCHAR(16) NOT NULL,
    workflow_version BIGINT NOT NULL,
    request_id VARCHAR(64),
    session_id VARCHAR(128),
    input_summary JSONB NOT NULL DEFAULT '{}'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    failed_node_id VARCHAR(100),
    final_output TEXT,
    error_type VARCHAR(64),
    error_summary VARCHAR(512),
    started_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP WITH TIME ZONE,
    duration_ms BIGINT,
    CONSTRAINT pk_agent_run PRIMARY KEY (id),
    CONSTRAINT fk_agent_run_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_run_source CHECK (workflow_source IN ('DRAFT', 'PUBLISHED')),
    CONSTRAINT ck_agent_run_version CHECK (workflow_version > 0),
    CONSTRAINT ck_agent_run_status
        CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_agent_run_duration CHECK (duration_ms IS NULL OR duration_ms >= 0),
    CONSTRAINT ck_agent_run_failure CHECK (
        (status IN ('RUNNING', 'SUCCEEDED')
            AND error_type IS NULL
            AND error_summary IS NULL)
        OR status IN ('FAILED', 'CANCELLED')
    )
);

CREATE INDEX idx_agent_run_agent_started
    ON agent_run (agent_id, started_at DESC);

COMMENT ON TABLE agent_run IS 'Agent 工作流运行记录';
COMMENT ON COLUMN agent_run.id IS '运行主键';
COMMENT ON COLUMN agent_run.agent_id IS '所属 Agent 主键';
COMMENT ON COLUMN agent_run.workflow_source IS '工作流来源';
COMMENT ON COLUMN agent_run.workflow_version IS '执行的工作流版本';
COMMENT ON COLUMN agent_run.request_id IS '请求标识';
COMMENT ON COLUMN agent_run.session_id IS '调用方会话标识';
COMMENT ON COLUMN agent_run.input_summary IS '已脱敏的运行输入摘要';
COMMENT ON COLUMN agent_run.status IS '运行状态';
COMMENT ON COLUMN agent_run.failed_node_id IS '失败节点标识';
COMMENT ON COLUMN agent_run.final_output IS '已脱敏的最终文本输出';
COMMENT ON COLUMN agent_run.error_type IS '稳定错误类型';
COMMENT ON COLUMN agent_run.error_summary IS '已脱敏错误摘要';
COMMENT ON COLUMN agent_run.started_at IS '运行开始时间';
COMMENT ON COLUMN agent_run.completed_at IS '运行完成时间';
COMMENT ON COLUMN agent_run.duration_ms IS '运行耗时毫秒数';

CREATE TABLE agent_run_node (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    run_id BIGINT NOT NULL,
    sequence_no INTEGER NOT NULL,
    node_id VARCHAR(100) NOT NULL,
    node_type VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    input_summary JSONB NOT NULL DEFAULT '{}'::JSONB,
    output_summary JSONB,
    error_type VARCHAR(64),
    error_summary VARCHAR(512),
    started_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP WITH TIME ZONE,
    duration_ms BIGINT,
    CONSTRAINT pk_agent_run_node PRIMARY KEY (id),
    CONSTRAINT fk_agent_run_node_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id) ON DELETE CASCADE,
    CONSTRAINT uk_agent_run_node_run_node UNIQUE (run_id, node_id),
    CONSTRAINT uk_agent_run_node_run_sequence UNIQUE (run_id, sequence_no),
    CONSTRAINT ck_agent_run_node_sequence CHECK (sequence_no > 0),
    CONSTRAINT ck_agent_run_node_type
        CHECK (node_type IN ('START', 'LLM', 'KNOWLEDGE', 'CONDITION', 'HTTP_TOOL', 'END')),
    CONSTRAINT ck_agent_run_node_status
        CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_agent_run_node_duration CHECK (duration_ms IS NULL OR duration_ms >= 0),
    CONSTRAINT ck_agent_run_node_failure CHECK (
        (status IN ('RUNNING', 'SUCCEEDED')
            AND error_type IS NULL
            AND error_summary IS NULL)
        OR status IN ('FAILED', 'CANCELLED')
    )
);

CREATE INDEX idx_agent_run_node_run_sequence
    ON agent_run_node (run_id, sequence_no);

COMMENT ON TABLE agent_run_node IS 'Agent 节点执行记录';
COMMENT ON COLUMN agent_run_node.id IS '节点执行主键';
COMMENT ON COLUMN agent_run_node.run_id IS '所属运行主键';
COMMENT ON COLUMN agent_run_node.sequence_no IS '节点实际执行顺序';
COMMENT ON COLUMN agent_run_node.node_id IS '工作流节点标识';
COMMENT ON COLUMN agent_run_node.node_type IS '工作流节点类型';
COMMENT ON COLUMN agent_run_node.status IS '节点执行状态';
COMMENT ON COLUMN agent_run_node.input_summary IS '已脱敏的节点输入摘要';
COMMENT ON COLUMN agent_run_node.output_summary IS '已脱敏的节点输出摘要';
COMMENT ON COLUMN agent_run_node.error_type IS '稳定错误类型';
COMMENT ON COLUMN agent_run_node.error_summary IS '已脱敏错误摘要';
COMMENT ON COLUMN agent_run_node.started_at IS '节点开始时间';
COMMENT ON COLUMN agent_run_node.completed_at IS '节点完成时间';
COMMENT ON COLUMN agent_run_node.duration_ms IS '节点耗时毫秒数';
