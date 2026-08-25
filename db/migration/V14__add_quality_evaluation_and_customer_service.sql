CREATE TABLE agent_message_feedback (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    message_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    channel_id BIGINT,
    subject_key_hash CHAR(64) NOT NULL,
    feedback_type VARCHAR(16) NOT NULL,
    category VARCHAR(64),
    content VARCHAR(2000),
    handling_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    handling_note TEXT,
    optimization_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUIRED',
    optimization_note TEXT,
    handled_by_user_id BIGINT,
    handled_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_message_feedback PRIMARY KEY (id),
    CONSTRAINT fk_agent_message_feedback_message
        FOREIGN KEY (message_id) REFERENCES agent_message (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_message_feedback_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_message_feedback_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_message_feedback_channel
        FOREIGN KEY (channel_id) REFERENCES agent_channel (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_message_feedback_handler
        FOREIGN KEY (handled_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT uk_agent_message_feedback_subject
        UNIQUE (message_id, subject_key_hash),
    CONSTRAINT ck_agent_message_feedback_type
        CHECK (feedback_type IN ('LIKE', 'DISLIKE')),
    CONSTRAINT ck_agent_message_feedback_handling
        CHECK (handling_status IN ('PENDING', 'PROCESSING', 'RESOLVED', 'CLOSED')),
    CONSTRAINT ck_agent_message_feedback_optimization
        CHECK (
            optimization_status IN (
                'NOT_REQUIRED', 'PENDING', 'IN_PROGRESS', 'COMPLETED'
            )
        ),
    CONSTRAINT ck_agent_message_feedback_handler
        CHECK (handled_by_user_id IS NULL OR handled_at IS NOT NULL)
);

CREATE INDEX idx_agent_message_feedback_management
    ON agent_message_feedback (
        handling_status, feedback_type, updated_at DESC, id DESC
    );
CREATE INDEX idx_agent_message_feedback_agent
    ON agent_message_feedback (agent_id, created_at DESC, id DESC);
CREATE INDEX idx_agent_message_feedback_channel
    ON agent_message_feedback (channel_id, created_at DESC, id DESC);

COMMENT ON TABLE agent_message_feedback IS 'Agent 消息反馈和运营处理记录';
COMMENT ON COLUMN agent_message_feedback.id IS '消息反馈主键';
COMMENT ON COLUMN agent_message_feedback.message_id IS '被反馈的助手消息主键';
COMMENT ON COLUMN agent_message_feedback.conversation_id IS '所属会话主键';
COMMENT ON COLUMN agent_message_feedback.agent_id IS '所属 Agent 主键';
COMMENT ON COLUMN agent_message_feedback.channel_id IS '来源渠道主键';
COMMENT ON COLUMN agent_message_feedback.subject_key_hash IS '反馈主体不可逆哈希';
COMMENT ON COLUMN agent_message_feedback.feedback_type IS '反馈类型';
COMMENT ON COLUMN agent_message_feedback.category IS '反馈分类编码';
COMMENT ON COLUMN agent_message_feedback.content IS '用户补充内容';
COMMENT ON COLUMN agent_message_feedback.handling_status IS '反馈处理状态';
COMMENT ON COLUMN agent_message_feedback.handling_note IS '反馈处理备注';
COMMENT ON COLUMN agent_message_feedback.optimization_status IS '质量优化状态';
COMMENT ON COLUMN agent_message_feedback.optimization_note IS '质量优化备注';
COMMENT ON COLUMN agent_message_feedback.handled_by_user_id IS '最近处理管理员主键';
COMMENT ON COLUMN agent_message_feedback.handled_at IS '最近处理时间';
COMMENT ON COLUMN agent_message_feedback.created_at IS '首次反馈时间';
COMMENT ON COLUMN agent_message_feedback.updated_at IS '最近反馈或处理时间';
COMMENT ON CONSTRAINT fk_agent_message_feedback_message ON agent_message_feedback
    IS '反馈关联助手消息';
COMMENT ON CONSTRAINT fk_agent_message_feedback_conversation ON agent_message_feedback
    IS '反馈关联会话';
COMMENT ON CONSTRAINT fk_agent_message_feedback_agent ON agent_message_feedback
    IS '反馈关联 Agent';
COMMENT ON CONSTRAINT fk_agent_message_feedback_channel ON agent_message_feedback
    IS '反馈关联来源渠道';
COMMENT ON CONSTRAINT fk_agent_message_feedback_handler ON agent_message_feedback
    IS '反馈最近处理管理员';
COMMENT ON CONSTRAINT uk_agent_message_feedback_subject ON agent_message_feedback
    IS '同一主体对同一消息只保留一条当前反馈';
COMMENT ON CONSTRAINT ck_agent_message_feedback_type ON agent_message_feedback
    IS '限制反馈类型';
COMMENT ON CONSTRAINT ck_agent_message_feedback_handling ON agent_message_feedback
    IS '限制反馈处理状态';
COMMENT ON CONSTRAINT ck_agent_message_feedback_optimization ON agent_message_feedback
    IS '限制质量优化状态';
COMMENT ON CONSTRAINT ck_agent_message_feedback_handler ON agent_message_feedback
    IS '处理管理员存在时必须记录处理时间';
COMMENT ON INDEX idx_agent_message_feedback_management
    IS '按处理状态和反馈类型查询反馈';
COMMENT ON INDEX idx_agent_message_feedback_agent
    IS '按 Agent 和反馈时间统计反馈';
COMMENT ON INDEX idx_agent_message_feedback_channel
    IS '按渠道和反馈时间统计反馈';

CREATE TABLE agent_evaluation_dataset (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(1000),
    current_version BIGINT NOT NULL DEFAULT 1,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    created_by_user_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_evaluation_dataset PRIMARY KEY (id),
    CONSTRAINT fk_agent_evaluation_dataset_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_evaluation_dataset_version CHECK (current_version > 0),
    CONSTRAINT ck_agent_evaluation_dataset_status
        CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED'))
);

CREATE INDEX idx_agent_evaluation_dataset_status
    ON agent_evaluation_dataset (status, updated_at DESC, id DESC);

COMMENT ON TABLE agent_evaluation_dataset IS 'Agent 评测样本集';
COMMENT ON COLUMN agent_evaluation_dataset.id IS '评测样本集主键';
COMMENT ON COLUMN agent_evaluation_dataset.name IS '评测样本集名称';
COMMENT ON COLUMN agent_evaluation_dataset.description IS '评测样本集说明';
COMMENT ON COLUMN agent_evaluation_dataset.current_version IS '当前样本集版本';
COMMENT ON COLUMN agent_evaluation_dataset.status IS '样本集状态';
COMMENT ON COLUMN agent_evaluation_dataset.created_by_user_id IS '创建管理员主键';
COMMENT ON COLUMN agent_evaluation_dataset.created_at IS '创建时间';
COMMENT ON COLUMN agent_evaluation_dataset.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_agent_evaluation_dataset_creator ON agent_evaluation_dataset
    IS '样本集创建管理员';
COMMENT ON CONSTRAINT ck_agent_evaluation_dataset_version ON agent_evaluation_dataset
    IS '样本集版本必须为正数';
COMMENT ON CONSTRAINT ck_agent_evaluation_dataset_status ON agent_evaluation_dataset
    IS '限制样本集状态';
COMMENT ON INDEX idx_agent_evaluation_dataset_status
    IS '按状态和更新时间查询样本集';

CREATE TABLE agent_evaluation_sample (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    dataset_id BIGINT NOT NULL,
    question TEXT NOT NULL,
    expected_answer TEXT,
    knowledge_scope JSONB NOT NULL DEFAULT '{}'::JSONB,
    tags JSONB NOT NULL DEFAULT '[]'::JSONB,
    source_feedback_id BIGINT,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_evaluation_sample PRIMARY KEY (id),
    CONSTRAINT fk_agent_evaluation_sample_dataset
        FOREIGN KEY (dataset_id)
        REFERENCES agent_evaluation_dataset (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_evaluation_sample_feedback
        FOREIGN KEY (source_feedback_id)
        REFERENCES agent_message_feedback (id) ON DELETE SET NULL,
    CONSTRAINT ck_agent_evaluation_sample_question CHECK (BTRIM(question) <> ''),
    CONSTRAINT ck_agent_evaluation_sample_json
        CHECK (
            JSONB_TYPEOF(knowledge_scope) = 'object'
            AND JSONB_TYPEOF(tags) = 'array'
        )
);

CREATE INDEX idx_agent_evaluation_sample_dataset
    ON agent_evaluation_sample (dataset_id, enabled, id);

COMMENT ON TABLE agent_evaluation_sample IS 'Agent 当前可编辑评测样本';
COMMENT ON COLUMN agent_evaluation_sample.id IS '评测样本主键';
COMMENT ON COLUMN agent_evaluation_sample.dataset_id IS '所属评测样本集主键';
COMMENT ON COLUMN agent_evaluation_sample.question IS '评测问题';
COMMENT ON COLUMN agent_evaluation_sample.expected_answer IS '期望答案';
COMMENT ON COLUMN agent_evaluation_sample.knowledge_scope IS '知识库范围和过滤条件';
COMMENT ON COLUMN agent_evaluation_sample.tags IS '样本标签数组';
COMMENT ON COLUMN agent_evaluation_sample.source_feedback_id IS '来源反馈主键';
COMMENT ON COLUMN agent_evaluation_sample.enabled IS '是否参与后续评测';
COMMENT ON COLUMN agent_evaluation_sample.created_at IS '创建时间';
COMMENT ON COLUMN agent_evaluation_sample.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_agent_evaluation_sample_dataset ON agent_evaluation_sample
    IS '样本所属样本集';
COMMENT ON CONSTRAINT fk_agent_evaluation_sample_feedback ON agent_evaluation_sample
    IS '样本来源反馈';
COMMENT ON CONSTRAINT ck_agent_evaluation_sample_question ON agent_evaluation_sample
    IS '评测问题不能为空';
COMMENT ON CONSTRAINT ck_agent_evaluation_sample_json ON agent_evaluation_sample
    IS '限制样本知识范围和标签 JSON 类型';
COMMENT ON INDEX idx_agent_evaluation_sample_dataset
    IS '稳定读取样本集启用样本';

CREATE TABLE agent_evaluation_run (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    dataset_id BIGINT NOT NULL,
    dataset_version BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    publication_id BIGINT NOT NULL,
    evaluation_type VARCHAR(16) NOT NULL,
    evaluator_model_config_id BIGINT,
    evaluation_config JSONB NOT NULL DEFAULT '{}'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    total_count INTEGER NOT NULL DEFAULT 0,
    completed_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    aggregate_score NUMERIC(12,6),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMP WITH TIME ZONE,
    lease_until TIMESTAMP WITH TIME ZONE,
    worker_id VARCHAR(100),
    cancel_requested_at TIMESTAMP WITH TIME ZONE,
    cancelled_by_user_id BIGINT,
    error_summary VARCHAR(512),
    created_by_user_id BIGINT NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_evaluation_run PRIMARY KEY (id),
    CONSTRAINT fk_agent_evaluation_run_dataset
        FOREIGN KEY (dataset_id)
        REFERENCES agent_evaluation_dataset (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_evaluation_run_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_evaluation_run_publication
        FOREIGN KEY (publication_id)
        REFERENCES agent_publication (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_evaluation_run_model
        FOREIGN KEY (evaluator_model_config_id)
        REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_evaluation_run_cancelled_user
        FOREIGN KEY (cancelled_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_evaluation_run_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_evaluation_run_type
        CHECK (evaluation_type IN ('RULE', 'LLM', 'HUMAN')),
    CONSTRAINT ck_agent_evaluation_run_model CHECK (
        (evaluation_type = 'LLM' AND evaluator_model_config_id IS NOT NULL)
        OR (
            evaluation_type IN ('RULE', 'HUMAN')
            AND evaluator_model_config_id IS NULL
        )
    ),
    CONSTRAINT ck_agent_evaluation_run_config
        CHECK (JSONB_TYPEOF(evaluation_config) = 'object'),
    CONSTRAINT ck_agent_evaluation_run_status
        CHECK (
            status IN (
                'PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED'
            )
        ),
    CONSTRAINT ck_agent_evaluation_run_counts CHECK (
        total_count >= 0
        AND completed_count >= 0
        AND failed_count >= 0
        AND completed_count + failed_count <= total_count
    ),
    CONSTRAINT ck_agent_evaluation_run_attempt CHECK (attempt_count >= 0)
);

CREATE INDEX idx_agent_evaluation_run_claim
    ON agent_evaluation_run (status, available_at, lease_until, id);
CREATE INDEX idx_agent_evaluation_run_management
    ON agent_evaluation_run (agent_id, status, created_at DESC, id DESC);

COMMENT ON TABLE agent_evaluation_run IS 'Agent 批量评测运行任务';
COMMENT ON COLUMN agent_evaluation_run.id IS '评测运行主键';
COMMENT ON COLUMN agent_evaluation_run.dataset_id IS '评测样本集主键';
COMMENT ON COLUMN agent_evaluation_run.dataset_version IS '启动时固定的样本集版本';
COMMENT ON COLUMN agent_evaluation_run.agent_id IS '被评测 Agent 主键';
COMMENT ON COLUMN agent_evaluation_run.publication_id IS '固定发布版本主键';
COMMENT ON COLUMN agent_evaluation_run.evaluation_type IS '评测方式';
COMMENT ON COLUMN agent_evaluation_run.evaluator_model_config_id IS 'LLM 评测模型主键';
COMMENT ON COLUMN agent_evaluation_run.evaluation_config IS '版本化评测参数';
COMMENT ON COLUMN agent_evaluation_run.status IS '评测任务状态';
COMMENT ON COLUMN agent_evaluation_run.total_count IS '样本总数';
COMMENT ON COLUMN agent_evaluation_run.completed_count IS '已完成样本数';
COMMENT ON COLUMN agent_evaluation_run.failed_count IS '失败样本数';
COMMENT ON COLUMN agent_evaluation_run.aggregate_score IS '当前评测口径汇总分';
COMMENT ON COLUMN agent_evaluation_run.attempt_count IS '任务领取次数';
COMMENT ON COLUMN agent_evaluation_run.available_at IS '最早可领取时间';
COMMENT ON COLUMN agent_evaluation_run.claimed_at IS '最近领取时间';
COMMENT ON COLUMN agent_evaluation_run.lease_until IS '任务租约截止时间';
COMMENT ON COLUMN agent_evaluation_run.worker_id IS '工作线程标识';
COMMENT ON COLUMN agent_evaluation_run.cancel_requested_at IS '取消请求时间';
COMMENT ON COLUMN agent_evaluation_run.cancelled_by_user_id IS '取消管理员主键';
COMMENT ON COLUMN agent_evaluation_run.error_summary IS '脱敏失败摘要';
COMMENT ON COLUMN agent_evaluation_run.created_by_user_id IS '发起管理员主键';
COMMENT ON COLUMN agent_evaluation_run.started_at IS '开始时间';
COMMENT ON COLUMN agent_evaluation_run.completed_at IS '结束时间';
COMMENT ON COLUMN agent_evaluation_run.created_at IS '创建时间';
COMMENT ON COLUMN agent_evaluation_run.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_agent_evaluation_run_dataset ON agent_evaluation_run
    IS '评测运行关联样本集';
COMMENT ON CONSTRAINT fk_agent_evaluation_run_agent ON agent_evaluation_run
    IS '评测运行关联 Agent';
COMMENT ON CONSTRAINT fk_agent_evaluation_run_publication ON agent_evaluation_run
    IS '评测运行关联固定发布版本';
COMMENT ON CONSTRAINT fk_agent_evaluation_run_model ON agent_evaluation_run
    IS '评测运行关联可选模型';
COMMENT ON CONSTRAINT fk_agent_evaluation_run_cancelled_user ON agent_evaluation_run
    IS '评测运行取消管理员';
COMMENT ON CONSTRAINT fk_agent_evaluation_run_creator ON agent_evaluation_run
    IS '评测运行发起管理员';
COMMENT ON CONSTRAINT ck_agent_evaluation_run_type ON agent_evaluation_run
    IS '限制评测方式';
COMMENT ON CONSTRAINT ck_agent_evaluation_run_model ON agent_evaluation_run
    IS '限制评测方式和模型配置组合';
COMMENT ON CONSTRAINT ck_agent_evaluation_run_config ON agent_evaluation_run
    IS '评测配置必须为 JSON 对象';
COMMENT ON CONSTRAINT ck_agent_evaluation_run_status ON agent_evaluation_run
    IS '限制评测任务状态';
COMMENT ON CONSTRAINT ck_agent_evaluation_run_counts ON agent_evaluation_run
    IS '限制评测任务数量统计';
COMMENT ON CONSTRAINT ck_agent_evaluation_run_attempt ON agent_evaluation_run
    IS '评测任务领取次数不能为负数';
COMMENT ON INDEX idx_agent_evaluation_run_claim
    IS '按状态、可用时间和租约领取评测任务';
COMMENT ON INDEX idx_agent_evaluation_run_management
    IS '按 Agent、状态和创建时间查询评测运行';

CREATE TABLE agent_evaluation_result (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    evaluation_run_id BIGINT NOT NULL,
    sample_id BIGINT NOT NULL,
    sample_snapshot JSONB NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    answer_text TEXT,
    agent_run_id BIGINT,
    rule_score NUMERIC(12,6),
    llm_score NUMERIC(12,6),
    human_score NUMERIC(12,6),
    final_score NUMERIC(12,6),
    evaluation_evidence JSONB NOT NULL DEFAULT '{}'::JSONB,
    reviewed_by_user_id BIGINT,
    reviewed_at TIMESTAMP WITH TIME ZONE,
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_evaluation_result PRIMARY KEY (id),
    CONSTRAINT fk_agent_evaluation_result_run
        FOREIGN KEY (evaluation_run_id)
        REFERENCES agent_evaluation_run (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_evaluation_result_sample
        FOREIGN KEY (sample_id)
        REFERENCES agent_evaluation_sample (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_evaluation_result_agent_run
        FOREIGN KEY (agent_run_id) REFERENCES agent_run (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_evaluation_result_reviewer
        FOREIGN KEY (reviewed_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT uk_agent_evaluation_result_sample
        UNIQUE (evaluation_run_id, sample_id),
    CONSTRAINT ck_agent_evaluation_result_status
        CHECK (
            status IN (
                'PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED'
            )
        ),
    CONSTRAINT ck_agent_evaluation_result_json CHECK (
        JSONB_TYPEOF(sample_snapshot) = 'object'
        AND JSONB_TYPEOF(evaluation_evidence) = 'object'
    ),
    CONSTRAINT ck_agent_evaluation_result_review
        CHECK (reviewed_by_user_id IS NULL OR reviewed_at IS NOT NULL)
);

CREATE INDEX idx_agent_evaluation_result_status
    ON agent_evaluation_result (evaluation_run_id, status, id);
CREATE INDEX idx_agent_evaluation_result_run
    ON agent_evaluation_result (agent_run_id)
    WHERE agent_run_id IS NOT NULL;

COMMENT ON TABLE agent_evaluation_result IS 'Agent 逐样本评测结果';
COMMENT ON COLUMN agent_evaluation_result.id IS '评测结果主键';
COMMENT ON COLUMN agent_evaluation_result.evaluation_run_id IS '所属评测运行主键';
COMMENT ON COLUMN agent_evaluation_result.sample_id IS '来源评测样本主键';
COMMENT ON COLUMN agent_evaluation_result.sample_snapshot IS '启动时固定的样本输入快照';
COMMENT ON COLUMN agent_evaluation_result.status IS '单样本评测状态';
COMMENT ON COLUMN agent_evaluation_result.answer_text IS 'Agent 实际回答';
COMMENT ON COLUMN agent_evaluation_result.agent_run_id IS '对应 Agent 运行主键';
COMMENT ON COLUMN agent_evaluation_result.rule_score IS '规则评分';
COMMENT ON COLUMN agent_evaluation_result.llm_score IS 'LLM 评分';
COMMENT ON COLUMN agent_evaluation_result.human_score IS '人工评分';
COMMENT ON COLUMN agent_evaluation_result.final_score IS '当前最终分';
COMMENT ON COLUMN agent_evaluation_result.evaluation_evidence IS '脱敏评测证据';
COMMENT ON COLUMN agent_evaluation_result.reviewed_by_user_id IS '人工评分管理员主键';
COMMENT ON COLUMN agent_evaluation_result.reviewed_at IS '人工评分时间';
COMMENT ON COLUMN agent_evaluation_result.error_summary IS '单样本脱敏失败摘要';
COMMENT ON COLUMN agent_evaluation_result.created_at IS '创建时间';
COMMENT ON COLUMN agent_evaluation_result.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_agent_evaluation_result_run ON agent_evaluation_result
    IS '评测结果关联评测运行';
COMMENT ON CONSTRAINT fk_agent_evaluation_result_sample ON agent_evaluation_result
    IS '评测结果关联当前样本';
COMMENT ON CONSTRAINT fk_agent_evaluation_result_agent_run ON agent_evaluation_result
    IS '评测结果关联 Agent 运行';
COMMENT ON CONSTRAINT fk_agent_evaluation_result_reviewer ON agent_evaluation_result
    IS '评测结果人工评分管理员';
COMMENT ON CONSTRAINT uk_agent_evaluation_result_sample ON agent_evaluation_result
    IS '每次评测运行的每个样本只保存一条结果';
COMMENT ON CONSTRAINT ck_agent_evaluation_result_status ON agent_evaluation_result
    IS '限制单样本评测状态';
COMMENT ON CONSTRAINT ck_agent_evaluation_result_json ON agent_evaluation_result
    IS '限制样本快照和评测证据 JSON 类型';
COMMENT ON CONSTRAINT ck_agent_evaluation_result_review ON agent_evaluation_result
    IS '评分管理员存在时必须记录评分时间';
COMMENT ON INDEX idx_agent_evaluation_result_status
    IS '按评测运行和状态查询样本结果';
COMMENT ON INDEX idx_agent_evaluation_result_run
    IS '按 Agent 运行追踪评测来源';

CREATE TABLE agent_quality_task (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    title VARCHAR(200) NOT NULL,
    agent_id BIGINT NOT NULL,
    knowledge_base_id BIGINT,
    source_type VARCHAR(24) NOT NULL DEFAULT 'MANUAL',
    source_id BIGINT,
    root_cause TEXT,
    handling_suggestion TEXT,
    baseline_score NUMERIC(12,6),
    retest_score NUMERIC(12,6),
    retest_evaluation_result_id BIGINT,
    assignee_user_id BIGINT,
    priority VARCHAR(16) NOT NULL DEFAULT 'MEDIUM',
    due_date DATE,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    acceptance_record TEXT,
    created_by_user_id BIGINT NOT NULL,
    completed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_quality_task PRIMARY KEY (id),
    CONSTRAINT fk_agent_quality_task_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE RESTRICT,
    CONSTRAINT fk_agent_quality_task_knowledge
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_quality_task_retest_result
        FOREIGN KEY (retest_evaluation_result_id)
        REFERENCES agent_evaluation_result (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_quality_task_assignee
        FOREIGN KEY (assignee_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT fk_agent_quality_task_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_quality_task_title CHECK (BTRIM(title) <> ''),
    CONSTRAINT ck_agent_quality_task_source CHECK (
        (source_type = 'MANUAL' AND source_id IS NULL)
        OR (
            source_type IN ('FEEDBACK', 'EVALUATION_RESULT', 'AGENT_RUN')
            AND source_id IS NOT NULL
        )
    ),
    CONSTRAINT ck_agent_quality_task_priority
        CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT ck_agent_quality_task_status CHECK (
        status IN (
            'PENDING', 'IN_PROGRESS', 'WAITING_RETEST', 'COMPLETED', 'CLOSED'
        )
    ),
    CONSTRAINT ck_agent_quality_task_completion CHECK (
        (
            status = 'COMPLETED'
            AND acceptance_record IS NOT NULL
            AND BTRIM(acceptance_record) <> ''
            AND completed_at IS NOT NULL
        )
        OR (status <> 'COMPLETED' AND completed_at IS NULL)
    )
);

CREATE INDEX idx_agent_quality_task_management
    ON agent_quality_task (
        status, priority, due_date, updated_at DESC, id DESC
    );
CREATE INDEX idx_agent_quality_task_agent
    ON agent_quality_task (agent_id, status, updated_at DESC, id DESC);
CREATE INDEX idx_agent_quality_task_source
    ON agent_quality_task (source_type, source_id);

COMMENT ON TABLE agent_quality_task IS 'Agent 质量优化任务';
COMMENT ON COLUMN agent_quality_task.id IS '质量任务主键';
COMMENT ON COLUMN agent_quality_task.title IS '质量任务标题';
COMMENT ON COLUMN agent_quality_task.agent_id IS '关联 Agent 主键';
COMMENT ON COLUMN agent_quality_task.knowledge_base_id IS '关联知识库主键';
COMMENT ON COLUMN agent_quality_task.source_type IS '质量任务来源类型';
COMMENT ON COLUMN agent_quality_task.source_id IS '来源记录主键';
COMMENT ON COLUMN agent_quality_task.root_cause IS '问题根因分析';
COMMENT ON COLUMN agent_quality_task.handling_suggestion IS '处理建议';
COMMENT ON COLUMN agent_quality_task.baseline_score IS '基线评测分';
COMMENT ON COLUMN agent_quality_task.retest_score IS '复测评测分';
COMMENT ON COLUMN agent_quality_task.retest_evaluation_result_id IS '复测结果主键';
COMMENT ON COLUMN agent_quality_task.assignee_user_id IS '负责人管理员主键';
COMMENT ON COLUMN agent_quality_task.priority IS '质量任务优先级';
COMMENT ON COLUMN agent_quality_task.due_date IS '质量任务截止日期';
COMMENT ON COLUMN agent_quality_task.status IS '质量任务状态';
COMMENT ON COLUMN agent_quality_task.acceptance_record IS '质量任务验收记录';
COMMENT ON COLUMN agent_quality_task.created_by_user_id IS '创建管理员主键';
COMMENT ON COLUMN agent_quality_task.completed_at IS '完成时间';
COMMENT ON COLUMN agent_quality_task.created_at IS '创建时间';
COMMENT ON COLUMN agent_quality_task.updated_at IS '更新时间';
COMMENT ON CONSTRAINT fk_agent_quality_task_agent ON agent_quality_task
    IS '质量任务关联 Agent';
COMMENT ON CONSTRAINT fk_agent_quality_task_knowledge ON agent_quality_task
    IS '质量任务关联知识库';
COMMENT ON CONSTRAINT fk_agent_quality_task_retest_result ON agent_quality_task
    IS '质量任务关联复测结果';
COMMENT ON CONSTRAINT fk_agent_quality_task_assignee ON agent_quality_task
    IS '质量任务负责人';
COMMENT ON CONSTRAINT fk_agent_quality_task_creator ON agent_quality_task
    IS '质量任务创建管理员';
COMMENT ON CONSTRAINT ck_agent_quality_task_title ON agent_quality_task
    IS '质量任务标题不能为空';
COMMENT ON CONSTRAINT ck_agent_quality_task_source ON agent_quality_task
    IS '限制质量任务来源类型和来源主键组合';
COMMENT ON CONSTRAINT ck_agent_quality_task_priority ON agent_quality_task
    IS '限制质量任务优先级';
COMMENT ON CONSTRAINT ck_agent_quality_task_status ON agent_quality_task
    IS '限制质量任务状态';
COMMENT ON CONSTRAINT ck_agent_quality_task_completion ON agent_quality_task
    IS '完成质量任务必须记录验收内容和完成时间';
COMMENT ON INDEX idx_agent_quality_task_management
    IS '按状态、优先级和截止日期查询质量任务';
COMMENT ON INDEX idx_agent_quality_task_agent
    IS '按 Agent 和状态查询质量任务';
COMMENT ON INDEX idx_agent_quality_task_source
    IS '按来源类型和来源主键追踪质量任务';

CREATE TABLE conversation_service_record (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    conversation_id BIGINT NOT NULL,
    action_type VARCHAR(32) NOT NULL,
    operator_user_id BIGINT,
    from_status VARCHAR(20),
    to_status VARCHAR(20),
    note TEXT,
    metadata JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_conversation_service_record PRIMARY KEY (id),
    CONSTRAINT fk_conversation_service_record_conversation
        FOREIGN KEY (conversation_id)
        REFERENCES agent_conversation (id) ON DELETE RESTRICT,
    CONSTRAINT fk_conversation_service_record_operator
        FOREIGN KEY (operator_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT ck_conversation_service_record_action CHECK (
        action_type IN (
            'TRANSFER_REQUESTED',
            'CLAIMED',
            'RELEASED',
            'ENDED',
            'NOTE_ADDED',
            'RECOMMENDATION_GENERATED',
            'MESSAGE_SENT',
            'STATUS_CHANGED'
        )
    ),
    CONSTRAINT ck_conversation_service_record_metadata
        CHECK (JSONB_TYPEOF(metadata) = 'object'),
    CONSTRAINT ck_conversation_service_record_status CHECK (
        (from_status IS NULL AND to_status IS NULL)
        OR (
            from_status IN ('BOT', 'WAITING_HUMAN', 'HUMAN', 'ENDED')
            AND to_status IN ('BOT', 'WAITING_HUMAN', 'HUMAN', 'ENDED')
        )
    ),
    CONSTRAINT ck_conversation_service_record_transition CHECK (
        action_type NOT IN (
            'TRANSFER_REQUESTED', 'CLAIMED', 'RELEASED', 'ENDED', 'STATUS_CHANGED'
        )
        OR (from_status IS NOT NULL AND to_status IS NOT NULL)
    )
);

CREATE INDEX idx_conversation_service_record_conversation
    ON conversation_service_record (conversation_id, id DESC);

COMMENT ON TABLE conversation_service_record IS '会话客服动作追加记录';
COMMENT ON COLUMN conversation_service_record.id IS '客服记录主键';
COMMENT ON COLUMN conversation_service_record.conversation_id IS '所属会话主键';
COMMENT ON COLUMN conversation_service_record.action_type IS '客服动作类型';
COMMENT ON COLUMN conversation_service_record.operator_user_id IS '操作管理员主键';
COMMENT ON COLUMN conversation_service_record.from_status IS '动作发生前客服状态';
COMMENT ON COLUMN conversation_service_record.to_status IS '动作发生后客服状态';
COMMENT ON COLUMN conversation_service_record.note IS '客服动作备注';
COMMENT ON COLUMN conversation_service_record.metadata IS '脱敏客服动作元数据';
COMMENT ON COLUMN conversation_service_record.created_at IS '动作发生时间';
COMMENT ON CONSTRAINT fk_conversation_service_record_conversation
    ON conversation_service_record IS '客服记录关联会话';
COMMENT ON CONSTRAINT fk_conversation_service_record_operator
    ON conversation_service_record IS '客服记录操作管理员';
COMMENT ON CONSTRAINT ck_conversation_service_record_action
    ON conversation_service_record IS '限制客服动作类型';
COMMENT ON CONSTRAINT ck_conversation_service_record_metadata
    ON conversation_service_record IS '客服动作元数据必须为 JSON 对象';
COMMENT ON CONSTRAINT ck_conversation_service_record_status
    ON conversation_service_record IS '限制客服状态组合';
COMMENT ON CONSTRAINT ck_conversation_service_record_transition
    ON conversation_service_record IS '状态变更动作必须记录前后状态';
COMMENT ON INDEX idx_conversation_service_record_conversation
    IS '按会话倒序查询客服动作时间线';
