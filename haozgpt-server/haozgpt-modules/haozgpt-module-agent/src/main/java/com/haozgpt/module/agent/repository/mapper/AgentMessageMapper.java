package com.haozgpt.module.agent.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.haozgpt.module.agent.repository.entity.AgentMessageEntity;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AgentMessageMapper extends BaseMapper<AgentMessageEntity> {

    /**
     * 查询门户会话消息及其可恢复运行状态。
     *
     * @param conversationId 会话主键
     * @return 门户消息
     */
    @Select("""
            SELECT message.id,
                   message.role,
                   message.content,
                   message.created_at AS createdAt,
                   message.run_id AS runId,
                   message.citations::text AS citations,
                   CASE
                       WHEN message.role = 'USER' THEN 'completed'
                       WHEN run.status = 'RUNNING' THEN 'running'
                       WHEN run.status = 'SUCCEEDED' THEN 'completed'
                       WHEN run.status = 'FAILED' THEN 'failed'
                       WHEN run.status = 'CANCELLED' THEN 'stopped'
                       ELSE 'completed'
                   END AS status,
                   run.request_id AS requestId
            FROM agent_message message
            LEFT JOIN agent_run run
              ON run.id = message.run_id
            WHERE message.conversation_id = #{conversationId}
            ORDER BY message.id
            """)
    List<PortalMessageRow> selectPortalMessages(
            @Param("conversationId") long conversationId);

    record PortalMessageRow(
            long id,
            String role,
            String content,
            OffsetDateTime createdAt,
            Long runId,
            String citations,
            String status,
            String requestId) {
    }
}
