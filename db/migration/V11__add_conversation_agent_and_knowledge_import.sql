ALTER TABLE agent_definition
    ADD COLUMN agent_type VARCHAR(16) NOT NULL DEFAULT 'WORKFLOW',
    ADD CONSTRAINT ck_agent_definition_type
        CHECK (agent_type IN ('CONVERSATION', 'WORKFLOW'));

COMMENT ON COLUMN agent_definition.agent_type IS 'Agent 类型，创建后不可修改';
COMMENT ON CONSTRAINT ck_agent_definition_type ON agent_definition
    IS '限制 Agent 类型只能是对话 Agent 或工作流 Agent';

CREATE INDEX idx_agent_definition_type_status
    ON agent_definition (agent_type, status, id);

COMMENT ON INDEX idx_agent_definition_type_status
    IS '按 Agent 类型和状态筛选工作台列表';

ALTER TABLE agent_conversation
    ADD COLUMN conversation_scope VARCHAR(16) NOT NULL DEFAULT 'PORTAL',
    ADD CONSTRAINT ck_agent_conversation_scope
        CHECK (conversation_scope IN ('DEBUG', 'PORTAL', 'PUBLIC', 'OPEN_API'));

UPDATE agent_conversation
SET conversation_scope = CASE
    WHEN workflow_source = 'DRAFT' THEN 'DEBUG'
    WHEN owner_user_id IS NOT NULL THEN 'PORTAL'
    ELSE 'PUBLIC'
END;

COMMENT ON COLUMN agent_conversation.conversation_scope
    IS '会话场景，区分调试、门户、公开聊天和开放 API';
COMMENT ON CONSTRAINT ck_agent_conversation_scope ON agent_conversation
    IS '限制会话场景取值';

CREATE INDEX idx_agent_conversation_debug_owner
    ON agent_conversation (owner_user_id, conversation_scope, updated_at DESC, id DESC);

COMMENT ON INDEX idx_agent_conversation_debug_owner
    IS '按管理员、会话场景和更新时间恢复调试会话';

ALTER TABLE agent_run
    ADD COLUMN conversation_id BIGINT,
    ADD CONSTRAINT fk_agent_run_conversation
        FOREIGN KEY (conversation_id) REFERENCES agent_conversation (id) ON DELETE SET NULL;

COMMENT ON COLUMN agent_run.conversation_id
    IS '直接关联的持久化对话会话主键，无持久化会话的调用为空';
COMMENT ON CONSTRAINT fk_agent_run_conversation ON agent_run
    IS '运行关联会话，删除会话时保留运行审计';

CREATE INDEX idx_agent_run_conversation_status
    ON agent_run (conversation_id, status, started_at DESC);

COMMENT ON INDEX idx_agent_run_conversation_status
    IS '按会话和运行状态检查并发运行及查询历史';

