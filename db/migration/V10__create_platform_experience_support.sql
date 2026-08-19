ALTER TABLE sys_user
    ADD COLUMN display_name VARCHAR(100);

COMMENT ON COLUMN sys_user.display_name IS '管理员展示名';

ALTER TABLE agent_conversation
    ADD COLUMN owner_user_id BIGINT,
    ADD COLUMN title VARCHAR(100) NOT NULL DEFAULT '新对话',
    ADD CONSTRAINT fk_agent_conversation_owner_user
        FOREIGN KEY (owner_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT;

CREATE INDEX idx_agent_conversation_owner_updated
    ON agent_conversation (owner_user_id, updated_at DESC, id DESC);

COMMENT ON COLUMN agent_conversation.owner_user_id IS '门户会话所属管理员主键，公开匿名会话为空';
COMMENT ON COLUMN agent_conversation.title IS '会话标题';
COMMENT ON CONSTRAINT fk_agent_conversation_owner_user ON agent_conversation
    IS '门户会话所属管理员外键，禁止删除仍有关联会话的管理员';
COMMENT ON INDEX idx_agent_conversation_owner_updated
    IS '按管理员和最近活动时间查询门户会话';

ALTER TABLE agent_message
    ADD COLUMN run_id BIGINT,
    ADD COLUMN citations JSONB NOT NULL DEFAULT '[]'::JSONB,
    ADD CONSTRAINT fk_agent_message_run
        FOREIGN KEY (run_id) REFERENCES agent_run (id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_agent_message_citations_array
        CHECK (jsonb_typeof(citations) = 'array');

COMMENT ON COLUMN agent_message.run_id IS '助手消息关联的运行主键，用户消息为空';
COMMENT ON COLUMN agent_message.citations IS '已脱敏的知识引用展示信息';
COMMENT ON CONSTRAINT fk_agent_message_run ON agent_message
    IS '消息关联运行外键，运行删除后保留消息';
COMMENT ON CONSTRAINT ck_agent_message_citations_array ON agent_message
    IS '限制消息引用必须使用 JSON 数组结构';

ALTER TABLE knowledge_document
    DROP CONSTRAINT ck_knowledge_document_status,
    ADD CONSTRAINT ck_knowledge_document_status CHECK (
        processing_status IN (
            'UPLOADING',
            'PENDING',
            'PARSING',
            'CHUNKING',
            'INDEXING',
            'AVAILABLE',
            'FAILED',
            'DELETING',
            'DELETE_FAILED',
            'DELETED'
        )
    );

COMMENT ON COLUMN knowledge_document.processing_status
    IS '文档处理状态，包含删除中、删除失败和已删除';
COMMENT ON CONSTRAINT ck_knowledge_document_status ON knowledge_document
    IS '限制文档处理和删除状态取值';

ALTER TABLE knowledge_job
    DROP CONSTRAINT ck_knowledge_job_type,
    DROP CONSTRAINT ck_knowledge_job_stage,
    DROP CONSTRAINT ck_knowledge_job_target_model,
    ADD CONSTRAINT ck_knowledge_job_type CHECK (
        job_type IN ('PROCESS_DOCUMENT', 'REBUILD_INDEX', 'DELETE_DOCUMENT')
    ),
    ADD CONSTRAINT ck_knowledge_job_stage CHECK (
        (
            job_type IN ('PROCESS_DOCUMENT', 'REBUILD_INDEX')
            AND stage IN ('PARSING', 'CHUNKING', 'INDEXING', 'COMPLETED')
        )
        OR
        (
            job_type = 'DELETE_DOCUMENT'
            AND stage IN (
                'CLEANING_VECTOR',
                'CLEANING_OBJECT',
                'CLEANING_DATABASE',
                'COMPLETED'
            )
        )
    ),
    ADD CONSTRAINT ck_knowledge_job_target_model CHECK (
        (job_type IN ('PROCESS_DOCUMENT', 'DELETE_DOCUMENT')
            AND target_embedding_model_config_id IS NULL)
        OR
        (job_type = 'REBUILD_INDEX'
            AND target_embedding_model_config_id IS NOT NULL)
    );

COMMENT ON COLUMN knowledge_job.job_type
    IS '任务类型，包含文档处理、索引重建和文档删除';
COMMENT ON COLUMN knowledge_job.stage
    IS '当前处理阶段，删除任务依次清理向量、对象和数据库';
COMMENT ON CONSTRAINT ck_knowledge_job_type ON knowledge_job
    IS '限制知识任务类型取值';
COMMENT ON CONSTRAINT ck_knowledge_job_stage ON knowledge_job
    IS '限制各类知识任务只能使用对应处理阶段';
COMMENT ON CONSTRAINT ck_knowledge_job_target_model ON knowledge_job
    IS '限制索引重建任务必须指定目标模型，其他任务不得指定';
