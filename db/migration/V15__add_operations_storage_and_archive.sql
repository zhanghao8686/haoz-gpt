CREATE TABLE sys_external_service_config (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    service_type VARCHAR(16) NOT NULL,
    provider_code VARCHAR(64) NOT NULL,
    base_url VARCHAR(2000) NOT NULL,
    encrypted_credential TEXT,
    config_schema_version INTEGER NOT NULL DEFAULT 1,
    config_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    status VARCHAR(16) NOT NULL DEFAULT 'DISABLED',
    test_status VARCHAR(16) NOT NULL DEFAULT 'UNTESTED',
    last_tested_at TIMESTAMP WITH TIME ZONE,
    error_summary VARCHAR(512),
    created_by_user_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_external_service_config PRIMARY KEY (id),
    CONSTRAINT uk_sys_external_service_type_name UNIQUE (service_type, name),
    CONSTRAINT fk_sys_external_service_config_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_external_service_config_type
        CHECK (service_type IN ('MINERU', 'ASR', 'TTS')),
    CONSTRAINT ck_sys_external_service_config_identity
        CHECK (
            BTRIM(name) <> ''
            AND BTRIM(provider_code) <> ''
            AND BTRIM(base_url) <> ''
        ),
    CONSTRAINT ck_sys_external_service_config_json
        CHECK (
            config_schema_version > 0
            AND JSONB_TYPEOF(config_json) = 'object'
        ),
    CONSTRAINT ck_sys_external_service_config_status
        CHECK (status IN ('ENABLED', 'DISABLED')),
    CONSTRAINT ck_sys_external_service_config_test_status
        CHECK (test_status IN ('UNTESTED', 'SUCCEEDED', 'FAILED'))
);

CREATE INDEX idx_sys_external_service_type
    ON sys_external_service_config (
        service_type, status, updated_at DESC, id DESC
    );

COMMENT ON TABLE sys_external_service_config IS 'MinerU、语音识别和语音合成外部服务配置';
COMMENT ON COLUMN sys_external_service_config.id IS '外部服务配置主键';
COMMENT ON COLUMN sys_external_service_config.name IS '外部服务配置名称';
COMMENT ON COLUMN sys_external_service_config.service_type IS '外部服务类型';
COMMENT ON COLUMN sys_external_service_config.provider_code IS '编译期供应商适配器编码';
COMMENT ON COLUMN sys_external_service_config.base_url IS '外部服务基础地址';
COMMENT ON COLUMN sys_external_service_config.encrypted_credential IS '服务凭证密文';
COMMENT ON COLUMN sys_external_service_config.config_schema_version IS '非敏感配置结构版本';
COMMENT ON COLUMN sys_external_service_config.config_json IS '非敏感服务参数';
COMMENT ON COLUMN sys_external_service_config.status IS '外部服务启停状态';
COMMENT ON COLUMN sys_external_service_config.test_status IS '最近连接测试状态';
COMMENT ON COLUMN sys_external_service_config.last_tested_at IS '最近连接测试时间';
COMMENT ON COLUMN sys_external_service_config.error_summary IS '最近脱敏错误摘要';
COMMENT ON COLUMN sys_external_service_config.created_by_user_id IS '创建管理员主键';
COMMENT ON COLUMN sys_external_service_config.created_at IS '创建时间';
COMMENT ON COLUMN sys_external_service_config.updated_at IS '更新时间';
COMMENT ON CONSTRAINT uk_sys_external_service_type_name
    ON sys_external_service_config IS '限制同类外部服务配置名称唯一';
COMMENT ON CONSTRAINT fk_sys_external_service_config_creator
    ON sys_external_service_config IS '外部服务配置创建管理员';
COMMENT ON CONSTRAINT ck_sys_external_service_config_type
    ON sys_external_service_config IS '限制外部服务类型';
COMMENT ON CONSTRAINT ck_sys_external_service_config_identity
    ON sys_external_service_config IS '限制外部服务名称、适配器和地址不能为空';
COMMENT ON CONSTRAINT ck_sys_external_service_config_json
    ON sys_external_service_config IS '限制外部服务配置版本和 JSON 类型';
COMMENT ON CONSTRAINT ck_sys_external_service_config_status
    ON sys_external_service_config IS '限制外部服务启停状态';
COMMENT ON CONSTRAINT ck_sys_external_service_config_test_status
    ON sys_external_service_config IS '限制外部服务连接测试状态';
COMMENT ON INDEX idx_sys_external_service_type
    IS '按类型、状态和更新时间选择外部服务配置';

