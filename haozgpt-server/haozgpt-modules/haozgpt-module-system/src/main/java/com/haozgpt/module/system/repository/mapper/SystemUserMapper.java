package com.haozgpt.module.system.repository.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.haozgpt.module.system.repository.entity.SystemUserEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface SystemUserMapper extends BaseMapper<SystemUserEntity> {
}
