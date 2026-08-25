ALTER TABLE agent_definition
    ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN avatar_storage_type VARCHAR(16),
    ADD COLUMN avatar_bucket VARCHAR(128),
    ADD COLUMN avatar_object_key VARCHAR(512),
    ADD CONSTRAINT ck_agent_definition_avatar CHECK (
        (
            avatar_storage_type IS NULL
            AND avatar_bucket IS NULL
            AND avatar_object_key IS NULL
        )
        OR
        (
            avatar_storage_type = 'MINIO'
            AND LENGTH(BTRIM(avatar_bucket)) > 0
            AND LENGTH(BTRIM(avatar_object_key)) > 0
        )
    );

COMMENT ON COLUMN agent_definition.enabled IS 'Agent 是否允许创建新运行';
COMMENT ON COLUMN agent_definition.avatar_storage_type IS '头像对象存储类型';
COMMENT ON COLUMN agent_definition.avatar_bucket IS '头像对象存储桶';
COMMENT ON COLUMN agent_definition.avatar_object_key IS '头像对象键';
COMMENT ON CONSTRAINT ck_agent_definition_avatar ON agent_definition
    IS '限制头像存储字段必须同时为空或组成完整的 MinIO 对象引用';

CREATE INDEX idx_agent_definition_management
    ON agent_definition (status, enabled, agent_type, updated_at DESC, id DESC);

CREATE INDEX idx_agent_definition_name_trgm
    ON agent_definition USING GIST (name gist_trgm_ops);

COMMENT ON INDEX idx_agent_definition_management
    IS '按归档、启停、类型和更新时间分页查询 Agent';
COMMENT ON INDEX idx_agent_definition_name_trgm
    IS '按名称相似度检索 Agent';

