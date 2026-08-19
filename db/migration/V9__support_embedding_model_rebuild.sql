ALTER TABLE knowledge_base
    ADD COLUMN pending_embedding_model_config_id BIGINT,
    ADD COLUMN embedding_rebuild_status VARCHAR(16) NOT NULL DEFAULT 'IDLE',
    ADD COLUMN embedding_rebuild_error_summary VARCHAR(512),
    ADD CONSTRAINT fk_knowledge_base_pending_embedding_model
        FOREIGN KEY (pending_embedding_model_config_id)
        REFERENCES sys_model_config (id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_knowledge_base_embedding_rebuild_status
        CHECK (embedding_rebuild_status IN ('IDLE', 'PENDING', 'RUNNING', 'FAILED')),
    ADD CONSTRAINT ck_knowledge_base_embedding_rebuild_state CHECK (
        (embedding_rebuild_status = 'IDLE'
            AND pending_embedding_model_config_id IS NULL
            AND embedding_rebuild_error_summary IS NULL)
        OR
        (embedding_rebuild_status IN ('PENDING', 'RUNNING')
            AND pending_embedding_model_config_id IS NOT NULL
            AND embedding_rebuild_error_summary IS NULL)
        OR
        (embedding_rebuild_status = 'FAILED'
            AND pending_embedding_model_config_id IS NOT NULL
            AND embedding_rebuild_error_summary IS NOT NULL)
    );

COMMENT ON COLUMN knowledge_base.pending_embedding_model_config_id
    IS '等待重建并切换的嵌入模型配置主键';
COMMENT ON COLUMN knowledge_base.embedding_rebuild_status IS '嵌入索引重建状态';
COMMENT ON COLUMN knowledge_base.embedding_rebuild_error_summary IS '嵌入索引重建失败摘要';

ALTER TABLE knowledge_job
    ADD COLUMN target_embedding_model_config_id BIGINT,
    ADD CONSTRAINT fk_knowledge_job_target_embedding_model
        FOREIGN KEY (target_embedding_model_config_id)
        REFERENCES sys_model_config (id) ON DELETE RESTRICT;

ALTER TABLE knowledge_job
    DROP CONSTRAINT ck_knowledge_job_type,
    ADD CONSTRAINT ck_knowledge_job_type
        CHECK (job_type IN ('PROCESS_DOCUMENT', 'REBUILD_INDEX')),
    ADD CONSTRAINT ck_knowledge_job_target_model CHECK (
        (job_type = 'PROCESS_DOCUMENT' AND target_embedding_model_config_id IS NULL)
        OR
        (job_type = 'REBUILD_INDEX' AND target_embedding_model_config_id IS NOT NULL)
    );

COMMENT ON COLUMN knowledge_job.target_embedding_model_config_id
    IS '索引重建任务的目标嵌入模型配置主键';
