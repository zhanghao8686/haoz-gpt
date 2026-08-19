package com.haozgpt.mybatis.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import java.time.OffsetDateTime;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class HaozGptMybatisAutoConfigurationTest {

    /**
     * 验证自动配置注册 PostgreSQL 分页和审计字段填充能力。
     */
    @Test
    void configuresPaginationAndAuditFieldFilling() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(HaozGptMybatisAutoConfiguration.class))
                .run(context -> {
                    MybatisPlusInterceptor interceptor =
                            context.getBean(MybatisPlusInterceptor.class);
                    assertThat(interceptor.getInterceptors())
                            .singleElement()
                            .isInstanceOf(com.baomidou.mybatisplus.extension.plugins.inner
                                    .PaginationInnerInterceptor.class);

                    MetaObjectHandler handler = context.getBean(MetaObjectHandler.class);
                    AuditFields entity = new AuditFields();
                    handler.insertFill(SystemMetaObject.forObject(entity));
                    assertThat(entity.createdAt).isNotNull();
                    assertThat(entity.updatedAt).isEqualTo(entity.createdAt);

                    OffsetDateTime createdAt = entity.createdAt;
                    handler.updateFill(SystemMetaObject.forObject(entity));
                    assertThat(entity.createdAt).isEqualTo(createdAt);
                    assertThat(entity.updatedAt).isAfterOrEqualTo(createdAt);
                });
    }

    private static final class AuditFields {

        private OffsetDateTime createdAt;
        private OffsetDateTime updatedAt;

        /**
         * 返回创建时间。
         *
         * @return 创建时间
         */
        public OffsetDateTime getCreatedAt() {
            return createdAt;
        }

        /**
         * 设置创建时间。
         *
         * @param createdAt 创建时间
         */
        public void setCreatedAt(OffsetDateTime createdAt) {
            this.createdAt = createdAt;
        }

        /**
         * 返回更新时间。
         *
         * @return 更新时间
         */
        public OffsetDateTime getUpdatedAt() {
            return updatedAt;
        }

        /**
         * 设置更新时间。
         *
         * @param updatedAt 更新时间
         */
        public void setUpdatedAt(OffsetDateTime updatedAt) {
            this.updatedAt = updatedAt;
        }
    }
}