ALTER TABLE agent_conversation_draft
    ADD COLUMN temperature NUMERIC(4, 3) NOT NULL DEFAULT 0.300,
    ADD COLUMN context_message_count INTEGER NOT NULL DEFAULT 6,
    ADD COLUMN top_k INTEGER,
    ADD COLUMN sort_strategy VARCHAR(24) NOT NULL DEFAULT 'SCORE',
    ADD COLUMN intent_routing_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN intent_model_config_id BIGINT,
    ADD COLUMN fallback_policy VARCHAR(24) NOT NULL DEFAULT 'KNOWLEDGE_FIRST',
    ADD COLUMN fallback_message TEXT,
    ADD CONSTRAINT fk_agent_conversation_draft_intent_model
        FOREIGN KEY (intent_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_agent_conversation_draft_temperature
        CHECK (temperature BETWEEN 0 AND 2),
    ADD CONSTRAINT ck_agent_conversation_draft_context_count
        CHECK (context_message_count BETWEEN 0 AND 100),
    ADD CONSTRAINT ck_agent_conversation_draft_top_k
        CHECK (top_k IS NULL OR top_k BETWEEN 1 AND 100),
    ADD CONSTRAINT ck_agent_conversation_draft_sort
        CHECK (sort_strategy IN ('SCORE', 'PRIORITY_WEIGHTED')),
    ADD CONSTRAINT ck_agent_conversation_draft_fallback
        CHECK (fallback_policy IN (
            'STRICT_KNOWLEDGE', 'KNOWLEDGE_FIRST', 'MODEL_FALLBACK'
        ));

COMMENT ON COLUMN agent_conversation_draft.temperature IS '模型生成温度';
COMMENT ON COLUMN agent_conversation_draft.context_message_count IS '携带的最近消息数量';
COMMENT ON COLUMN agent_conversation_draft.top_k IS '最终检索结果数量上限';
COMMENT ON COLUMN agent_conversation_draft.sort_strategy IS '多知识库最终排序策略';
COMMENT ON COLUMN agent_conversation_draft.intent_routing_enabled IS '是否启用意图路由';
COMMENT ON COLUMN agent_conversation_draft.intent_model_config_id IS '意图识别模型配置主键';
COMMENT ON COLUMN agent_conversation_draft.fallback_policy IS '知识未命中兜底策略';
COMMENT ON COLUMN agent_conversation_draft.fallback_message IS '严格拒答或兜底话术';
COMMENT ON CONSTRAINT fk_agent_conversation_draft_intent_model
    ON agent_conversation_draft IS '意图识别使用的平台模型配置';
COMMENT ON CONSTRAINT ck_agent_conversation_draft_temperature
    ON agent_conversation_draft IS '限制模型生成温度范围';
COMMENT ON CONSTRAINT ck_agent_conversation_draft_context_count
    ON agent_conversation_draft IS '限制对话上下文消息数量';
COMMENT ON CONSTRAINT ck_agent_conversation_draft_top_k
    ON agent_conversation_draft IS '限制最终检索数量上限';
COMMENT ON CONSTRAINT ck_agent_conversation_draft_sort
    ON agent_conversation_draft IS '限制多知识库排序策略';
COMMENT ON CONSTRAINT ck_agent_conversation_draft_fallback
    ON agent_conversation_draft IS '限制知识未命中兜底策略';

ALTER TABLE agent_draft_knowledge_base
    ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN weight NUMERIC(8, 4) NOT NULL DEFAULT 1.0000,
    ADD COLUMN priority INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN filter_expression JSONB NOT NULL DEFAULT '{}'::JSONB,
    ADD CONSTRAINT ck_agent_draft_knowledge_weight
        CHECK (weight > 0 AND weight <= 100),
    ADD CONSTRAINT ck_agent_draft_knowledge_filter
        CHECK (jsonb_typeof(filter_expression) = 'object');

COMMENT ON COLUMN agent_draft_knowledge_base.enabled IS '知识库绑定是否启用';
COMMENT ON COLUMN agent_draft_knowledge_base.weight IS '多知识库融合权重';
COMMENT ON COLUMN agent_draft_knowledge_base.priority IS '多知识库优先级';
COMMENT ON COLUMN agent_draft_knowledge_base.filter_expression IS '知识过滤条件';
COMMENT ON CONSTRAINT ck_agent_draft_knowledge_weight ON agent_draft_knowledge_base
    IS '限制多知识库融合权重范围';
COMMENT ON CONSTRAINT ck_agent_draft_knowledge_filter ON agent_draft_knowledge_base
    IS '限制知识过滤条件必须是 JSON 对象';

CREATE INDEX idx_agent_draft_knowledge_active
    ON agent_draft_knowledge_base (
        agent_id, enabled, priority DESC, knowledge_base_id
    );

COMMENT ON INDEX idx_agent_draft_knowledge_active
    IS '按 Agent 读取启用的知识库绑定';

CREATE TABLE agent_intent_route (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    agent_id BIGINT NOT NULL,
    intent_code VARCHAR(64) NOT NULL,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    recognition_mode VARCHAR(16) NOT NULL DEFAULT 'RULE',
    recognition_config JSONB NOT NULL DEFAULT '{}'::JSONB,
    target_type VARCHAR(32) NOT NULL,
    target_config JSONB NOT NULL DEFAULT '{}'::JSONB,
    priority INTEGER NOT NULL DEFAULT 0,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    default_route BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_intent_route PRIMARY KEY (id),
    CONSTRAINT fk_agent_intent_route_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE CASCADE,
    CONSTRAINT uk_agent_intent_route_code UNIQUE (agent_id, intent_code),
    CONSTRAINT ck_agent_intent_route_mode
        CHECK (recognition_mode IN ('RULE', 'MODEL', 'HYBRID')),
    CONSTRAINT ck_agent_intent_route_target CHECK (
        target_type IN (
            'KNOWLEDGE_QA',
            'SMALL_TALK',
            'BUSINESS_CONSULT',
            'HUMAN_SERVICE',
            'REFUSAL',
            'SAFETY_SENSITIVE',
            'PROCESS_HANDLING'
        )
    ),
    CONSTRAINT ck_agent_intent_route_recognition_config
        CHECK (jsonb_typeof(recognition_config) = 'object'),
    CONSTRAINT ck_agent_intent_route_target_config
        CHECK (jsonb_typeof(target_config) = 'object')
);

CREATE UNIQUE INDEX uk_agent_intent_route_default
    ON agent_intent_route (agent_id)
    WHERE default_route AND enabled;

CREATE INDEX idx_agent_intent_route_active
    ON agent_intent_route (agent_id, enabled, priority DESC, id);

COMMENT ON TABLE agent_intent_route IS 'Agent 意图识别和目标路由草稿';
COMMENT ON COLUMN agent_intent_route.id IS '意图路由主键';
COMMENT ON COLUMN agent_intent_route.agent_id IS '所属 Agent 主键';
COMMENT ON COLUMN agent_intent_route.intent_code IS 'Agent 内稳定意图编码';
COMMENT ON COLUMN agent_intent_route.name IS '意图名称';
COMMENT ON COLUMN agent_intent_route.description IS '意图说明';
COMMENT ON COLUMN agent_intent_route.recognition_mode IS '意图识别方式';
COMMENT ON COLUMN agent_intent_route.recognition_config IS '意图识别规则配置';
COMMENT ON COLUMN agent_intent_route.target_type IS '路由目标类型';
COMMENT ON COLUMN agent_intent_route.target_config IS '路由目标配置';
COMMENT ON COLUMN agent_intent_route.priority IS '路由优先级';
COMMENT ON COLUMN agent_intent_route.enabled IS '意图路由是否启用';
COMMENT ON COLUMN agent_intent_route.default_route IS '是否作为无匹配默认路由';
COMMENT ON COLUMN agent_intent_route.created_at IS '创建时间';
COMMENT ON COLUMN agent_intent_route.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_agent_intent_route_agent ON agent_intent_route
    IS '意图路由所属 Agent';
COMMENT ON CONSTRAINT uk_agent_intent_route_code ON agent_intent_route
    IS '限制同一 Agent 的意图编码唯一';
COMMENT ON CONSTRAINT ck_agent_intent_route_mode ON agent_intent_route
    IS '限制意图识别方式';
COMMENT ON CONSTRAINT ck_agent_intent_route_target ON agent_intent_route
    IS '限制意图路由目标类型';
COMMENT ON CONSTRAINT ck_agent_intent_route_recognition_config ON agent_intent_route
    IS '限制意图识别配置必须是 JSON 对象';
COMMENT ON CONSTRAINT ck_agent_intent_route_target_config ON agent_intent_route
    IS '限制路由目标配置必须是 JSON 对象';
COMMENT ON INDEX uk_agent_intent_route_default
    IS '限制同一 Agent 只能有一个启用的默认意图路由';
COMMENT ON INDEX idx_agent_intent_route_active
    IS '按 Agent 和优先级读取启用的意图路由';

ALTER TABLE agent_tool
    DROP CONSTRAINT ck_agent_tool_type,
    ALTER COLUMN http_method DROP NOT NULL,
    ALTER COLUMN url_template DROP NOT NULL,
    ALTER COLUMN allowed_hosts DROP NOT NULL,
    ADD COLUMN builtin_code VARCHAR(64),
    ADD COLUMN business_api_code VARCHAR(100),
    ADD COLUMN config_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    ADD COLUMN risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW',
    ADD COLUMN default_confirmation_policy VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD CONSTRAINT ck_agent_tool_type
        CHECK (tool_type IN ('BUILTIN', 'HTTP', 'BUSINESS_API')),
    ADD CONSTRAINT ck_agent_tool_type_config CHECK (
        (
            tool_type = 'HTTP'
            AND http_method IS NOT NULL
            AND url_template IS NOT NULL
            AND allowed_hosts IS NOT NULL
            AND jsonb_typeof(allowed_hosts) = 'array'
            AND builtin_code IS NULL
            AND business_api_code IS NULL
        )
        OR
        (
            tool_type = 'BUILTIN'
            AND builtin_code IS NOT NULL
            AND LENGTH(BTRIM(builtin_code)) > 0
            AND http_method IS NULL
            AND url_template IS NULL
            AND allowed_hosts IS NULL
            AND business_api_code IS NULL
        )
        OR
        (
            tool_type = 'BUSINESS_API'
            AND business_api_code IS NOT NULL
            AND LENGTH(BTRIM(business_api_code)) > 0
            AND http_method IS NULL
            AND url_template IS NULL
            AND allowed_hosts IS NULL
            AND builtin_code IS NULL
        )
    ),
    ADD CONSTRAINT ck_agent_tool_config_json
        CHECK (jsonb_typeof(config_json) = 'object'),
    ADD CONSTRAINT ck_agent_tool_risk_level
        CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    ADD CONSTRAINT ck_agent_tool_confirmation_policy
        CHECK (default_confirmation_policy IN ('NONE', 'EACH_CALL'));

COMMENT ON COLUMN agent_tool.tool_type IS '工具类型';
COMMENT ON COLUMN agent_tool.builtin_code IS '内置工具编码';
COMMENT ON COLUMN agent_tool.business_api_code IS '业务 API 工具编码';
COMMENT ON COLUMN agent_tool.config_json IS '工具非敏感类型配置';
COMMENT ON COLUMN agent_tool.risk_level IS '工具默认风险等级';
COMMENT ON COLUMN agent_tool.default_confirmation_policy IS '工具默认人工确认策略';
COMMENT ON CONSTRAINT ck_agent_tool_type ON agent_tool IS '限制平台工具类型';
COMMENT ON CONSTRAINT ck_agent_tool_type_config ON agent_tool
    IS '限制各工具类型只能保存对应的必填配置';
COMMENT ON CONSTRAINT ck_agent_tool_config_json ON agent_tool
    IS '限制工具类型配置必须是 JSON 对象';
COMMENT ON CONSTRAINT ck_agent_tool_risk_level ON agent_tool
    IS '限制工具风险等级';
COMMENT ON CONSTRAINT ck_agent_tool_confirmation_policy ON agent_tool
    IS '限制工具默认人工确认策略';

CREATE UNIQUE INDEX uk_agent_tool_builtin_code
    ON agent_tool (builtin_code)
    WHERE tool_type = 'BUILTIN';

CREATE UNIQUE INDEX uk_agent_tool_business_api_code
    ON agent_tool (business_api_code)
    WHERE tool_type = 'BUSINESS_API';

COMMENT ON INDEX uk_agent_tool_builtin_code IS '限制内置工具注册编码唯一';
COMMENT ON INDEX uk_agent_tool_business_api_code IS '限制业务 API 工具注册编码唯一';

ALTER TABLE agent_draft_tool
    ADD COLUMN confirmation_policy VARCHAR(16) NOT NULL DEFAULT 'INHERIT',
    ADD COLUMN tool_order INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_agent_draft_tool_confirmation_policy
        CHECK (confirmation_policy IN ('INHERIT', 'NONE', 'EACH_CALL'));

COMMENT ON COLUMN agent_draft_tool.confirmation_policy IS 'Agent 工具人工确认策略';
COMMENT ON COLUMN agent_draft_tool.tool_order IS '工具展示和模型声明顺序';
COMMENT ON CONSTRAINT ck_agent_draft_tool_confirmation_policy ON agent_draft_tool
    IS '限制 Agent 工具人工确认策略';

CREATE INDEX idx_agent_draft_tool_order
    ON agent_draft_tool (agent_id, tool_order, tool_id);

COMMENT ON INDEX idx_agent_draft_tool_order
    IS '按 Agent 和声明顺序读取绑定工具';

ALTER TABLE agent_run
    ADD COLUMN trace_id VARCHAR(64),
    ADD COLUMN intent_code VARCHAR(64),
    ADD COLUMN intent_method VARCHAR(16),
    ADD COLUMN route_target VARCHAR(32),
    ADD COLUMN knowledge_hit BOOLEAN,
    ADD COLUMN fallback_applied BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN model_call_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN cancel_requested_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN cancelled_by_user_id BIGINT,
    ADD CONSTRAINT fk_agent_run_cancelled_user
        FOREIGN KEY (cancelled_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_agent_run_intent_method
        CHECK (intent_method IS NULL OR intent_method IN ('RULE', 'MODEL', 'HYBRID', 'DEFAULT')),
    ADD CONSTRAINT ck_agent_run_route_target CHECK (
        route_target IS NULL
        OR route_target IN (
            'KNOWLEDGE_QA',
            'SMALL_TALK',
            'BUSINESS_CONSULT',
            'HUMAN_SERVICE',
            'REFUSAL',
            'SAFETY_SENSITIVE',
            'PROCESS_HANDLING'
        )
    ),
    ADD CONSTRAINT ck_agent_run_model_call_count CHECK (model_call_count >= 0),
    ADD CONSTRAINT ck_agent_run_cancel_request CHECK (
        cancelled_by_user_id IS NULL OR cancel_requested_at IS NOT NULL
    );

COMMENT ON COLUMN agent_run.trace_id IS 'Trace 标识';
COMMENT ON COLUMN agent_run.intent_code IS '最终意图编码';
COMMENT ON COLUMN agent_run.intent_method IS '最终意图识别方式';
COMMENT ON COLUMN agent_run.route_target IS '最终路由目标';
COMMENT ON COLUMN agent_run.knowledge_hit IS '是否存在有效知识命中';
COMMENT ON COLUMN agent_run.fallback_applied IS '是否执行知识未命中兜底';
COMMENT ON COLUMN agent_run.model_call_count IS '本次模型调用数量';
COMMENT ON COLUMN agent_run.cancel_requested_at IS '取消请求时间';
COMMENT ON COLUMN agent_run.cancelled_by_user_id IS '管理员取消人主键';
COMMENT ON CONSTRAINT fk_agent_run_cancelled_user ON agent_run
    IS '运行取消人，用户删除后保留取消时间审计';
COMMENT ON CONSTRAINT ck_agent_run_intent_method ON agent_run
    IS '限制最终意图识别方式';
COMMENT ON CONSTRAINT ck_agent_run_route_target ON agent_run
    IS '限制最终路由目标类型';
COMMENT ON CONSTRAINT ck_agent_run_model_call_count ON agent_run
    IS '限制模型调用数量不能为负数';
COMMENT ON CONSTRAINT ck_agent_run_cancel_request ON agent_run
    IS '限制记录取消人时必须同时记录取消时间';

CREATE INDEX idx_agent_run_trace
    ON agent_run (trace_id)
    WHERE trace_id IS NOT NULL;

CREATE INDEX idx_agent_run_status_started
    ON agent_run (status, started_at DESC, id DESC);

COMMENT ON INDEX idx_agent_run_trace IS '按 Trace 标识排查 Agent 运行';
COMMENT ON INDEX idx_agent_run_status_started IS '按状态和开始时间查询 Agent 运行';

ALTER TABLE agent_run_node
    DROP CONSTRAINT ck_agent_run_node_type,
    ADD CONSTRAINT ck_agent_run_node_type CHECK (
        node_type IN (
            'START',
            'LLM',
            'KNOWLEDGE',
            'CONDITION',
            'HTTP_TOOL',
            'END',
            'INTENT',
            'TOOL',
            'TOOL_CONFIRMATION',
            'HANDOFF'
        )
    ),
    ADD CONSTRAINT uk_agent_run_node_id_run UNIQUE (id, run_id);

COMMENT ON CONSTRAINT ck_agent_run_node_type ON agent_run_node
    IS '限制工作流和对话执行节点类型';
COMMENT ON CONSTRAINT uk_agent_run_node_id_run ON agent_run_node
    IS '为运行事实和节点事实建立一致性引用';

CREATE TABLE agent_tool_call (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    run_id BIGINT NOT NULL,
    run_node_id BIGINT,
    conversation_id BIGINT,
    tool_id BIGINT NOT NULL,
    call_sequence INTEGER NOT NULL,
    request_id VARCHAR(64),
    trace_id VARCHAR(64),
    call_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    confirmation_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUIRED',
    security_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    risk_level VARCHAR(16) NOT NULL DEFAULT 'LOW',
    http_status INTEGER,
    request_summary JSONB NOT NULL DEFAULT '{}'::JSONB,
    response_summary JSONB,
    error_type VARCHAR(64),
    error_summary VARCHAR(512),
    confirmation_token_digest CHAR(64),
    confirmation_expires_at TIMESTAMP WITH TIME ZONE,
    confirmed_by_user_id BIGINT,
    confirmed_at TIMESTAMP WITH TIME ZONE,
    started_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    duration_ms BIGINT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_tool_call PRIMARY KEY (id),
    CONSTRAINT fk_agent_tool_call_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_tool_call_node
        FOREIGN KEY (run_node_id, run_id)
        REFERENCES agent_run_node (id, run_id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_tool_call_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_tool_call_tool
        FOREIGN KEY (tool_id) REFERENCES agent_tool (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_tool_call_confirmed_user
        FOREIGN KEY (confirmed_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT uk_agent_tool_call_sequence UNIQUE (run_id, call_sequence),
    CONSTRAINT ck_agent_tool_call_sequence CHECK (call_sequence > 0),
    CONSTRAINT ck_agent_tool_call_status CHECK (
        call_status IN (
            'PENDING',
            'WAITING_CONFIRMATION',
            'RUNNING',
            'SUCCEEDED',
            'FAILED',
            'REJECTED',
            'EXPIRED',
            'CANCELLED'
        )
    ),
    CONSTRAINT ck_agent_tool_call_confirmation_status CHECK (
        confirmation_status IN (
            'NOT_REQUIRED', 'PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED'
        )
    ),
    CONSTRAINT ck_agent_tool_call_security_status
        CHECK (security_status IN ('PENDING', 'ALLOWED', 'BLOCKED')),
    CONSTRAINT ck_agent_tool_call_risk_level
        CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH')),
    CONSTRAINT ck_agent_tool_call_http_status
        CHECK (http_status IS NULL OR http_status BETWEEN 100 AND 599),
    CONSTRAINT ck_agent_tool_call_request_summary
        CHECK (jsonb_typeof(request_summary) = 'object'),
    CONSTRAINT ck_agent_tool_call_response_summary
        CHECK (response_summary IS NULL OR jsonb_typeof(response_summary) = 'object'),
    CONSTRAINT ck_agent_tool_call_duration
        CHECK (duration_ms IS NULL OR duration_ms >= 0),
    CONSTRAINT ck_agent_tool_call_confirmation_user CHECK (
        confirmed_by_user_id IS NULL OR confirmed_at IS NOT NULL
    )
);

CREATE UNIQUE INDEX uk_agent_tool_call_confirmation_digest
    ON agent_tool_call (confirmation_token_digest)
    WHERE confirmation_token_digest IS NOT NULL;

CREATE INDEX idx_agent_tool_call_tool_time
    ON agent_tool_call (tool_id, created_at DESC, id DESC);

CREATE INDEX idx_agent_tool_call_audit
    ON agent_tool_call (call_status, security_status, created_at DESC, id DESC);

COMMENT ON TABLE agent_tool_call IS 'Agent 工具确认、执行和审计事实';
COMMENT ON COLUMN agent_tool_call.id IS '工具调用主键';
COMMENT ON COLUMN agent_tool_call.run_id IS '所属运行主键';
COMMENT ON COLUMN agent_tool_call.run_node_id IS '所属节点执行主键';
COMMENT ON COLUMN agent_tool_call.conversation_id IS '所属会话主键';
COMMENT ON COLUMN agent_tool_call.tool_id IS '工具主键';
COMMENT ON COLUMN agent_tool_call.call_sequence IS '运行内工具调用序号';
COMMENT ON COLUMN agent_tool_call.request_id IS '请求标识';
COMMENT ON COLUMN agent_tool_call.trace_id IS 'Trace 标识';
COMMENT ON COLUMN agent_tool_call.call_status IS '工具调用状态';
COMMENT ON COLUMN agent_tool_call.confirmation_status IS '人工确认状态';
COMMENT ON COLUMN agent_tool_call.security_status IS '工具安全检查状态';
COMMENT ON COLUMN agent_tool_call.risk_level IS '本次工具调用风险等级';
COMMENT ON COLUMN agent_tool_call.http_status IS '外部 HTTP 响应状态码';
COMMENT ON COLUMN agent_tool_call.request_summary IS '已脱敏的工具请求摘要';
COMMENT ON COLUMN agent_tool_call.response_summary IS '已脱敏的工具响应摘要';
COMMENT ON COLUMN agent_tool_call.error_type IS '稳定错误类型';
COMMENT ON COLUMN agent_tool_call.error_summary IS '已脱敏错误摘要';
COMMENT ON COLUMN agent_tool_call.confirmation_token_digest IS '一次性确认凭证摘要';
COMMENT ON COLUMN agent_tool_call.confirmation_expires_at IS '人工确认截止时间';
COMMENT ON COLUMN agent_tool_call.confirmed_by_user_id IS '管理员确认人主键';
COMMENT ON COLUMN agent_tool_call.confirmed_at IS '人工确认时间';
COMMENT ON COLUMN agent_tool_call.started_at IS '工具执行开始时间';
COMMENT ON COLUMN agent_tool_call.completed_at IS '工具调用终止时间';
COMMENT ON COLUMN agent_tool_call.duration_ms IS '工具执行耗时毫秒数';
COMMENT ON COLUMN agent_tool_call.created_at IS '创建时间';
COMMENT ON CONSTRAINT fk_agent_tool_call_run ON agent_tool_call
    IS '工具调用所属运行';
COMMENT ON CONSTRAINT fk_agent_tool_call_node ON agent_tool_call
    IS '工具调用节点必须属于同一运行';
COMMENT ON CONSTRAINT fk_agent_tool_call_conversation ON agent_tool_call
    IS '工具调用所属会话';
COMMENT ON CONSTRAINT fk_agent_tool_call_tool ON agent_tool_call
    IS '工具调用引用的平台工具';
COMMENT ON CONSTRAINT fk_agent_tool_call_confirmed_user ON agent_tool_call
    IS '工具调用人工确认人';
COMMENT ON CONSTRAINT uk_agent_tool_call_sequence ON agent_tool_call
    IS '限制同一运行的工具调用序号唯一';
COMMENT ON CONSTRAINT ck_agent_tool_call_status ON agent_tool_call
    IS '限制工具调用状态';
COMMENT ON CONSTRAINT ck_agent_tool_call_confirmation_status ON agent_tool_call
    IS '限制人工确认状态';
COMMENT ON CONSTRAINT ck_agent_tool_call_security_status ON agent_tool_call
    IS '限制工具安全检查状态';
COMMENT ON INDEX uk_agent_tool_call_confirmation_digest
    IS '限制一次性人工确认凭证摘要唯一';
COMMENT ON INDEX idx_agent_tool_call_tool_time
    IS '按工具和时间查询调用记录';
COMMENT ON INDEX idx_agent_tool_call_audit
    IS '按调用和安全状态查询工具审计';

CREATE TABLE agent_run_knowledge_usage (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    run_id BIGINT NOT NULL,
    run_node_id BIGINT NOT NULL,
    knowledge_base_id BIGINT NOT NULL,
    retrieved_count INTEGER NOT NULL DEFAULT 0,
    hit_count INTEGER NOT NULL DEFAULT 0,
    citation_count INTEGER NOT NULL DEFAULT 0,
    maximum_score NUMERIC(8, 6),
    score_type VARCHAR(16),
    used_in_answer BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_run_knowledge_usage PRIMARY KEY (id),
    CONSTRAINT fk_agent_run_knowledge_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_run_knowledge_node
        FOREIGN KEY (run_node_id, run_id)
        REFERENCES agent_run_node (id, run_id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_run_knowledge_base
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE RESTRICT,
    CONSTRAINT uk_agent_run_knowledge UNIQUE (run_node_id, knowledge_base_id),
    CONSTRAINT ck_agent_run_knowledge_counts CHECK (
        retrieved_count >= 0 AND hit_count >= 0 AND citation_count >= 0
    ),
    CONSTRAINT ck_agent_run_knowledge_score_type CHECK (
        score_type IS NULL OR score_type IN ('SEMANTIC', 'KEYWORD', 'RRF', 'RERANK')
    )
);

CREATE INDEX idx_agent_run_knowledge_base
    ON agent_run_knowledge_usage (knowledge_base_id, created_at DESC, run_id);

COMMENT ON TABLE agent_run_knowledge_usage IS 'Agent 运行的知识库召回、命中和引用事实';
COMMENT ON COLUMN agent_run_knowledge_usage.id IS '知识使用主键';
COMMENT ON COLUMN agent_run_knowledge_usage.run_id IS '所属运行主键';
COMMENT ON COLUMN agent_run_knowledge_usage.run_node_id IS '知识节点执行主键';
COMMENT ON COLUMN agent_run_knowledge_usage.knowledge_base_id IS '知识库主键';
COMMENT ON COLUMN agent_run_knowledge_usage.retrieved_count IS '召回候选数量';
COMMENT ON COLUMN agent_run_knowledge_usage.hit_count IS '阈值和重排后命中数量';
COMMENT ON COLUMN agent_run_knowledge_usage.citation_count IS '最终引用数量';
COMMENT ON COLUMN agent_run_knowledge_usage.maximum_score IS '当前最终分数类型的最高分';
COMMENT ON COLUMN agent_run_knowledge_usage.score_type IS '知识检索分数类型';
COMMENT ON COLUMN agent_run_knowledge_usage.used_in_answer IS '是否进入最终回答上下文';
COMMENT ON COLUMN agent_run_knowledge_usage.created_at IS '创建时间';
COMMENT ON CONSTRAINT fk_agent_run_knowledge_run ON agent_run_knowledge_usage
    IS '知识使用事实所属运行';
COMMENT ON CONSTRAINT fk_agent_run_knowledge_node ON agent_run_knowledge_usage
    IS '知识使用节点必须属于同一运行';
COMMENT ON CONSTRAINT fk_agent_run_knowledge_base ON agent_run_knowledge_usage
    IS '知识使用事实引用的知识库';
COMMENT ON CONSTRAINT uk_agent_run_knowledge ON agent_run_knowledge_usage
    IS '限制同一知识节点对同一知识库只记录一次';
COMMENT ON CONSTRAINT ck_agent_run_knowledge_counts ON agent_run_knowledge_usage
    IS '限制知识召回、命中和引用数量不能为负数';
COMMENT ON CONSTRAINT ck_agent_run_knowledge_score_type ON agent_run_knowledge_usage
    IS '限制知识检索分数类型';
COMMENT ON INDEX idx_agent_run_knowledge_base
    IS '按知识库和时间统计运行使用事实';

ALTER TABLE agent_publication
    DROP CONSTRAINT ck_agent_publication_version,
    ADD CONSTRAINT ck_agent_publication_version CHECK (
        version_no > 0
        AND draft_workflow_version > 0
        AND schema_version IN (1, 2)
    );

COMMENT ON COLUMN agent_publication.schema_version IS 'Agent 发布快照结构版本';
COMMENT ON CONSTRAINT ck_agent_publication_version ON agent_publication
    IS '限制发布版本、草稿版本为正数并允许发布快照结构版本一和二';
