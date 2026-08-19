CREATE TABLE knowledge_index_version (
    knowledge_base_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    embedding_model_config_id BIGINT NOT NULL,
    vector_store_type VARCHAR(16) NOT NULL DEFAULT 'PGVECTOR',
    vector_dimension INTEGER NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'BUILDING',
    expected_document_count INTEGER NOT NULL,
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    activated_at TIMESTAMP WITH TIME ZONE,
    CONSTRAINT pk_knowledge_index_version
        PRIMARY KEY (knowledge_base_id, version),
    CONSTRAINT fk_knowledge_index_version_base
        FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id) ON DELETE CASCADE,
    CONSTRAINT fk_knowledge_index_version_model
        FOREIGN KEY (embedding_model_config_id) REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    CONSTRAINT ck_knowledge_index_version_number CHECK (version > 0),
    CONSTRAINT ck_knowledge_index_version_dimension
        CHECK (vector_dimension = ${vectorDimension}),
    CONSTRAINT ck_knowledge_index_version_store CHECK (vector_store_type = 'PGVECTOR'),
    CONSTRAINT ck_knowledge_index_version_status
        CHECK (status IN ('BUILDING', 'ACTIVE', 'FAILED', 'SUPERSEDED')),
    CONSTRAINT ck_knowledge_index_version_document_count
        CHECK (expected_document_count >= 0)
);

CREATE UNIQUE INDEX uk_knowledge_index_version_active
    ON knowledge_index_version (knowledge_base_id)
    WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX uk_knowledge_index_version_building
    ON knowledge_index_version (knowledge_base_id)
    WHERE status = 'BUILDING';

COMMENT ON TABLE knowledge_index_version IS '知识库索引版本';
COMMENT ON COLUMN knowledge_index_version.knowledge_base_id IS '所属知识库主键';
COMMENT ON COLUMN knowledge_index_version.version IS '索引版本号';
COMMENT ON COLUMN knowledge_index_version.embedding_model_config_id IS '本版本使用的嵌入模型配置主键';
COMMENT ON COLUMN knowledge_index_version.vector_store_type IS '本版本使用的向量存储类型';
COMMENT ON COLUMN knowledge_index_version.vector_dimension IS '本版本固定的向量维度';
COMMENT ON COLUMN knowledge_index_version.status IS '索引版本状态';
COMMENT ON COLUMN knowledge_index_version.expected_document_count IS '本版本预期完成的文档数量';
COMMENT ON COLUMN knowledge_index_version.error_summary IS '已脱敏的构建错误摘要';
COMMENT ON COLUMN knowledge_index_version.created_at IS '创建时间';
COMMENT ON COLUMN knowledge_index_version.activated_at IS '切换为活动版本的时间';

CREATE TABLE vector_record (
    namespace VARCHAR(32) NOT NULL,
    scope_id BIGINT NOT NULL,
    record_id BIGINT NOT NULL,
    index_version BIGINT NOT NULL,
    embedding_model_config_id BIGINT NOT NULL,
    embedding VECTOR(${vectorDimension}) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_vector_record
        PRIMARY KEY (namespace, scope_id, index_version, record_id),
    CONSTRAINT ck_vector_record_scope CHECK (scope_id > 0),
    CONSTRAINT ck_vector_record_id CHECK (record_id > 0),
    CONSTRAINT ck_vector_record_version CHECK (index_version > 0),
    CONSTRAINT ck_vector_record_model CHECK (embedding_model_config_id > 0)
);

CREATE INDEX idx_vector_record_scope_version
    ON vector_record (namespace, scope_id, index_version);
CREATE INDEX idx_vector_record_embedding_hnsw
    ON vector_record USING HNSW (embedding vector_cosine_ops);

COMMENT ON TABLE vector_record IS '向量存储记录';
COMMENT ON COLUMN vector_record.namespace IS '业务命名空间';
COMMENT ON COLUMN vector_record.scope_id IS '命名空间内的数据范围主键';
COMMENT ON COLUMN vector_record.record_id IS '业务检索索引记录主键';
COMMENT ON COLUMN vector_record.index_version IS '所属索引版本';
COMMENT ON COLUMN vector_record.embedding_model_config_id IS '生成向量的嵌入模型配置主键';
COMMENT ON COLUMN vector_record.embedding IS '部署配置维度的嵌入向量';
COMMENT ON COLUMN vector_record.created_at IS '创建时间';
COMMENT ON COLUMN vector_record.updated_at IS '更新时间';