CREATE TABLE sys_operation_task (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    task_type VARCHAR(32) NOT NULL,
    resource_type VARCHAR(64),
    resource_id VARCHAR(128),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    stage VARCHAR(32),
    progress_current BIGINT NOT NULL DEFAULT 0,
    progress_total BIGINT,
    request_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    result_summary JSONB,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    available_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_at TIMESTAMP WITH TIME ZONE,
    lease_until TIMESTAMP WITH TIME ZONE,
    heartbeat_at TIMESTAMP WITH TIME ZONE,
    worker_id VARCHAR(100),
    cancel_requested_at TIMESTAMP WITH TIME ZONE,
    cancelled_by_user_id BIGINT,
    cancel_reason VARCHAR(500),
    error_summary VARCHAR(512),
    created_by_user_id BIGINT NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_operation_task PRIMARY KEY (id),
    CONSTRAINT fk_sys_operation_task_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_operation_task_cancelled_user
        FOREIGN KEY (cancelled_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT ck_sys_operation_task_type CHECK (
        task_type IN (
            'STORAGE_SCAN',
            'STORAGE_CLEANUP',
            'ARCHIVE_EXPORT',
            'ARCHIVE_PURGE',
            'ARCHIVE_RESTORE',
            'EXTERNAL_SERVICE_TEST'
        )
    ),
    CONSTRAINT ck_sys_operation_task_resource CHECK (
        (resource_type IS NULL AND resource_id IS NULL)
        OR (resource_type IS NOT NULL AND resource_id IS NOT NULL)
    ),
    CONSTRAINT ck_sys_operation_task_status
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_sys_operation_task_json CHECK (
        JSONB_TYPEOF(request_json) = 'object'
        AND (result_summary IS NULL OR JSONB_TYPEOF(result_summary) = 'object')
    ),
    CONSTRAINT ck_sys_operation_task_progress CHECK (
        progress_current >= 0
        AND (progress_total IS NULL OR progress_total >= 0)
        AND (progress_total IS NULL OR progress_current <= progress_total)
        AND attempt_count >= 0
    ),
    CONSTRAINT ck_sys_operation_task_cancel CHECK (
        (
            cancel_requested_at IS NULL
            AND cancelled_by_user_id IS NULL
            AND cancel_reason IS NULL
        )
        OR (
            cancel_requested_at IS NOT NULL
            AND cancel_reason IS NOT NULL
            AND BTRIM(cancel_reason) <> ''
        )
    )
);

CREATE INDEX idx_sys_operation_task_claim
    ON sys_operation_task (status, available_at, lease_until, id);
CREATE INDEX idx_sys_operation_task_management
    ON sys_operation_task (task_type, status, created_at DESC, id DESC);

COMMENT ON TABLE sys_operation_task IS '存储治理、归档恢复和外部服务测试运维任务';
COMMENT ON COLUMN sys_operation_task.id IS '运维任务主键';
COMMENT ON COLUMN sys_operation_task.task_type IS '运维任务类型';
COMMENT ON COLUMN sys_operation_task.resource_type IS '关联业务资源类型';
COMMENT ON COLUMN sys_operation_task.resource_id IS '关联业务资源标识';
COMMENT ON COLUMN sys_operation_task.status IS '运维任务状态';
COMMENT ON COLUMN sys_operation_task.stage IS '当前执行阶段';
COMMENT ON COLUMN sys_operation_task.progress_current IS '当前处理数量';
COMMENT ON COLUMN sys_operation_task.progress_total IS '预计处理总量';
COMMENT ON COLUMN sys_operation_task.request_json IS '非敏感任务请求参数';
COMMENT ON COLUMN sys_operation_task.result_summary IS '脱敏任务结果摘要';
COMMENT ON COLUMN sys_operation_task.attempt_count IS '任务领取次数';
COMMENT ON COLUMN sys_operation_task.available_at IS '最早可领取时间';
COMMENT ON COLUMN sys_operation_task.claimed_at IS '最近领取时间';
COMMENT ON COLUMN sys_operation_task.lease_until IS '任务租约截止时间';
COMMENT ON COLUMN sys_operation_task.heartbeat_at IS '最近工作线程心跳时间';
COMMENT ON COLUMN sys_operation_task.worker_id IS '当前工作线程标识';
COMMENT ON COLUMN sys_operation_task.cancel_requested_at IS '取消请求时间';
COMMENT ON COLUMN sys_operation_task.cancelled_by_user_id IS '取消管理员主键';
COMMENT ON COLUMN sys_operation_task.cancel_reason IS '取消原因';
COMMENT ON COLUMN sys_operation_task.error_summary IS '脱敏失败摘要';
COMMENT ON COLUMN sys_operation_task.created_by_user_id IS '发起管理员主键';
COMMENT ON COLUMN sys_operation_task.started_at IS '任务开始时间';
COMMENT ON COLUMN sys_operation_task.completed_at IS '任务结束时间';
COMMENT ON COLUMN sys_operation_task.created_at IS '任务创建时间';
COMMENT ON COLUMN sys_operation_task.updated_at IS '任务更新时间';
COMMENT ON CONSTRAINT fk_sys_operation_task_creator
    ON sys_operation_task IS '运维任务发起管理员';
COMMENT ON CONSTRAINT fk_sys_operation_task_cancelled_user
    ON sys_operation_task IS '运维任务取消管理员';
COMMENT ON CONSTRAINT ck_sys_operation_task_type
    ON sys_operation_task IS '限制运维任务类型';
COMMENT ON CONSTRAINT ck_sys_operation_task_resource
    ON sys_operation_task IS '限制关联资源类型和标识同时存在';
COMMENT ON CONSTRAINT ck_sys_operation_task_status
    ON sys_operation_task IS '限制运维任务状态';
COMMENT ON CONSTRAINT ck_sys_operation_task_json
    ON sys_operation_task IS '限制运维任务请求和结果为 JSON 对象';
COMMENT ON CONSTRAINT ck_sys_operation_task_progress
    ON sys_operation_task IS '限制任务进度和领取次数为有效非负值';
COMMENT ON CONSTRAINT ck_sys_operation_task_cancel
    ON sys_operation_task IS '取消后保留时间和原因，管理员删除后仍保留审计事实';
COMMENT ON INDEX idx_sys_operation_task_claim
    IS '按状态、可用时间和租约领取运维任务';
COMMENT ON INDEX idx_sys_operation_task_management
    IS '按任务类型、状态和创建时间查询运维任务';

CREATE TABLE sys_storage_scan (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    operation_task_id BIGINT NOT NULL,
    scan_type VARCHAR(20) NOT NULL,
    storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
    bucket VARCHAR(128),
    object_prefix VARCHAR(512),
    manifest_bucket VARCHAR(128),
    manifest_object_key VARCHAR(512),
    manifest_hash CHAR(64),
    object_count BIGINT NOT NULL DEFAULT 0,
    total_size BIGINT NOT NULL DEFAULT 0,
    reference_count BIGINT NOT NULL DEFAULT 0,
    missing_count BIGINT NOT NULL DEFAULT 0,
    orphan_count BIGINT NOT NULL DEFAULT 0,
    snapshot_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_storage_scan PRIMARY KEY (id),
    CONSTRAINT uk_sys_storage_scan_task UNIQUE (operation_task_id),
    CONSTRAINT fk_sys_storage_scan_task
        FOREIGN KEY (operation_task_id)
        REFERENCES sys_operation_task (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_storage_scan_type
        CHECK (scan_type IN ('SNAPSHOT', 'CONSISTENCY')),
    CONSTRAINT ck_sys_storage_scan_storage
        CHECK (storage_type = 'MINIO'),
    CONSTRAINT ck_sys_storage_scan_manifest CHECK (
        (
            manifest_bucket IS NULL
            AND manifest_object_key IS NULL
            AND manifest_hash IS NULL
        )
        OR (
            manifest_bucket IS NOT NULL
            AND manifest_object_key IS NOT NULL
            AND manifest_hash IS NOT NULL
            AND manifest_hash ~ '^[0-9a-fA-F]{64}$'
        )
    ),
    CONSTRAINT ck_sys_storage_scan_counts CHECK (
        object_count >= 0
        AND total_size >= 0
        AND reference_count >= 0
        AND missing_count >= 0
        AND orphan_count >= 0
    )
);

CREATE INDEX idx_sys_storage_scan_created
    ON sys_storage_scan (scan_type, created_at DESC, id DESC);

COMMENT ON TABLE sys_storage_scan IS 'MinIO 对象清单和一致性扫描汇总';
COMMENT ON COLUMN sys_storage_scan.id IS '存储扫描主键';
COMMENT ON COLUMN sys_storage_scan.operation_task_id IS '关联运维任务主键';
COMMENT ON COLUMN sys_storage_scan.scan_type IS '存储扫描类型';
COMMENT ON COLUMN sys_storage_scan.storage_type IS '对象存储类型';
COMMENT ON COLUMN sys_storage_scan.bucket IS '扫描范围 Bucket';
COMMENT ON COLUMN sys_storage_scan.object_prefix IS '扫描对象前缀';
COMMENT ON COLUMN sys_storage_scan.manifest_bucket IS '清单对象所在 Bucket';
COMMENT ON COLUMN sys_storage_scan.manifest_object_key IS '清单对象 Key';
COMMENT ON COLUMN sys_storage_scan.manifest_hash IS '清单内容 SHA-256 哈希';
COMMENT ON COLUMN sys_storage_scan.object_count IS '对象数量';
COMMENT ON COLUMN sys_storage_scan.total_size IS '对象总字节数';
COMMENT ON COLUMN sys_storage_scan.reference_count IS '有效数据库引用数量';
COMMENT ON COLUMN sys_storage_scan.missing_count IS '缺失对象问题数量';
COMMENT ON COLUMN sys_storage_scan.orphan_count IS '孤儿对象问题数量';
COMMENT ON COLUMN sys_storage_scan.snapshot_at IS '对象清单快照时间';
COMMENT ON COLUMN sys_storage_scan.created_at IS '扫描记录创建时间';
COMMENT ON CONSTRAINT uk_sys_storage_scan_task
    ON sys_storage_scan IS '限制一条运维任务只关联一次存储扫描';
COMMENT ON CONSTRAINT fk_sys_storage_scan_task
    ON sys_storage_scan IS '存储扫描关联运维任务';
COMMENT ON CONSTRAINT ck_sys_storage_scan_type
    ON sys_storage_scan IS '限制存储扫描类型';
COMMENT ON CONSTRAINT ck_sys_storage_scan_storage
    ON sys_storage_scan IS '首期只允许 MinIO 对象存储';
COMMENT ON CONSTRAINT ck_sys_storage_scan_manifest
    ON sys_storage_scan IS '限制清单对象定位和哈希同时存在';
COMMENT ON CONSTRAINT ck_sys_storage_scan_counts
    ON sys_storage_scan IS '限制扫描计数和容量不能为负数';
COMMENT ON INDEX idx_sys_storage_scan_created
    IS '按扫描类型和创建时间查询存储扫描历史';

CREATE TABLE sys_storage_issue (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    scan_id BIGINT NOT NULL,
    issue_type VARCHAR(16) NOT NULL,
    storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
    bucket VARCHAR(128) NOT NULL,
    object_key VARCHAR(512) NOT NULL,
    object_size BIGINT,
    resource_module VARCHAR(16),
    resource_type VARCHAR(64),
    resource_id VARCHAR(128),
    status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
    resolution_note TEXT,
    resolved_by_user_id BIGINT,
    resolved_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_storage_issue PRIMARY KEY (id),
    CONSTRAINT fk_sys_storage_issue_scan
        FOREIGN KEY (scan_id) REFERENCES sys_storage_scan (id) ON DELETE CASCADE,
    CONSTRAINT fk_sys_storage_issue_resolved_user
        FOREIGN KEY (resolved_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT ck_sys_storage_issue_type
        CHECK (issue_type IN ('MISSING', 'ORPHAN')),
    CONSTRAINT ck_sys_storage_issue_storage
        CHECK (storage_type = 'MINIO'),
    CONSTRAINT ck_sys_storage_issue_status
        CHECK (status IN ('OPEN', 'IGNORED', 'CLEANUP_REQUESTED', 'RESOLVED')),
    CONSTRAINT ck_sys_storage_issue_size
        CHECK (object_size IS NULL OR object_size >= 0),
    CONSTRAINT ck_sys_storage_issue_resource CHECK (
        (
            resource_module IS NULL
            AND resource_type IS NULL
            AND resource_id IS NULL
        )
        OR (
            resource_module IN ('SYSTEM', 'KNOWLEDGE', 'AGENT')
            AND resource_type IS NOT NULL
            AND resource_id IS NOT NULL
        )
        AND (
            issue_type = 'ORPHAN'
            OR (
                resource_module IS NOT NULL
                AND resource_type IS NOT NULL
                AND resource_id IS NOT NULL
            )
        )
    )
);

CREATE UNIQUE INDEX uk_sys_storage_issue_identity
    ON sys_storage_issue (
        scan_id,
        issue_type,
        bucket,
        object_key,
        COALESCE(resource_module, ''),
        COALESCE(resource_type, ''),
        COALESCE(resource_id, '')
    );
CREATE INDEX idx_sys_storage_issue_management
    ON sys_storage_issue (status, issue_type, updated_at DESC, id DESC);
CREATE INDEX idx_sys_storage_issue_object
    ON sys_storage_issue (bucket, object_key);

COMMENT ON TABLE sys_storage_issue IS '对象存储缺失或孤儿问题';
COMMENT ON COLUMN sys_storage_issue.id IS '存储问题主键';
COMMENT ON COLUMN sys_storage_issue.scan_id IS '来源存储扫描主键';
COMMENT ON COLUMN sys_storage_issue.issue_type IS '存储问题类型';
COMMENT ON COLUMN sys_storage_issue.storage_type IS '对象存储类型';
COMMENT ON COLUMN sys_storage_issue.bucket IS '问题对象 Bucket';
COMMENT ON COLUMN sys_storage_issue.object_key IS '问题对象 Key';
COMMENT ON COLUMN sys_storage_issue.object_size IS '对象字节数';
COMMENT ON COLUMN sys_storage_issue.resource_module IS '业务资源所属模块';
COMMENT ON COLUMN sys_storage_issue.resource_type IS '业务资源类型';
COMMENT ON COLUMN sys_storage_issue.resource_id IS '业务资源标识';
COMMENT ON COLUMN sys_storage_issue.status IS '存储问题处置状态';
COMMENT ON COLUMN sys_storage_issue.resolution_note IS '存储问题处置备注';
COMMENT ON COLUMN sys_storage_issue.resolved_by_user_id IS '处置管理员主键';
COMMENT ON COLUMN sys_storage_issue.resolved_at IS '处置时间';
COMMENT ON COLUMN sys_storage_issue.created_at IS '问题发现时间';
COMMENT ON COLUMN sys_storage_issue.updated_at IS '问题更新时间';
COMMENT ON CONSTRAINT fk_sys_storage_issue_scan
    ON sys_storage_issue IS '存储问题关联来源扫描';
COMMENT ON CONSTRAINT fk_sys_storage_issue_resolved_user
    ON sys_storage_issue IS '存储问题处置管理员';
COMMENT ON CONSTRAINT ck_sys_storage_issue_type
    ON sys_storage_issue IS '限制存储问题类型';
COMMENT ON CONSTRAINT ck_sys_storage_issue_storage
    ON sys_storage_issue IS '首期只允许 MinIO 对象存储';
COMMENT ON CONSTRAINT ck_sys_storage_issue_status
    ON sys_storage_issue IS '限制存储问题处置状态';
COMMENT ON CONSTRAINT ck_sys_storage_issue_size
    ON sys_storage_issue IS '限制对象大小不能为负数';
COMMENT ON CONSTRAINT ck_sys_storage_issue_resource
    ON sys_storage_issue IS '限制缺失对象必须关联完整业务资源';
COMMENT ON INDEX uk_sys_storage_issue_identity
    IS '防止同次扫描重复记录同一存储问题';
COMMENT ON INDEX idx_sys_storage_issue_management
    IS '按状态、类型和更新时间查询存储问题';
COMMENT ON INDEX idx_sys_storage_issue_object
    IS '按 Bucket 和对象 Key 追踪问题历史';

CREATE TABLE sys_storage_cleanup_request (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    storage_issue_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING',
    request_reason VARCHAR(1000) NOT NULL,
    requested_by_user_id BIGINT NOT NULL,
    decision_by_user_id BIGINT,
    decision_note VARCHAR(1000),
    decided_at TIMESTAMP WITH TIME ZONE,
    retention_until TIMESTAMP WITH TIME ZONE,
    operation_task_id BIGINT,
    error_summary VARCHAR(512),
    executed_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_storage_cleanup_request PRIMARY KEY (id),
    CONSTRAINT uk_sys_storage_cleanup_operation_task UNIQUE (operation_task_id),
    CONSTRAINT fk_sys_storage_cleanup_issue
        FOREIGN KEY (storage_issue_id) REFERENCES sys_storage_issue (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_storage_cleanup_requester
        FOREIGN KEY (requested_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_storage_cleanup_decision_user
        FOREIGN KEY (decision_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_storage_cleanup_task
        FOREIGN KEY (operation_task_id)
        REFERENCES sys_operation_task (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_storage_cleanup_status CHECK (
        status IN (
            'PENDING',
            'APPROVED',
            'REJECTED',
            'WAITING_RETENTION',
            'RUNNING',
            'SUCCEEDED',
            'FAILED'
        )
    ),
    CONSTRAINT ck_sys_storage_cleanup_reason
        CHECK (BTRIM(request_reason) <> ''),
    CONSTRAINT ck_sys_storage_cleanup_decision CHECK (
        (
            status = 'PENDING'
            AND decision_by_user_id IS NULL
            AND decision_note IS NULL
            AND decided_at IS NULL
            AND retention_until IS NULL
        )
        OR (
            status = 'REJECTED'
            AND decided_at IS NOT NULL
            AND retention_until IS NULL
        )
        OR (
            status IN (
                'APPROVED',
                'WAITING_RETENTION',
                'RUNNING',
                'SUCCEEDED',
                'FAILED'
            )
            AND decided_at IS NOT NULL
            AND retention_until IS NOT NULL
        )
    )
);

CREATE UNIQUE INDEX uk_sys_storage_cleanup_active
    ON sys_storage_cleanup_request (storage_issue_id)
    WHERE status IN ('PENDING', 'APPROVED', 'WAITING_RETENTION', 'RUNNING');
CREATE INDEX idx_sys_storage_cleanup_due
    ON sys_storage_cleanup_request (status, retention_until, id);

COMMENT ON TABLE sys_storage_cleanup_request IS '孤儿对象清理申请、审批和执行记录';
COMMENT ON COLUMN sys_storage_cleanup_request.id IS '存储清理申请主键';
COMMENT ON COLUMN sys_storage_cleanup_request.storage_issue_id IS '关联孤儿对象问题主键';
COMMENT ON COLUMN sys_storage_cleanup_request.status IS '清理申请和执行状态';
COMMENT ON COLUMN sys_storage_cleanup_request.request_reason IS '清理申请原因';
COMMENT ON COLUMN sys_storage_cleanup_request.requested_by_user_id IS '申请管理员主键';
COMMENT ON COLUMN sys_storage_cleanup_request.decision_by_user_id IS '审批管理员主键';
COMMENT ON COLUMN sys_storage_cleanup_request.decision_note IS '审批备注';
COMMENT ON COLUMN sys_storage_cleanup_request.decided_at IS '审批时间';
COMMENT ON COLUMN sys_storage_cleanup_request.retention_until IS '最早允许删除时间';
COMMENT ON COLUMN sys_storage_cleanup_request.operation_task_id IS '清理执行运维任务主键';
COMMENT ON COLUMN sys_storage_cleanup_request.error_summary IS '清理失败脱敏摘要';
COMMENT ON COLUMN sys_storage_cleanup_request.executed_at IS '对象删除完成时间';
COMMENT ON COLUMN sys_storage_cleanup_request.created_at IS '申请时间';
COMMENT ON COLUMN sys_storage_cleanup_request.updated_at IS '清理记录更新时间';
COMMENT ON CONSTRAINT uk_sys_storage_cleanup_operation_task
    ON sys_storage_cleanup_request IS '限制一条运维任务只执行一个清理申请';
COMMENT ON CONSTRAINT fk_sys_storage_cleanup_issue
    ON sys_storage_cleanup_request IS '清理申请关联存储问题';
COMMENT ON CONSTRAINT fk_sys_storage_cleanup_requester
    ON sys_storage_cleanup_request IS '清理申请管理员';
COMMENT ON CONSTRAINT fk_sys_storage_cleanup_decision_user
    ON sys_storage_cleanup_request IS '清理审批管理员';
COMMENT ON CONSTRAINT fk_sys_storage_cleanup_task
    ON sys_storage_cleanup_request IS '清理申请关联执行任务';
COMMENT ON CONSTRAINT ck_sys_storage_cleanup_status
    ON sys_storage_cleanup_request IS '限制清理申请和执行状态';
COMMENT ON CONSTRAINT ck_sys_storage_cleanup_reason
    ON sys_storage_cleanup_request IS '限制清理申请原因不能为空';
COMMENT ON CONSTRAINT ck_sys_storage_cleanup_decision
    ON sys_storage_cleanup_request IS '审批后保留审批时间和保留期审计事实';
COMMENT ON INDEX uk_sys_storage_cleanup_active
    IS '限制一个存储问题只有一条活动清理申请';
COMMENT ON INDEX idx_sys_storage_cleanup_due
    IS '按状态和保留截止时间领取到期清理任务';

CREATE TABLE sys_archive_policy (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    name VARCHAR(100) NOT NULL,
    resource_type VARCHAR(64) NOT NULL,
    retention_days INTEGER NOT NULL,
    execution_mode VARCHAR(16) NOT NULL DEFAULT 'MANUAL',
    schedule_cron VARCHAR(100),
    selection_config JSONB NOT NULL DEFAULT '{}'::JSONB,
    storage_type VARCHAR(16) NOT NULL DEFAULT 'MINIO',
    archive_bucket VARCHAR(128) NOT NULL,
    archive_prefix VARCHAR(512) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    created_by_user_id BIGINT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_archive_policy PRIMARY KEY (id),
    CONSTRAINT uk_sys_archive_policy_name UNIQUE (name),
    CONSTRAINT fk_sys_archive_policy_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_archive_policy_identity CHECK (
        BTRIM(name) <> ''
        AND BTRIM(resource_type) <> ''
        AND BTRIM(archive_bucket) <> ''
        AND BTRIM(archive_prefix) <> ''
    ),
    CONSTRAINT ck_sys_archive_policy_retention
        CHECK (retention_days > 0),
    CONSTRAINT ck_sys_archive_policy_mode CHECK (
        (execution_mode = 'MANUAL' AND schedule_cron IS NULL)
        OR (
            execution_mode = 'SCHEDULED'
            AND schedule_cron IS NOT NULL
            AND BTRIM(schedule_cron) <> ''
        )
    ),
    CONSTRAINT ck_sys_archive_policy_selection
        CHECK (JSONB_TYPEOF(selection_config) = 'object'),
    CONSTRAINT ck_sys_archive_policy_storage
        CHECK (storage_type = 'MINIO')
);

CREATE INDEX idx_sys_archive_policy_enabled
    ON sys_archive_policy (enabled, resource_type, updated_at DESC, id DESC);

COMMENT ON TABLE sys_archive_policy IS '高增长业务资源冷存储归档策略';
COMMENT ON COLUMN sys_archive_policy.id IS '归档策略主键';
COMMENT ON COLUMN sys_archive_policy.name IS '归档策略名称';
COMMENT ON COLUMN sys_archive_policy.resource_type IS '注册归档器资源类型';
COMMENT ON COLUMN sys_archive_policy.retention_days IS '热数据保留天数';
COMMENT ON COLUMN sys_archive_policy.execution_mode IS '归档执行方式';
COMMENT ON COLUMN sys_archive_policy.schedule_cron IS '定时执行 Cron 表达式';
COMMENT ON COLUMN sys_archive_policy.selection_config IS '资源筛选配置';
COMMENT ON COLUMN sys_archive_policy.storage_type IS '冷存储类型';
COMMENT ON COLUMN sys_archive_policy.archive_bucket IS '冷存储 Bucket';
COMMENT ON COLUMN sys_archive_policy.archive_prefix IS '归档对象前缀';
COMMENT ON COLUMN sys_archive_policy.enabled IS '归档策略是否启用';
COMMENT ON COLUMN sys_archive_policy.created_by_user_id IS '创建管理员主键';
COMMENT ON COLUMN sys_archive_policy.created_at IS '创建时间';
COMMENT ON COLUMN sys_archive_policy.updated_at IS '更新时间';
COMMENT ON CONSTRAINT uk_sys_archive_policy_name
    ON sys_archive_policy IS '限制归档策略名称唯一';
COMMENT ON CONSTRAINT fk_sys_archive_policy_creator
    ON sys_archive_policy IS '归档策略创建管理员';
COMMENT ON CONSTRAINT ck_sys_archive_policy_identity
    ON sys_archive_policy IS '限制归档策略标识和存储位置不能为空';
COMMENT ON CONSTRAINT ck_sys_archive_policy_retention
    ON sys_archive_policy IS '限制热数据保留天数为正数';
COMMENT ON CONSTRAINT ck_sys_archive_policy_mode
    ON sys_archive_policy IS '限制手工和定时模式的 Cron 配置';
COMMENT ON CONSTRAINT ck_sys_archive_policy_selection
    ON sys_archive_policy IS '限制归档资源筛选配置为 JSON 对象';
COMMENT ON CONSTRAINT ck_sys_archive_policy_storage
    ON sys_archive_policy IS '首期只允许 MinIO 冷存储';
COMMENT ON INDEX idx_sys_archive_policy_enabled
    IS '按启用状态、资源类型和更新时间查询归档策略';

CREATE TABLE sys_archive_batch (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    policy_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PREVIEWED',
    range_start TIMESTAMP WITH TIME ZONE,
    range_end TIMESTAMP WITH TIME ZONE,
    item_count BIGINT NOT NULL DEFAULT 0,
    estimated_bytes BIGINT,
    manifest_bucket VARCHAR(128),
    manifest_object_key VARCHAR(512),
    manifest_hash CHAR(64),
    operation_task_id BIGINT,
    created_by_user_id BIGINT NOT NULL,
    approved_by_user_id BIGINT,
    approved_at TIMESTAMP WITH TIME ZONE,
    verified_at TIMESTAMP WITH TIME ZONE,
    completed_at TIMESTAMP WITH TIME ZONE,
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_archive_batch PRIMARY KEY (id),
    CONSTRAINT fk_sys_archive_batch_policy
        FOREIGN KEY (policy_id) REFERENCES sys_archive_policy (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_archive_batch_task
        FOREIGN KEY (operation_task_id)
        REFERENCES sys_operation_task (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_archive_batch_creator
        FOREIGN KEY (created_by_user_id) REFERENCES sys_user (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sys_archive_batch_approver
        FOREIGN KEY (approved_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    CONSTRAINT ck_sys_archive_batch_status CHECK (
        status IN (
            'PREVIEWED',
            'APPROVED',
            'EXPORTING',
            'VERIFIED',
            'PURGING',
            'SUCCEEDED',
            'FAILED'
        )
    ),
    CONSTRAINT ck_sys_archive_batch_range CHECK (
        (range_start IS NULL AND range_end IS NULL)
        OR (
            range_start IS NOT NULL
            AND range_end IS NOT NULL
            AND range_start <= range_end
        )
    ),
    CONSTRAINT ck_sys_archive_batch_counts CHECK (
        item_count >= 0
        AND (estimated_bytes IS NULL OR estimated_bytes >= 0)
    ),
    CONSTRAINT ck_sys_archive_batch_approval CHECK (
        status NOT IN ('APPROVED', 'EXPORTING')
        OR approved_at IS NOT NULL
    ),
    CONSTRAINT ck_sys_archive_batch_manifest CHECK (
        (
            manifest_bucket IS NULL
            AND manifest_object_key IS NULL
            AND manifest_hash IS NULL
        )
        OR (
            manifest_bucket IS NOT NULL
            AND manifest_object_key IS NOT NULL
            AND manifest_hash IS NOT NULL
            AND manifest_hash ~ '^[0-9a-fA-F]{64}$'
        )
    ),
    CONSTRAINT ck_sys_archive_batch_verified CHECK (
        status NOT IN ('VERIFIED', 'PURGING', 'SUCCEEDED')
        OR (
            approved_at IS NOT NULL
            AND
            manifest_bucket IS NOT NULL
            AND manifest_object_key IS NOT NULL
            AND manifest_hash IS NOT NULL
            AND verified_at IS NOT NULL
        )
    )
);

CREATE UNIQUE INDEX uk_sys_archive_batch_operation_task
    ON sys_archive_batch (operation_task_id)
    WHERE operation_task_id IS NOT NULL;
CREATE INDEX idx_sys_archive_batch_policy
    ON sys_archive_batch (policy_id, status, created_at DESC, id DESC);

COMMENT ON TABLE sys_archive_batch IS '归档预览、审批、导出校验和热数据清理批次';
COMMENT ON COLUMN sys_archive_batch.id IS '归档批次主键';
COMMENT ON COLUMN sys_archive_batch.policy_id IS '来源归档策略主键';
COMMENT ON COLUMN sys_archive_batch.status IS '归档批次状态';
COMMENT ON COLUMN sys_archive_batch.range_start IS '归档资源时间范围起点';
COMMENT ON COLUMN sys_archive_batch.range_end IS '归档资源时间范围终点';
COMMENT ON COLUMN sys_archive_batch.item_count IS '归档资源数量';
COMMENT ON COLUMN sys_archive_batch.estimated_bytes IS '预计导出字节数';
COMMENT ON COLUMN sys_archive_batch.manifest_bucket IS '归档清单 Bucket';
COMMENT ON COLUMN sys_archive_batch.manifest_object_key IS '归档清单对象 Key';
COMMENT ON COLUMN sys_archive_batch.manifest_hash IS '归档清单 SHA-256 哈希';
COMMENT ON COLUMN sys_archive_batch.operation_task_id IS '当前归档或恢复任务主键';
COMMENT ON COLUMN sys_archive_batch.created_by_user_id IS '预览管理员主键';
COMMENT ON COLUMN sys_archive_batch.approved_by_user_id IS '批准管理员主键';
COMMENT ON COLUMN sys_archive_batch.approved_at IS '归档批准时间';
COMMENT ON COLUMN sys_archive_batch.verified_at IS '冷存储校验完成时间';
COMMENT ON COLUMN sys_archive_batch.completed_at IS '归档批次完成时间';
COMMENT ON COLUMN sys_archive_batch.error_summary IS '归档失败脱敏摘要';
COMMENT ON COLUMN sys_archive_batch.created_at IS '归档批次创建时间';
COMMENT ON COLUMN sys_archive_batch.updated_at IS '归档批次更新时间';
COMMENT ON CONSTRAINT fk_sys_archive_batch_policy
    ON sys_archive_batch IS '归档批次关联来源策略';
COMMENT ON CONSTRAINT fk_sys_archive_batch_task
    ON sys_archive_batch IS '归档批次关联当前运维任务';
COMMENT ON CONSTRAINT fk_sys_archive_batch_creator
    ON sys_archive_batch IS '归档批次创建管理员';
COMMENT ON CONSTRAINT fk_sys_archive_batch_approver
    ON sys_archive_batch IS '归档批次批准管理员';
COMMENT ON CONSTRAINT ck_sys_archive_batch_status
    ON sys_archive_batch IS '限制归档批次状态';
COMMENT ON CONSTRAINT ck_sys_archive_batch_range
    ON sys_archive_batch IS '限制归档时间范围同时存在且顺序有效';
COMMENT ON CONSTRAINT ck_sys_archive_batch_counts
    ON sys_archive_batch IS '限制归档数量和预计字节数不能为负数';
COMMENT ON CONSTRAINT ck_sys_archive_batch_approval
    ON sys_archive_batch IS '审批后保留批准时间审计事实';
COMMENT ON CONSTRAINT ck_sys_archive_batch_manifest
    ON sys_archive_batch IS '限制归档清单定位和哈希同时存在';
COMMENT ON CONSTRAINT ck_sys_archive_batch_verified
    ON sys_archive_batch IS '校验完成后才能清理热数据或完成归档';
COMMENT ON INDEX uk_sys_archive_batch_operation_task
    IS '限制一条运维任务只关联一个归档批次';
COMMENT ON INDEX idx_sys_archive_batch_policy
    IS '按策略、状态和创建时间查询归档批次';

CREATE TABLE sys_archive_item (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    batch_id BIGINT NOT NULL,
    resource_type VARCHAR(64) NOT NULL,
    resource_id VARCHAR(128) NOT NULL,
    restore_order INTEGER NOT NULL DEFAULT 0,
    archive_object_key VARCHAR(512) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    payload_size BIGINT NOT NULL DEFAULT 0,
    restore_status VARCHAR(20) NOT NULL DEFAULT 'NOT_REQUESTED',
    restored_at TIMESTAMP WITH TIME ZONE,
    restore_error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_sys_archive_item PRIMARY KEY (id),
    CONSTRAINT uk_sys_archive_item_resource
        UNIQUE (batch_id, resource_type, resource_id),
    CONSTRAINT fk_sys_archive_item_batch
        FOREIGN KEY (batch_id) REFERENCES sys_archive_batch (id) ON DELETE RESTRICT,
    CONSTRAINT ck_sys_archive_item_identity CHECK (
        BTRIM(resource_type) <> ''
        AND BTRIM(resource_id) <> ''
        AND BTRIM(archive_object_key) <> ''
        AND payload_hash ~ '^[0-9a-fA-F]{64}$'
    ),
    CONSTRAINT ck_sys_archive_item_size CHECK (
        restore_order >= 0
        AND payload_size >= 0
    ),
    CONSTRAINT ck_sys_archive_item_restore CHECK (
        (
            restore_status = 'SUCCEEDED'
            AND restored_at IS NOT NULL
        )
        OR (
            restore_status IN ('NOT_REQUESTED', 'PENDING', 'RUNNING', 'FAILED')
            AND restored_at IS NULL
        )
    )
);

CREATE INDEX idx_sys_archive_item_restore
    ON sys_archive_item (batch_id, restore_status, restore_order, id);

COMMENT ON TABLE sys_archive_item IS '归档资源清单和选择性恢复状态';
COMMENT ON COLUMN sys_archive_item.id IS '归档项主键';
COMMENT ON COLUMN sys_archive_item.batch_id IS '所属归档批次主键';
COMMENT ON COLUMN sys_archive_item.resource_type IS '归档资源类型';
COMMENT ON COLUMN sys_archive_item.resource_id IS '原业务资源标识';
COMMENT ON COLUMN sys_archive_item.restore_order IS '主外键恢复顺序';
COMMENT ON COLUMN sys_archive_item.archive_object_key IS '冷存储归档对象 Key';
COMMENT ON COLUMN sys_archive_item.payload_hash IS '归档负载 SHA-256 哈希';
COMMENT ON COLUMN sys_archive_item.payload_size IS '归档负载字节数';
COMMENT ON COLUMN sys_archive_item.restore_status IS '选择性恢复状态';
COMMENT ON COLUMN sys_archive_item.restored_at IS '恢复完成时间';
COMMENT ON COLUMN sys_archive_item.restore_error_summary IS '恢复失败脱敏摘要';
COMMENT ON COLUMN sys_archive_item.created_at IS '归档项创建时间';
COMMENT ON COLUMN sys_archive_item.updated_at IS '归档项更新时间';
COMMENT ON CONSTRAINT uk_sys_archive_item_resource
    ON sys_archive_item IS '限制同一批次资源只归档一次';
COMMENT ON CONSTRAINT fk_sys_archive_item_batch
    ON sys_archive_item IS '归档项关联归档批次';
COMMENT ON CONSTRAINT ck_sys_archive_item_identity
    ON sys_archive_item IS '限制归档资源标识、对象 Key 和负载哈希有效';
COMMENT ON CONSTRAINT ck_sys_archive_item_size
    ON sys_archive_item IS '限制恢复顺序和负载大小不能为负数';
COMMENT ON CONSTRAINT ck_sys_archive_item_restore
    ON sys_archive_item IS '限制恢复状态和完成时间一致';
COMMENT ON INDEX idx_sys_archive_item_restore
    IS '按批次、恢复状态和顺序读取归档项';

CREATE TABLE agent_message_attachment (
    id BIGINT GENERATED ALWAYS AS IDENTITY,
    message_id BIGINT NOT NULL,
    attachment_order INTEGER NOT NULL DEFAULT 0,
    attachment_type VARCHAR(20) NOT NULL,
    processing_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    storage_type VARCHAR(16),
    bucket VARCHAR(128),
    object_key VARCHAR(512),
    content_type VARCHAR(160),
    content_size BIGINT,
    duration_ms BIGINT,
    external_service_config_id BIGINT,
    transcript_text TEXT,
    error_summary VARCHAR(512),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_agent_message_attachment PRIMARY KEY (id),
    CONSTRAINT uk_agent_message_attachment_order
        UNIQUE (message_id, attachment_order),
    CONSTRAINT fk_agent_message_attachment_message
        FOREIGN KEY (message_id) REFERENCES agent_message (id) ON DELETE CASCADE,
    CONSTRAINT fk_agent_message_attachment_service
        FOREIGN KEY (external_service_config_id)
        REFERENCES sys_external_service_config (id) ON DELETE SET NULL,
    CONSTRAINT ck_agent_message_attachment_order
        CHECK (attachment_order >= 0),
    CONSTRAINT ck_agent_message_attachment_type
        CHECK (attachment_type IN ('AUDIO_INPUT', 'AUDIO_OUTPUT')),
    CONSTRAINT ck_agent_message_attachment_status
        CHECK (processing_status IN ('PENDING', 'AVAILABLE', 'FAILED')),
    CONSTRAINT ck_agent_message_attachment_object CHECK (
        (
            storage_type IS NULL
            AND bucket IS NULL
            AND object_key IS NULL
        )
        OR (
            storage_type IS NOT NULL
            AND bucket IS NOT NULL
            AND object_key IS NOT NULL
        )
    ),
    CONSTRAINT ck_agent_message_attachment_available CHECK (
        processing_status <> 'AVAILABLE'
        OR (
            storage_type IS NOT NULL
            AND bucket IS NOT NULL
            AND object_key IS NOT NULL
        )
    ),
    CONSTRAINT ck_agent_message_attachment_metrics CHECK (
        (content_size IS NULL OR content_size >= 0)
        AND (duration_ms IS NULL OR duration_ms >= 0)
    )
);

CREATE UNIQUE INDEX uk_agent_message_attachment_object
    ON agent_message_attachment (storage_type, bucket, object_key)
    WHERE object_key IS NOT NULL;
CREATE INDEX idx_agent_message_attachment_status
    ON agent_message_attachment (processing_status, updated_at, id);

COMMENT ON TABLE agent_message_attachment IS '用户语音输入和客服或助手语音输出附件';
COMMENT ON COLUMN agent_message_attachment.id IS '消息附件主键';
COMMENT ON COLUMN agent_message_attachment.message_id IS '所属消息主键';
COMMENT ON COLUMN agent_message_attachment.attachment_order IS '消息内附件顺序';
COMMENT ON COLUMN agent_message_attachment.attachment_type IS '语音附件类型';
COMMENT ON COLUMN agent_message_attachment.processing_status IS '语音附件处理状态';
COMMENT ON COLUMN agent_message_attachment.storage_type IS '对象存储类型';
COMMENT ON COLUMN agent_message_attachment.bucket IS '音频对象 Bucket';
COMMENT ON COLUMN agent_message_attachment.object_key IS '音频对象 Key';
COMMENT ON COLUMN agent_message_attachment.content_type IS '音频内容类型';
COMMENT ON COLUMN agent_message_attachment.content_size IS '音频字节数';
COMMENT ON COLUMN agent_message_attachment.duration_ms IS '音频时长毫秒';
COMMENT ON COLUMN agent_message_attachment.external_service_config_id IS '使用的语音外部服务配置主键';
COMMENT ON COLUMN agent_message_attachment.transcript_text IS '语音识别文本快照';
COMMENT ON COLUMN agent_message_attachment.error_summary IS '语音处理脱敏错误摘要';
COMMENT ON COLUMN agent_message_attachment.created_at IS '附件创建时间';
COMMENT ON COLUMN agent_message_attachment.updated_at IS '附件更新时间';
COMMENT ON CONSTRAINT uk_agent_message_attachment_order
    ON agent_message_attachment IS '限制同一消息附件顺序唯一';
COMMENT ON CONSTRAINT fk_agent_message_attachment_message
    ON agent_message_attachment IS '消息附件关联所属消息';
COMMENT ON CONSTRAINT fk_agent_message_attachment_service
    ON agent_message_attachment IS '消息附件关联外部语音服务配置';
COMMENT ON CONSTRAINT ck_agent_message_attachment_order
    ON agent_message_attachment IS '限制消息附件顺序不能为负数';
COMMENT ON CONSTRAINT ck_agent_message_attachment_type
    ON agent_message_attachment IS '限制语音附件类型';
COMMENT ON CONSTRAINT ck_agent_message_attachment_status
    ON agent_message_attachment IS '限制语音附件处理状态';
COMMENT ON CONSTRAINT ck_agent_message_attachment_object
    ON agent_message_attachment IS '限制对象存储定位字段同时存在';
COMMENT ON CONSTRAINT ck_agent_message_attachment_available
    ON agent_message_attachment IS '可用语音附件必须具有对象存储引用';
COMMENT ON CONSTRAINT ck_agent_message_attachment_metrics
    ON agent_message_attachment IS '限制音频大小和时长不能为负数';
COMMENT ON INDEX uk_agent_message_attachment_object
    IS '限制同一音频对象只绑定一次';
COMMENT ON INDEX idx_agent_message_attachment_status
    IS '按处理状态和更新时间排查语音附件';

ALTER TABLE knowledge_import_batch
    ADD COLUMN parser_type VARCHAR(16) NOT NULL DEFAULT 'LOCAL',
    ADD COLUMN parser_service_config_id BIGINT,
    ADD COLUMN parser_fallback_policy VARCHAR(16) NOT NULL DEFAULT 'FAIL',
    ADD COLUMN parser_config_snapshot JSONB NOT NULL DEFAULT '{}'::JSONB,
    ADD CONSTRAINT fk_knowledge_import_batch_parser_service
        FOREIGN KEY (parser_service_config_id)
        REFERENCES sys_external_service_config (id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_knowledge_import_batch_parser CHECK (
        (
            parser_type = 'LOCAL'
            AND parser_service_config_id IS NULL
        )
        OR (
            parser_type = 'MINERU'
            AND parser_service_config_id IS NOT NULL
        )
    ),
    ADD CONSTRAINT ck_knowledge_import_batch_parser_fallback
        CHECK (parser_fallback_policy IN ('FAIL', 'LOCAL')),
    ADD CONSTRAINT ck_knowledge_import_batch_parser_snapshot
        CHECK (JSONB_TYPEOF(parser_config_snapshot) = 'object');

CREATE INDEX idx_knowledge_import_batch_parser
    ON knowledge_import_batch (
        parser_service_config_id, status, updated_at DESC
    );

COMMENT ON COLUMN knowledge_import_batch.parser_type IS '导入批次首选文档解析器';
COMMENT ON COLUMN knowledge_import_batch.parser_service_config_id IS 'MinerU 外部服务配置主键';
COMMENT ON COLUMN knowledge_import_batch.parser_fallback_policy IS '外部解析失败后的处理策略';
COMMENT ON COLUMN knowledge_import_batch.parser_config_snapshot IS '非敏感解析配置快照';
COMMENT ON CONSTRAINT fk_knowledge_import_batch_parser_service
    ON knowledge_import_batch IS '导入批次关联 MinerU 外部服务配置';
COMMENT ON CONSTRAINT ck_knowledge_import_batch_parser
    ON knowledge_import_batch IS '限制本地和 MinerU 解析器的服务配置组合';
COMMENT ON CONSTRAINT ck_knowledge_import_batch_parser_fallback
    ON knowledge_import_batch IS '限制解析失败处理策略';
COMMENT ON CONSTRAINT ck_knowledge_import_batch_parser_snapshot
    ON knowledge_import_batch IS '限制解析配置快照为 JSON 对象';
COMMENT ON INDEX idx_knowledge_import_batch_parser
    IS '按 MinerU 配置和批次状态分析停用影响';

ALTER TABLE knowledge_document
    ADD COLUMN parser_type VARCHAR(16) NOT NULL DEFAULT 'LOCAL',
    ADD COLUMN parser_service_config_id BIGINT,
    ADD COLUMN parser_config_snapshot JSONB NOT NULL DEFAULT '{}'::JSONB,
    ADD COLUMN parser_fallback_applied BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT fk_knowledge_document_parser_service
        FOREIGN KEY (parser_service_config_id)
        REFERENCES sys_external_service_config (id) ON DELETE RESTRICT,
    ADD CONSTRAINT ck_knowledge_document_parser CHECK (
        (
            parser_type = 'LOCAL'
            AND parser_service_config_id IS NULL
        )
        OR (
            parser_type = 'MINERU'
            AND parser_service_config_id IS NOT NULL
        )
    ),
    ADD CONSTRAINT ck_knowledge_document_parser_snapshot
        CHECK (JSONB_TYPEOF(parser_config_snapshot) = 'object');

CREATE INDEX idx_knowledge_document_parser
    ON knowledge_document (
        parser_service_config_id, processing_status, updated_at DESC
    );

COMMENT ON COLUMN knowledge_document.parser_type IS '文档实际首选解析器';
COMMENT ON COLUMN knowledge_document.parser_service_config_id IS '文档解析服务配置主键';
COMMENT ON COLUMN knowledge_document.parser_config_snapshot IS '文档非敏感解析配置快照';
COMMENT ON COLUMN knowledge_document.parser_fallback_applied IS '是否从 MinerU 回退本地解析';
COMMENT ON CONSTRAINT fk_knowledge_document_parser_service
    ON knowledge_document IS '文档关联 MinerU 外部服务配置';
COMMENT ON CONSTRAINT ck_knowledge_document_parser
    ON knowledge_document IS '限制文档解析器和服务配置组合';
COMMENT ON CONSTRAINT ck_knowledge_document_parser_snapshot
    ON knowledge_document IS '限制文档解析配置快照为 JSON 对象';
COMMENT ON INDEX idx_knowledge_document_parser
    IS '按 MinerU 配置和处理状态排查文档';

ALTER TABLE knowledge_job
    ADD COLUMN cancel_requested_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN cancelled_by_user_id BIGINT,
    ADD COLUMN cancel_reason VARCHAR(500),
    DROP CONSTRAINT ck_knowledge_job_status,
    ADD CONSTRAINT ck_knowledge_job_status
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    ADD CONSTRAINT fk_knowledge_job_cancelled_user
        FOREIGN KEY (cancelled_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_knowledge_job_cancel CHECK (
        (
            cancel_requested_at IS NULL
            AND cancelled_by_user_id IS NULL
            AND cancel_reason IS NULL
        )
        OR (
            cancel_requested_at IS NOT NULL
            AND cancel_reason IS NOT NULL
            AND BTRIM(cancel_reason) <> ''
        )
    );

CREATE INDEX idx_knowledge_job_cancel
    ON knowledge_job (cancel_requested_at, id)
    WHERE cancel_requested_at IS NOT NULL
      AND status IN ('PENDING', 'RUNNING');

COMMENT ON COLUMN knowledge_job.cancel_requested_at IS '管理员取消请求时间';
COMMENT ON COLUMN knowledge_job.cancelled_by_user_id IS '取消管理员主键';
COMMENT ON COLUMN knowledge_job.cancel_reason IS '知识任务取消原因';
COMMENT ON CONSTRAINT ck_knowledge_job_status
    ON knowledge_job IS '限制知识任务状态并支持已取消状态';
COMMENT ON CONSTRAINT fk_knowledge_job_cancelled_user
    ON knowledge_job IS '知识任务取消管理员';
COMMENT ON CONSTRAINT ck_knowledge_job_cancel
    ON knowledge_job IS '取消后保留时间和原因，管理员删除后仍保留审计事实';
COMMENT ON INDEX idx_knowledge_job_cancel
    IS '查询等待工作线程处理的知识任务取消请求';

ALTER TABLE knowledge_import_job
    ADD COLUMN cancel_requested_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN cancelled_by_user_id BIGINT,
    ADD COLUMN cancel_reason VARCHAR(500),
    DROP CONSTRAINT ck_knowledge_import_job_status,
    ADD CONSTRAINT ck_knowledge_import_job_status
        CHECK (status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    ADD CONSTRAINT fk_knowledge_import_job_cancelled_user
        FOREIGN KEY (cancelled_by_user_id) REFERENCES sys_user (id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_knowledge_import_job_cancel CHECK (
        (
            cancel_requested_at IS NULL
            AND cancelled_by_user_id IS NULL
            AND cancel_reason IS NULL
        )
        OR (
            cancel_requested_at IS NOT NULL
            AND cancel_reason IS NOT NULL
            AND BTRIM(cancel_reason) <> ''
        )
    );

CREATE INDEX idx_knowledge_import_job_cancel
    ON knowledge_import_job (cancel_requested_at, id)
    WHERE cancel_requested_at IS NOT NULL
      AND status IN ('PENDING', 'RUNNING');

COMMENT ON COLUMN knowledge_import_job.cancel_requested_at IS '管理员取消请求时间';
COMMENT ON COLUMN knowledge_import_job.cancelled_by_user_id IS '取消管理员主键';
COMMENT ON COLUMN knowledge_import_job.cancel_reason IS '导入任务取消原因';
COMMENT ON CONSTRAINT ck_knowledge_import_job_status
    ON knowledge_import_job IS '限制导入任务状态并支持已取消状态';
COMMENT ON CONSTRAINT fk_knowledge_import_job_cancelled_user
    ON knowledge_import_job IS '导入任务取消管理员';
COMMENT ON CONSTRAINT ck_knowledge_import_job_cancel
    ON knowledge_import_job IS '取消后保留时间和原因，管理员删除后仍保留审计事实';
COMMENT ON INDEX idx_knowledge_import_job_cancel
    IS '查询等待工作线程处理的导入任务取消请求';

ALTER TABLE agent_run
    ADD COLUMN cancel_reason VARCHAR(500);

UPDATE agent_run
SET cancel_reason = '历史版本未记录取消原因'
WHERE cancel_requested_at IS NOT NULL
  AND cancel_reason IS NULL;

ALTER TABLE agent_run
    DROP CONSTRAINT ck_agent_run_cancel_request,
    ADD CONSTRAINT ck_agent_run_cancel_request CHECK (
        (
            cancel_requested_at IS NULL
            AND cancelled_by_user_id IS NULL
            AND cancel_reason IS NULL
        )
        OR (
            cancel_requested_at IS NOT NULL
            AND cancel_reason IS NOT NULL
            AND BTRIM(cancel_reason) <> ''
        )
    );

COMMENT ON COLUMN agent_run.cancel_reason IS 'Agent 运行取消原因';
COMMENT ON CONSTRAINT ck_agent_run_cancel_request ON agent_run
    IS '取消后保留时间和原因，管理员删除后仍保留审计事实';

WITH sensitive_tool_headers AS (
    SELECT tool.id,
           ARRAY_AGG(header_name) AS header_names
    FROM agent_tool tool
    CROSS JOIN LATERAL JSONB_OBJECT_KEYS(tool.request_headers) AS header_name
    CROSS JOIN LATERAL (
        SELECT REGEXP_REPLACE(
            LOWER(header_name),
            '[^a-z0-9]',
            '',
            'g'
        ) AS value
    ) normalized
    WHERE normalized.value LIKE '%authorization%'
       OR normalized.value LIKE '%apikey%'
       OR normalized.value LIKE '%accesskey%'
       OR normalized.value LIKE '%secretkey%'
       OR normalized.value LIKE '%credential%'
       OR normalized.value LIKE '%password%'
       OR normalized.value LIKE '%secret%'
       OR normalized.value LIKE '%token'
       OR normalized.value LIKE '%cookie'
    GROUP BY tool.id
)
UPDATE agent_tool tool
SET request_headers = tool.request_headers - sensitive.header_names,
    status = 'DISABLED',
    updated_at = CURRENT_TIMESTAMP
FROM sensitive_tool_headers sensitive
WHERE tool.id = sensitive.id;
