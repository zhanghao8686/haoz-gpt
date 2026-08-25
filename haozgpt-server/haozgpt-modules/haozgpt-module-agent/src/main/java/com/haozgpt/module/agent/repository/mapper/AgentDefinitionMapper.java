package com.haozgpt.module.agent.repository.mapper;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.haozgpt.module.agent.repository.AgentRepository.AgentRecord;
import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface AgentDefinitionMapper {

    /**
     * 按管理筛选条件分页查询 Agent。
     *
     * @param page 分页参数
     * @param keyword 名称关键字
     * @param agentType Agent 类型
     * @param enabled 启停状态
     * @param status 归档状态
     * @param updatedFrom 更新时间开始值
     * @param updatedTo 更新时间结束值
     * @return Agent 分页
     */
    @Select("""
            <script>
            SELECT id,
                   name,
                   description,
                   status,
                   agent_type AS "agentType",
                   enabled,
                   avatar_storage_type AS "avatarStorageType",
                   avatar_bucket AS "avatarBucket",
                   avatar_object_key AS "avatarObjectKey",
                   model_config_id AS "modelConfigId",
                   system_prompt AS "systemPrompt",
                   draft_version AS "draftVersion",
                   updated_at AS "updatedAt"
            FROM agent_definition
            WHERE status = #{status}
            <if test="keyword != null">
              AND name ILIKE '%' || #{keyword} || '%'
            </if>
            <if test="agentType != null">
              AND agent_type = #{agentType}
            </if>
            <if test="enabled != null">
              AND enabled = #{enabled}
            </if>
            <if test="updatedFrom != null">
              AND updated_at &gt;= #{updatedFrom}
            </if>
            <if test="updatedTo != null">
              AND updated_at &lt;= #{updatedTo}
            </if>
            ORDER BY updated_at DESC, id DESC
            </script>
            """)
    IPage<AgentRecord> selectManagementPage(
            Page<AgentRecord> page,
            @Param("keyword") String keyword,
            @Param("agentType") String agentType,
            @Param("enabled") Boolean enabled,
            @Param("status") String status,
            @Param("updatedFrom") OffsetDateTime updatedFrom,
            @Param("updatedTo") OffsetDateTime updatedTo);

    /**
     * 更新草稿 Agent 是否允许创建新运行。
     *
     * @param agentId Agent 主键
     * @param enabled 是否启用
     * @return 更新行数
     */
    @Update("""
            UPDATE agent_definition
            SET enabled = #{enabled},
                updated_at = CURRENT_TIMESTAMP
            WHERE id = #{agentId}
              AND status = 'DRAFT'
            """)
    int updateEnabled(
            @Param("agentId") long agentId,
            @Param("enabled") boolean enabled);
}
