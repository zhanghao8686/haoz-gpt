package com.haozgpt.module.agent.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.haozgpt.module.agent.repository.FeedbackEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 消息反馈 MyBatis-Plus Mapper。
 */
@Mapper
public interface FeedbackMapper extends BaseMapper<FeedbackEntity> {
}
