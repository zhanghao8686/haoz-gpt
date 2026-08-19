CREATE TABLE knowledge_base (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    embedding_model_config_id BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    active_index_version BIGINT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_base PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_base_embedding_model
        FOREIGN KEY (embedding_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT uk_knowledge_base_name UNIQUE (name),
    CONSTRAINT ck_knowledge_base_status CHECK (status IN ('ACTIVE', 'ARCHIVED'))
);

COMMENT ON TABLE knowledge_base IS '知识库';
COMMENT ON COLUMN knowledge_base.id IS '知识库主键';
COMMENT ON COLUMN knowledge_base.name IS '知识库名称';
COMMENT ON COLUMN knowledge_base.description IS '知识库说明';
COMMENT ON COLUMN knowledge_base.embedding_model_config_id IS '绑定的嵌入模型配置主键';
COMMENT ON COLUMN knowledge_base.status IS '知识库状态';
COMMENT ON COLUMN knowledge_base.active_index_version IS '当前活动索引版本';
COMMENT ON COLUMN knowledge_base.created_at IS '创建时间';
COMMENT ON COLUMN knowledge_base.updated_at IS '更新时间';

CREATE TABLE knowledge_document (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    knowledge_base_id BIGINT NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    storage_type VARCHAR(16) NOT NULL,
    bucket VARCHAR(128) NOT NULL,
    object_key VARCHAR(512) NOT NULL,
    content_type VARCHAR(160) NOT NULL,
    content_size BIGINT NOT NULL DEFAULT 0,
    content_hash VARCHAR(64),
    processing_status VARCHAR(16) NOT NULL DEFAULT 'UPLOADING',
    failed_stage VARCHAR(32),
    error_summary VARCHAR(512),
    active_index_version BIGINT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_document PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_document_base
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE RESTRICT,
    CONSTRAINT uk_knowledge_document_object UNIQUE (storage_type, bucket, object_key),
    CONSTRAINT ck_knowledge_document_storage_type CHECK (storage_type IN ('MINIO')),
    CONSTRAINT ck_knowledge_document_size CHECK (content_size >= 0),
    CONSTRAINT ck_knowledge_document_status CHECK (
        processing_status IN (
            'UPLOADING', 'PENDING', 'PARSING', 'CHUNKING', 'INDEXING', 'AVAILABLE', 'FAILED'
        )
    )
);

COMMENT ON TABLE knowledge_document IS '知识库文档';
COMMENT ON COLUMN knowledge_document.id IS '文档主键';
COMMENT ON COLUMN knowledge_document.knowledge_base_id IS '所属知识库主键';
COMMENT ON COLUMN knowledge_document.file_name IS '原始文件名';
COMMENT ON COLUMN knowledge_document.storage_type IS '对象存储类型';
COMMENT ON COLUMN knowledge_document.bucket IS '对象存储桶';
COMMENT ON COLUMN knowledge_document.object_key IS '服务端生成的对象键';
COMMENT ON COLUMN knowledge_document.content_type IS '文档内容类型';
COMMENT ON COLUMN knowledge_document.content_size IS '文档字节数';
COMMENT ON COLUMN knowledge_document.content_hash IS '文档内容 SHA-256 哈希';
COMMENT ON COLUMN knowledge_document.processing_status IS '文档处理状态';
COMMENT ON COLUMN knowledge_document.failed_stage IS '最近失败阶段';
COMMENT ON COLUMN knowledge_document.error_summary IS '已脱敏错误摘要';
COMMENT ON COLUMN knowledge_document.active_index_version IS '文档活动索引版本';
COMMENT ON COLUMN knowledge_document.created_at IS '创建时间';
COMMENT ON COLUMN knowledge_document.updated_at IS '更新时间';

CREATE TABLE knowledge_chunk (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    document_id BIGINT NOT NULL,
    index_version BIGINT NOT NULL,
    heading_path VARCHAR(1000),
    content TEXT NOT NULL,
    position INTEGER NOT NULL,
    token_count INTEGER NOT NULL,
    content_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_chunk PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_chunk_document
        FOREIGN KEY (document_id) REFERENCES knowledge_document (id) ON DELETE CASCADE,
    CONSTRAINT uk_knowledge_chunk_document_version_position
        UNIQUE (document_id, index_version, position),
    CONSTRAINT ck_knowledge_chunk_position CHECK (position >= 0),
    CONSTRAINT ck_knowledge_chunk_token_count CHECK (token_count > 0)
);

COMMENT ON TABLE knowledge_chunk IS '知识文档分片';
COMMENT ON COLUMN knowledge_chunk.id IS '分片主键';
COMMENT ON COLUMN knowledge_chunk.document_id IS '所属文档主键';
COMMENT ON COLUMN knowledge_chunk.index_version IS '索引版本';
COMMENT ON COLUMN knowledge_chunk.heading_path IS '标题路径';
COMMENT ON COLUMN knowledge_chunk.content IS '用于引用的完整分片正文';
COMMENT ON COLUMN knowledge_chunk.position IS '分片在文档中的顺序位置';
COMMENT ON COLUMN knowledge_chunk.token_count IS 'cl100k_base Token 数';
COMMENT ON COLUMN knowledge_chunk.content_hash IS '分片正文 SHA-256 哈希';
COMMENT ON COLUMN knowledge_chunk.created_at IS '创建时间';

CREATE TABLE knowledge_chunk_index (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    chunk_id BIGINT NOT NULL,
    index_type VARCHAR(16) NOT NULL,
    index_text TEXT NOT NULL,
    embedding_model_config_id BIGINT NOT NULL,
    index_version BIGINT NOT NULL,
    text_hash VARCHAR(64) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_chunk_index PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_chunk_index_chunk
        FOREIGN KEY (chunk_id) REFERENCES knowledge_chunk (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_chunk_index_embedding_model
        FOREIGN KEY (embedding_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT uk_knowledge_chunk_index_chunk_type UNIQUE (chunk_id, index_type),
    CONSTRAINT ck_knowledge_chunk_index_type CHECK (index_type IN ('CONTENT', 'TITLE'))
);

CREATE INDEX idx_knowledge_chunk_index_trgm
    ON knowledge_chunk_index USING GIST (index_text gist_trgm_ops);
CREATE INDEX idx_knowledge_chunk_index_version
    ON knowledge_chunk_index (index_version);

COMMENT ON TABLE knowledge_chunk_index IS '知识分片检索索引';
COMMENT ON COLUMN knowledge_chunk_index.id IS '检索索引主键和向量记录标识';
COMMENT ON COLUMN knowledge_chunk_index.chunk_id IS '所属原始分片主键';
COMMENT ON COLUMN knowledge_chunk_index.index_type IS '索引类型';
COMMENT ON COLUMN knowledge_chunk_index.index_text IS '用于召回的索引文本';
COMMENT ON COLUMN knowledge_chunk_index.embedding_model_config_id IS '嵌入模型配置主键';
COMMENT ON COLUMN knowledge_chunk_index.index_version IS '索引版本';
COMMENT ON COLUMN knowledge_chunk_index.text_hash IS '索引文本 SHA-256 哈希';
COMMENT ON COLUMN knowledge_chunk_index.created_at IS '创建时间';

CREATE TABLE knowledge_job (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    document_id BIGINT NOT NULL,
    job_type VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    stage VARCHAR(32) NOT NULL DEFAULT 'PARSING',
    index_version BIGINT NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMP WITH TIME ZONE,
    lease_until TIMESTAMP WITH TIME ZONE,
    heartbeat_at TIMESTAMP WITH TIME ZONE,
    worker_id VARCHAR(100),
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_knowledge_job PRIMARY KEY (id),
    CONSTRAINT fk_knowledge_job_document
        FOREIGN KEY (document_id) REFERENCES knowledge_document (id) ON DELETE CASCADE,
    CONSTRAINT uk_knowledge_job_document_version_type
        UNIQUE (document_id, index_version, job_type),
    CONSTRAINT ck_knowledge_job_type CHECK (job_type IN ('PROCESS_DOCUMENT')),
    CONSTRAINT ck_knowledge_job_status CHECK (
        status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED')
    ),
    CONSTRAINT ck_knowledge_job_stage CHECK (
        stage IN ('PARSING', 'CHUNKING', 'INDEXING', 'COMPLETED')
    ),
    CONSTRAINT ck_knowledge_job_attempt_count CHECK (attempt_count BETWEEN 0 AND 3)
);

CREATE INDEX idx_knowledge_job_claim
    ON knowledge_job (status, available_at, lease_until, id);

COMMENT ON TABLE knowledge_job IS '知识文档异步处理任务';
COMMENT ON COLUMN knowledge_job.id IS '任务主键';
COMMENT ON COLUMN knowledge_job.document_id IS '待处理文档主键';
COMMENT ON COLUMN knowledge_job.job_type IS '任务类型';
COMMENT ON COLUMN knowledge_job.status IS '任务状态';
COMMENT ON COLUMN knowledge_job.stage IS '当前处理阶段';
COMMENT ON COLUMN knowledge_job.index_version IS '本次构建的索引版本';
COMMENT ON COLUMN knowledge_job.attempt_count IS '已经领取执行的次数';
COMMENT ON COLUMN knowledge_job.available_at IS '最早可领取时间';
COMMENT ON COLUMN knowledge_job.claimed_at IS '最近领取时间';
COMMENT ON COLUMN knowledge_job.lease_until IS '任务租约截止时间';
COMMENT ON COLUMN knowledge_job.heartbeat_at IS '工作线程最近心跳时间';
COMMENT ON COLUMN knowledge_job.worker_id IS '当前工作线程标识';
COMMENT ON COLUMN knowledge_job.error_summary IS '已脱敏错误摘要';
COMMENT ON COLUMN knowledge_job.created_at IS '创建时间';
COMMENT ON COLUMN knowledge_job.updated_at IS '更新时间';
