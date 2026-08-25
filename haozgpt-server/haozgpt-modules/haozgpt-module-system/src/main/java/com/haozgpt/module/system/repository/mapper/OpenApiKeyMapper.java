package com.haozgpt.module.system.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.haozgpt.module.system.repository.OpenApiKeyEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * 平台 API Key MyBatis-Plus Mapper。
 */
@Mapper
public interface OpenApiKeyMapper extends BaseMapper<OpenApiKeyEntity> {
}
