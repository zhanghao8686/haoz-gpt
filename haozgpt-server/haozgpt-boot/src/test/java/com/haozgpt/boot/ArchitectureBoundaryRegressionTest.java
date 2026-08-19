package com.haozgpt.boot;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.module.knowledge.internal.KnowledgeInternalFixture;
import com.haozgpt.module.system.internal.SystemInternalFixture;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

/**
 * 验证架构规则能够识别容易漏掉的内部包依赖。
 */
class ArchitectureBoundaryRegressionTest {

    /**
     * 验证未知命名的内部包也不能绕过跨业务模块边界。
     */
    @Test
    void rejectsCrossModuleDependencyOnUnknownInternalPackage() {
        var fixtureClasses = new ClassFileImporter()
                .importClasses(KnowledgeInternalFixture.class, SystemInternalFixture.class);

        assertThatThrownBy(() ->
                        ArchitectureBoundaryTest.KNOWLEDGE_DOES_NOT_ACCESS_OTHER_MODULE_INTERNAL_PACKAGES
                                .check(fixtureClasses))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("SystemInternalFixture");
    }
}