CREATE TABLE agent_conversation_draft (
    agent_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    opening_message TEXT,
    suggested_questions JSONB NOT NULL DEFAULT '[]'::JSONB,
    retrieval_mode VARCHAR(16) NOT NULL DEFAULT 'HYBRID',
    minimum_relevance NUMERIC(5, 4),
    citation_token_budget INTEGER NOT NULL DEFAULT 3000,
    rerank_model_config_id BIGINT,
    query_optimization BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_conversation_draft PRIMARY KEY (agent_id),
    CONSTRAINT fk_agent_conversation_draft_agent
        FOREIGN KEY (agent_id) REFERENCES agent_definition (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_conversation_draft_rerank_model
        FOREIGN KEY (rerank_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT ck_agent_conversation_draft_version CHECK (version > 0),
    CONSTRAINT ck_agent_conversation_draft_questions_array
        CHECK (jsonb_typeof(suggested_questions) = 'array'),
    CONSTRAINT ck_agent_conversation_draft_retrieval_mode
        CHECK (retrieval_mode IN ('SEMANTIC', 'KEYWORD', 'HYBRID')),
    CONSTRAINT ck_agent_conversation_draft_relevance
        CHECK (minimum_relevance IS NULL OR minimum_relevance BETWEEN 0 AND 1),
    CONSTRAINT ck_agent_conversation_draft_citation_budget
        CHECK (citation_token_budget BETWEEN 1 AND 3000)
);

COMMENT ON TABLE agent_conversation_draft IS '对话 Agent 当前配置草稿';
COMMENT ON COLUMN agent_conversation_draft.agent_id IS '所属对话 Agent 主键，同时作为一对一草稿主键';
COMMENT ON COLUMN agent_conversation_draft.version IS '对话草稿递增版本';
COMMENT ON COLUMN agent_conversation_draft.opening_message IS '对话开场白';
COMMENT ON COLUMN agent_conversation_draft.suggested_questions IS '预设问题 JSON 数组';
COMMENT ON COLUMN agent_conversation_draft.retrieval_mode IS '知识检索模式';
COMMENT ON COLUMN agent_conversation_draft.minimum_relevance IS '最低相关度阈值，范围 0 到 1';
COMMENT ON COLUMN agent_conversation_draft.citation_token_budget IS '引用上下文 Token 预算';
COMMENT ON COLUMN agent_conversation_draft.rerank_model_config_id IS '可选 Rerank 模型配置主键';
COMMENT ON COLUMN agent_conversation_draft.query_optimization IS '是否启用检索问题优化';
COMMENT ON COLUMN agent_conversation_draft.created_at IS '草稿首次创建时间';
COMMENT ON COLUMN agent_conversation_draft.updated_at IS '草稿最近更新时间';

ALTER TABLE knowledge_document
    ADD COLUMN processing_mode VARCHAR(16) NOT NULL DEFAULT 'CHUNK',
    ADD COLUMN chunk_strategy VARCHAR(16) NOT NULL DEFAULT 'LEGACY_DEFAULT',
    ADD COLUMN processing_parameters JSONB NOT NULL DEFAULT '{}'::JSONB,
    ADD COLUMN import_batch_id BIGINT,
    ADD COLUMN qa_pair_count INTEGER NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_knowledge_document_processing_mode
        CHECK (processing_mode IN ('CHUNK', 'QA')),
    ADD CONSTRAINT ck_knowledge_document_chunk_strategy
        CHECK (chunk_strategy IN ('LEGACY_DEFAULT', 'PARAGRAPH', 'LENGTH', 'DELIMITER')),
    ADD CONSTRAINT ck_knowledge_document_processing_parameters_object
        CHECK (jsonb_typeof(processing_parameters) = 'object'),
    ADD CONSTRAINT ck_knowledge_document_qa_pair_count
        CHECK (qa_pair_count >= 0);

COMMENT ON COLUMN knowledge_document.processing_mode IS '文档处理方式，分块存储或问答对提取';
COMMENT ON COLUMN knowledge_document.chunk_strategy IS '文档分块策略';
COMMENT ON COLUMN knowledge_document.processing_parameters IS '本次文档处理参数快照';
COMMENT ON COLUMN knowledge_document.import_batch_id IS '来源导入批次主键';
COMMENT ON COLUMN knowledge_document.qa_pair_count IS '正式问答对数量';
COMMENT ON CONSTRAINT ck_knowledge_document_processing_mode ON knowledge_document
    IS '限制文档处理方式取值';
COMMENT ON CONSTRAINT ck_knowledge_document_chunk_strategy ON knowledge_document
    IS '限制文档分块策略取值';
COMMENT ON CONSTRAINT ck_knowledge_document_processing_parameters_object ON knowledge_document
    IS '限制文档处理参数必须是 JSON 对象';
COMMENT ON CONSTRAINT ck_knowledge_document_qa_pair_count ON knowledge_document
    IS '限制问答对数量不能为负数';

ALTER TABLE knowledge_chunk
    ADD COLUMN page_number INTEGER,
    ADD CONSTRAINT ck_knowledge_chunk_page_number
        CHECK (page_number IS NULL OR page_number > 0);

COMMENT ON COLUMN knowledge_chunk.page_number IS 'PDF 原始页码，从 1 开始，非 PDF 为空';
COMMENT ON CONSTRAINT ck_knowledge_chunk_page_number ON knowledge_chunk
    IS '限制来源页码为空或大于 0';

CREATE TABLE knowledge_qa_pair (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    document_id BIGINT NOT NULL,
    source_chunk_id BIGINT NOT NULL,
    index_version BIGINT NOT NULL,
    position INTEGER NOT NULL,
    question TEXT NOT NULL,
    answer TEXT NOT NULL,
    extraction_model_config_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_qa_pair PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_qa_pair_document
        FOREIGN KEY (document_id) REFERENCES knowledge_document (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_qa_pair_source_chunk
        FOREIGN KEY (source_chunk_id) REFERENCES knowledge_chunk (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_qa_pair_model
        FOREIGN KEY (extraction_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT uk_knowledge_qa_pair_source_position
        UNIQUE (source_chunk_id, index_version, position),
    CONSTRAINT ck_knowledge_qa_pair_index_version CHECK (index_version > 0),
    CONSTRAINT ck_knowledge_qa_pair_position CHECK (position >= 0),
    CONSTRAINT ck_knowledge_qa_pair_content
        CHECK (LENGTH(BTRIM(question)) > 0 AND LENGTH(BTRIM(answer)) > 0)
);

COMMENT ON TABLE knowledge_qa_pair IS '知识文档问答对';
COMMENT ON COLUMN knowledge_qa_pair.id IS '问答对主键';
COMMENT ON COLUMN knowledge_qa_pair.document_id IS '所属正式文档主键';
COMMENT ON COLUMN knowledge_qa_pair.source_chunk_id IS '原始来源分片主键';
COMMENT ON COLUMN knowledge_qa_pair.index_version IS '问答对所属索引版本';
COMMENT ON COLUMN knowledge_qa_pair.position IS '来源分片内问答对顺序，从 0 开始';
COMMENT ON COLUMN knowledge_qa_pair.question IS '问答对问题正文';
COMMENT ON COLUMN knowledge_qa_pair.answer IS '问答对答案正文';
COMMENT ON COLUMN knowledge_qa_pair.extraction_model_config_id IS '问答对提取使用的对话模型配置主键';
COMMENT ON COLUMN knowledge_qa_pair.created_at IS '创建时间';
COMMENT ON CONSTRAINT uk_knowledge_qa_pair_source_position ON knowledge_qa_pair
    IS '限制同一来源分片和索引版本内的问答对顺序唯一';
COMMENT ON CONSTRAINT ck_knowledge_qa_pair_content ON knowledge_qa_pair
    IS '限制问题和答案去除首尾空白后不能为空';

CREATE INDEX idx_knowledge_qa_pair_document_version
    ON knowledge_qa_pair (document_id, index_version, source_chunk_id, position);

COMMENT ON INDEX idx_knowledge_qa_pair_document_version
    IS '按文档、索引版本和来源顺序读取问答对';

ALTER TABLE knowledge_chunk_index
    DROP CONSTRAINT uk_knowledge_chunk_index_chunk_type,
    ADD COLUMN qa_pair_id BIGINT,
    ADD CONSTRAINT fk_knowledge_chunk_index_qa_pair
        FOREIGN KEY (qa_pair_id) REFERENCES knowledge_qa_pair (id) ON DELETE CASCADE,
    DROP CONSTRAINT ck_knowledge_chunk_index_type,
    ADD CONSTRAINT ck_knowledge_chunk_index_type
        CHECK (index_type IN ('CONTENT', 'TITLE', 'QUESTION', 'ANSWER')),
    ADD CONSTRAINT ck_knowledge_chunk_index_qa_relation
        CHECK (
            (
                index_type IN ('CONTENT', 'TITLE')
                AND qa_pair_id IS NULL
            )
            OR
            (
                index_type IN ('QUESTION', 'ANSWER')
                AND qa_pair_id IS NOT NULL
            )
        );

COMMENT ON COLUMN knowledge_chunk_index.qa_pair_id IS '关联的问答对主键，原文和标题索引为空';
COMMENT ON COLUMN knowledge_chunk_index.index_type
    IS '检索索引类型，支持原文、标题、问题和答案';
COMMENT ON CONSTRAINT fk_knowledge_chunk_index_qa_pair ON knowledge_chunk_index
    IS '问答检索索引关联问答对，问答删除时级联清理';
COMMENT ON CONSTRAINT ck_knowledge_chunk_index_type ON knowledge_chunk_index
    IS '限制检索索引类型取值';
COMMENT ON CONSTRAINT ck_knowledge_chunk_index_qa_relation ON knowledge_chunk_index
    IS '限制原文索引和问答索引的来源关系';

CREATE UNIQUE INDEX uk_knowledge_chunk_index_chunk_type
    ON knowledge_chunk_index (chunk_id, index_type)
    WHERE qa_pair_id IS NULL;

CREATE UNIQUE INDEX uk_knowledge_chunk_index_qa_type
    ON knowledge_chunk_index (chunk_id, index_type, qa_pair_id)
    WHERE qa_pair_id IS NOT NULL;

CREATE INDEX idx_knowledge_chunk_index_qa_pair
    ON knowledge_chunk_index (qa_pair_id, index_type);

COMMENT ON INDEX uk_knowledge_chunk_index_chunk_type
    IS '限制每个原始分片的正文和标题索引唯一';
COMMENT ON INDEX uk_knowledge_chunk_index_qa_type
    IS '限制每个问答对的问题和答案索引唯一';
COMMENT ON INDEX idx_knowledge_chunk_index_qa_pair
    IS '按问答对读取问题和答案索引';

CREATE TABLE knowledge_import_batch (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    knowledge_base_id BIGINT NOT NULL,
    created_by_user_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    processing_mode VARCHAR(16) NOT NULL DEFAULT 'CHUNK',
    chunk_strategy VARCHAR(16) NOT NULL DEFAULT 'PARAGRAPH',
    processing_parameters JSONB NOT NULL DEFAULT '{}'::JSONB,
    qa_model_config_id BIGINT,
    preview_generation BIGINT NOT NULL DEFAULT 0,
    target_index_version BIGINT,
    idempotency_key VARCHAR(128),
    error_summary VARCHAR(512),
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    confirmed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_import_batch PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_import_batch_base
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE RESTRICT,
    CONSTRAINT fk_knowledge_import_batch_user
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT fk_knowledge_import_batch_qa_model
        FOREIGN KEY (qa_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT ck_knowledge_import_batch_status
        CHECK (status IN (
            'DRAFT', 'CONFIGURED', 'PREVIEWING', 'READY',
            'PREVIEW_FAILED', 'CONFIRMED', 'ABANDONED', 'EXPIRED'
        )),
    CONSTRAINT ck_knowledge_import_batch_mode
        CHECK (processing_mode IN ('CHUNK', 'QA')),
    CONSTRAINT ck_knowledge_import_batch_strategy
        CHECK (chunk_strategy IN ('PARAGRAPH', 'LENGTH', 'DELIMITER')),
    CONSTRAINT ck_knowledge_import_batch_qa_model
        CHECK (
            (processing_mode = 'QA' AND qa_model_config_id IS NOT NULL)
            OR
            (processing_mode = 'CHUNK' AND qa_model_config_id IS NULL)
        ),
    CONSTRAINT ck_knowledge_import_batch_parameters_object
        CHECK (jsonb_typeof(processing_parameters) = 'object'),
    CONSTRAINT ck_knowledge_import_batch_generation
        CHECK (preview_generation >= 0),
    CONSTRAINT ck_knowledge_import_batch_target_version
        CHECK (target_index_version IS NULL OR target_index_version > 0)
);

COMMENT ON TABLE knowledge_import_batch IS '知识库文件导入批次';
COMMENT ON COLUMN knowledge_import_batch.id IS '导入批次主键';
COMMENT ON COLUMN knowledge_import_batch.knowledge_base_id IS '目标知识库主键';
COMMENT ON COLUMN knowledge_import_batch.created_by_user_id IS '创建批次的管理员主键';
COMMENT ON COLUMN knowledge_import_batch.status IS '导入批次状态';
COMMENT ON COLUMN knowledge_import_batch.processing_mode IS '批次处理方式';
COMMENT ON COLUMN knowledge_import_batch.chunk_strategy IS '批次分块策略';
COMMENT ON COLUMN knowledge_import_batch.processing_parameters IS '当前导入参数快照';
COMMENT ON COLUMN knowledge_import_batch.qa_model_config_id IS '问答对提取使用的对话模型配置主键';
COMMENT ON COLUMN knowledge_import_batch.preview_generation IS '当前预览代次';
COMMENT ON COLUMN knowledge_import_batch.target_index_version IS '整批预留的目标索引版本';
COMMENT ON COLUMN knowledge_import_batch.idempotency_key IS '确认上传幂等键';
COMMENT ON COLUMN knowledge_import_batch.error_summary IS '已脱敏的批次错误摘要';
COMMENT ON COLUMN knowledge_import_batch.expires_at IS '未确认批次过期时间';
COMMENT ON COLUMN knowledge_import_batch.confirmed_at IS '确认上传时间';
COMMENT ON COLUMN knowledge_import_batch.created_at IS '批次创建时间';
COMMENT ON COLUMN knowledge_import_batch.updated_at IS '批次最近更新时间';

CREATE UNIQUE INDEX uk_knowledge_import_batch_confirm_key
    ON knowledge_import_batch (knowledge_base_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX idx_knowledge_import_batch_owner_updated
    ON knowledge_import_batch (created_by_user_id, updated_at DESC, id DESC);

CREATE INDEX idx_knowledge_import_batch_base_status
    ON knowledge_import_batch (knowledge_base_id, status, updated_at DESC);

COMMENT ON INDEX uk_knowledge_import_batch_confirm_key
    IS '限制同一知识库的确认幂等键重复';
COMMENT ON INDEX idx_knowledge_import_batch_owner_updated
    IS '按管理员和更新时间恢复导入批次';
COMMENT ON INDEX idx_knowledge_import_batch_base_status
    IS '按知识库和批次状态查询导入进度';

ALTER TABLE knowledge_document
    ADD CONSTRAINT fk_knowledge_document_import_batch
        FOREIGN KEY (import_batch_id) REFERENCES knowledge_import_batch (id) ON DELETE SET NULL;

CREATE INDEX idx_knowledge_document_import_batch
    ON knowledge_document (import_batch_id, created_at DESC);

COMMENT ON CONSTRAINT fk_knowledge_document_import_batch ON knowledge_document
    IS '正式文档关联导入批次，批次清理不删除正式文档';
COMMENT ON INDEX idx_knowledge_document_import_batch
    IS '按导入批次追踪正式文档';

CREATE TABLE knowledge_import_file (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    batch_id BIGINT NOT NULL,
    file_order INTEGER NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
    bucket VARCHAR(128) NOT NULL,
    object_key VARCHAR(512) NOT NULL,
    content_type VARCHAR(160) NOT NULL,
    content_size BIGINT NOT NULL,
    content_hash VARCHAR(64) NOT NULL,
    validation_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    preview_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    preview_generation BIGINT NOT NULL DEFAULT 0,
    preview_item_count INTEGER NOT NULL DEFAULT 0,
    qa_pair_count INTEGER NOT NULL DEFAULT 0,
    confirmed_document_id BIGINT,
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_import_file PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_import_file_batch
        FOREIGN KEY (batch_id) REFERENCES knowledge_import_batch (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_import_file_document
        FOREIGN KEY (confirmed_document_id) REFERENCES knowledge_document (id) ON DELETE SET NULL,
    CONSTRAINT uk_knowledge_import_file_object
        UNIQUE (storage_type, bucket, object_key),
    CONSTRAINT uk_knowledge_import_file_hash
        UNIQUE (batch_id, content_hash),
    CONSTRAINT ck_knowledge_import_file_storage_type
        CHECK (storage_type IN ('MINIO')),
    CONSTRAINT ck_knowledge_import_file_order CHECK (file_order > 0),
    CONSTRAINT ck_knowledge_import_file_size CHECK (content_size >= 0),
    CONSTRAINT ck_knowledge_import_file_validation_status
        CHECK (validation_status IN ('PENDING', 'VALID', 'INVALID')),
    CONSTRAINT ck_knowledge_import_file_preview_status
        CHECK (preview_status IN ('PENDING', 'PROCESSING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_knowledge_import_file_generation CHECK (preview_generation >= 0),
    CONSTRAINT ck_knowledge_import_file_counts
        CHECK (preview_item_count >= 0 AND qa_pair_count >= 0)
);

COMMENT ON TABLE knowledge_import_file IS '知识导入批次暂存文件';
COMMENT ON COLUMN knowledge_import_file.id IS '暂存文件主键';
COMMENT ON COLUMN knowledge_import_file.batch_id IS '所属导入批次主键';
COMMENT ON COLUMN knowledge_import_file.file_order IS '批次内文件顺序';
COMMENT ON COLUMN knowledge_import_file.file_name IS '原始文件名';
COMMENT ON COLUMN knowledge_import_file.storage_type IS '暂存对象存储类型';
COMMENT ON COLUMN knowledge_import_file.bucket IS '暂存对象存储桶';
COMMENT ON COLUMN knowledge_import_file.object_key IS '服务端生成的暂存对象键';
COMMENT ON COLUMN knowledge_import_file.content_type IS '文件内容类型';
COMMENT ON COLUMN knowledge_import_file.content_size IS '文件字节数';
COMMENT ON COLUMN knowledge_import_file.content_hash IS '文件内容 SHA-256 哈希';
COMMENT ON COLUMN knowledge_import_file.validation_status IS '文件校验状态';
COMMENT ON COLUMN knowledge_import_file.preview_status IS '文件预览状态';
COMMENT ON COLUMN knowledge_import_file.preview_generation IS '文件最后生成的预览代次';
COMMENT ON COLUMN knowledge_import_file.preview_item_count IS '预览分片或问答对数量';
COMMENT ON COLUMN knowledge_import_file.qa_pair_count IS '预览问答对数量';
COMMENT ON COLUMN knowledge_import_file.confirmed_document_id IS '确认后关联的正式文档主键';
COMMENT ON COLUMN knowledge_import_file.error_summary IS '已脱敏的文件错误摘要';
COMMENT ON COLUMN knowledge_import_file.created_at IS '暂存文件创建时间';
COMMENT ON COLUMN knowledge_import_file.updated_at IS '暂存文件最近更新时间';

CREATE INDEX idx_knowledge_import_file_batch_order
    ON knowledge_import_file (batch_id, file_order);

COMMENT ON INDEX idx_knowledge_import_file_batch_order
    IS '按批次和用户选择顺序读取暂存文件';

CREATE TABLE knowledge_import_preview_item (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    batch_id BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    generation BIGINT NOT NULL,
    item_type VARCHAR(8) NOT NULL,
    item_number INTEGER NOT NULL,
    source_chunk_number INTEGER NOT NULL,
    heading_path VARCHAR(1000),
    page_number INTEGER,
    token_count INTEGER,
    content TEXT,
    question TEXT,
    answer TEXT,
    source_excerpt TEXT,
    validation_status VARCHAR(16) NOT NULL DEFAULT 'VALID',
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_import_preview_item PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_import_preview_batch
        FOREIGN KEY (batch_id) REFERENCES knowledge_import_batch (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_import_preview_file
        FOREIGN KEY (file_id) REFERENCES knowledge_import_file (id) ON DELETE CASCADE,
    CONSTRAINT uk_knowledge_import_preview_item
        UNIQUE (file_id, generation, item_type, item_number),
    CONSTRAINT ck_knowledge_import_preview_generation CHECK (generation > 0),
    CONSTRAINT ck_knowledge_import_preview_item_type
        CHECK (item_type IN ('CHUNK', 'QA')),
    CONSTRAINT ck_knowledge_import_preview_item_number CHECK (item_number > 0),
    CONSTRAINT ck_knowledge_import_preview_source_chunk_number
        CHECK (source_chunk_number > 0),
    CONSTRAINT ck_knowledge_import_preview_page_number
        CHECK (page_number IS NULL OR page_number > 0),
    CONSTRAINT ck_knowledge_import_preview_token_count
        CHECK (token_count IS NULL OR token_count > 0),
    CONSTRAINT ck_knowledge_import_preview_validation_status
        CHECK (validation_status IN ('VALID', 'EMPTY_QA', 'FAILED')),
    CONSTRAINT ck_knowledge_import_preview_content
        CHECK (
            (
                item_type = 'CHUNK'
                AND validation_status = 'VALID'
                AND content IS NOT NULL
                AND LENGTH(BTRIM(content)) > 0
            )
            OR
            (
                item_type = 'QA'
                AND (
                    (
                        validation_status = 'VALID'
                        AND question IS NOT NULL
                        AND answer IS NOT NULL
                        AND LENGTH(BTRIM(question)) > 0
                        AND LENGTH(BTRIM(answer)) > 0
                    )
                    OR validation_status IN ('EMPTY_QA', 'FAILED')
                )
            )
        )
);

COMMENT ON TABLE knowledge_import_preview_item IS '知识导入当前预览项';
COMMENT ON COLUMN knowledge_import_preview_item.id IS '预览项主键';
COMMENT ON COLUMN knowledge_import_preview_item.batch_id IS '所属导入批次主键';
COMMENT ON COLUMN knowledge_import_preview_item.file_id IS '所属暂存文件主键';
COMMENT ON COLUMN knowledge_import_preview_item.generation IS '预览代次';
COMMENT ON COLUMN knowledge_import_preview_item.item_type IS '预览项类型，分片或问答对';
COMMENT ON COLUMN knowledge_import_preview_item.item_number IS '文件内展示序号，从 1 开始';
COMMENT ON COLUMN knowledge_import_preview_item.source_chunk_number IS '来源分片展示序号，从 1 开始';
COMMENT ON COLUMN knowledge_import_preview_item.heading_path IS '标题路径';
COMMENT ON COLUMN knowledge_import_preview_item.page_number IS 'PDF 原始页码';
COMMENT ON COLUMN knowledge_import_preview_item.token_count IS '预览文本 Token 数';
COMMENT ON COLUMN knowledge_import_preview_item.content IS '分片预览正文';
COMMENT ON COLUMN knowledge_import_preview_item.question IS '问答对预览问题';
COMMENT ON COLUMN knowledge_import_preview_item.answer IS '问答对预览答案';
COMMENT ON COLUMN knowledge_import_preview_item.source_excerpt IS '问答对原文来源摘要';
COMMENT ON COLUMN knowledge_import_preview_item.validation_status IS '预览项校验状态';
COMMENT ON COLUMN knowledge_import_preview_item.error_summary IS '已脱敏预览错误摘要';
COMMENT ON COLUMN knowledge_import_preview_item.created_at IS '预览项创建时间';

CREATE INDEX idx_knowledge_import_preview_page
    ON knowledge_import_preview_item (
        batch_id, file_id, generation, item_type, item_number
    );

COMMENT ON INDEX idx_knowledge_import_preview_page
    IS '按批次、文件和预览代次分页读取预览项';

CREATE TABLE knowledge_import_job (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    batch_id BIGINT NOT NULL,
    file_id BIGINT,
    generation BIGINT NOT NULL,
    job_type VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    stage VARCHAR(32) NOT NULL DEFAULT 'VALIDATING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMP WITH TIME ZONE,
    lease_until TIMESTAMP WITH TIME ZONE,
    heartbeat_at TIMESTAMP WITH TIME ZONE,
    worker_id VARCHAR(100),
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_import_job PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_import_job_batch
        FOREIGN KEY (batch_id) REFERENCES knowledge_import_batch (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_import_job_file
        FOREIGN KEY (file_id) REFERENCES knowledge_import_file (id) ON DELETE CASCADE,
    CONSTRAINT ck_knowledge_import_job_generation CHECK (generation > 0),
    CONSTRAINT ck_knowledge_import_job_type
        CHECK (job_type IN ('PREVIEW', 'CONFIRM_BUILD')),
    CONSTRAINT ck_knowledge_import_job_status
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_knowledge_import_job_stage
        CHECK (stage IN (
            'VALIDATING', 'PARSING', 'CHUNKING', 'QA_EXTRACTING',
            'WRITING', 'INDEXING', 'COMPLETED'
        )),
    CONSTRAINT ck_knowledge_import_job_attempt_count
        CHECK (attempt_count BETWEEN 0 AND 3),
    CONSTRAINT ck_knowledge_import_job_type_file
        CHECK (
            (job_type = 'PREVIEW' AND file_id IS NOT NULL)
            OR
            (job_type = 'CONFIRM_BUILD' AND file_id IS NULL)
        )
);

COMMENT ON TABLE knowledge_import_job IS '知识导入预览和确认任务';
COMMENT ON COLUMN knowledge_import_job.id IS '导入任务主键';
COMMENT ON COLUMN knowledge_import_job.batch_id IS '所属导入批次主键';
COMMENT ON COLUMN knowledge_import_job.file_id IS '预览任务关联的暂存文件，整批确认任务为空';
COMMENT ON COLUMN knowledge_import_job.generation IS '任务使用的预览代次';
COMMENT ON COLUMN knowledge_import_job.job_type IS '任务类型，预览或确认构建';
COMMENT ON COLUMN knowledge_import_job.status IS '任务状态';
COMMENT ON COLUMN knowledge_import_job.stage IS '当前处理阶段';
COMMENT ON COLUMN knowledge_import_job.attempt_count IS '任务已领取执行次数';
COMMENT ON COLUMN knowledge_import_job.available_at IS '任务最早可领取时间';
COMMENT ON COLUMN knowledge_import_job.claimed_at IS '任务最近领取时间';
COMMENT ON COLUMN knowledge_import_job.lease_until IS '任务租约截止时间';
COMMENT ON COLUMN knowledge_import_job.heartbeat_at IS '工作线程最近心跳时间';
COMMENT ON COLUMN knowledge_import_job.worker_id IS '当前工作线程标识';
COMMENT ON COLUMN knowledge_import_job.error_summary IS '已脱敏任务错误摘要';
COMMENT ON COLUMN knowledge_import_job.created_at IS '任务创建时间';
COMMENT ON COLUMN knowledge_import_job.updated_at IS '任务最近更新时间';

CREATE UNIQUE INDEX uk_knowledge_import_job_preview
    ON knowledge_import_job (batch_id, file_id, generation, job_type)
    WHERE job_type = 'PREVIEW';

CREATE UNIQUE INDEX uk_knowledge_import_job_confirm
    ON knowledge_import_job (batch_id)
    WHERE job_type = 'CONFIRM_BUILD';

CREATE INDEX idx_knowledge_import_job_claim
    ON knowledge_import_job (status, available_at, lease_until, id);

COMMENT ON INDEX uk_knowledge_import_job_preview
    IS '限制同一文件和预览代次只创建一条预览任务';
COMMENT ON INDEX uk_knowledge_import_job_confirm
    IS '限制每个导入批次只有一条确认构建任务';
COMMENT ON INDEX idx_knowledge_import_job_claim
    IS '按租约和可领取时间查询导入任务';
