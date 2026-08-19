package com.haozgpt.mybatis.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.apache.ibatis.reflection.MetaObject;

public final class HaozGptAuditMetaObjectHandler implements MetaObjectHandler {

    /**
     * 新增数据时填充创建时间和更新时间。
     *
     * @param metaObject MyBatis 实体元对象
     */
    @Override
    public void insertFill(MetaObject metaObject) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (getFieldValByName("createdAt", metaObject) == null) {
            setFieldValByName("createdAt", now, metaObject);
        }
        if (getFieldValByName("updatedAt", metaObject) == null) {
            setFieldValByName("updatedAt", now, metaObject);
        }
    }

    /**
     * 更新数据时刷新更新时间。
     *
     * @param metaObject MyBatis 实体元对象
     */
    @Override
    public void updateFill(MetaObject metaObject) {
        setFieldValByName("updatedAt", OffsetDateTime.now(ZoneOffset.UTC), metaObject);
    }
}
