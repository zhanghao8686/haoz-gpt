package com.haozgpt.boot;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.lang.ArchRule;

/**
 * 验证 HaozGPT 后端模块和包之间的架构边界。
 */
@AnalyzeClasses(
        packages = "com.haozgpt",
        importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureBoundaryTest {

    @ArchTest
    static final ArchRule BOOT_PACKAGE_IS_ONLY_ACCESSED_BY_BOOT_PACKAGE = classes()
            .that()
            .resideInAPackage("com.haozgpt.boot..")
            .should()
            .onlyBeAccessed()
            .byAnyPackage("com.haozgpt.boot..");

    @ArchTest
    static final ArchRule COMPONENT_CORE_DOES_NOT_DEPEND_ON_CONFIG = noClasses()
            .that()
            .resideInAPackage("..core..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("..config..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule KNOWLEDGE_AND_AGENT_DO_NOT_DEPEND_ON_VENDOR_PACKAGES = noClasses()
            .that()
            .resideInAnyPackage(
                    "com.haozgpt.module.knowledge..",
                    "com.haozgpt.module.agent..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                    "..minio..",
                    "..pgvector..",
                    "..openai..",
                    "..dashscope..",
                    "..bailian*..")
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule SYSTEM_DOES_NOT_ACCESS_OTHER_MODULE_INTERNAL_PACKAGES = noClasses()
            .that()
            .resideInAPackage("com.haozgpt.module.system..")
            .should()
            .dependOnClassesThat(internalClassesOf("knowledge").or(internalClassesOf("agent")))
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule KNOWLEDGE_DOES_NOT_ACCESS_OTHER_MODULE_INTERNAL_PACKAGES = noClasses()
            .that()
            .resideInAPackage("com.haozgpt.module.knowledge..")
            .should()
            .dependOnClassesThat(internalClassesOf("system").or(internalClassesOf("agent")))
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule AGENT_DOES_NOT_ACCESS_OTHER_MODULE_INTERNAL_PACKAGES = noClasses()
            .that()
            .resideInAPackage("com.haozgpt.module.agent..")
            .should()
            .dependOnClassesThat(internalClassesOf("system").or(internalClassesOf("knowledge")))
            .allowEmptyShould(true);

    /**
     * 匹配指定业务模块中除 api 包之外的内部类型。
     *
     * @param moduleName 业务模块名称
     * @return 内部类型匹配条件
     */
    private static DescribedPredicate<JavaClass> internalClassesOf(String moduleName) {
        String modulePackage = "com.haozgpt.module." + moduleName;
        String apiPackage = modulePackage + ".api";
        return DescribedPredicate.describe(
                moduleName + " 模块内部类型",
                javaClass -> isInPackage(javaClass.getPackageName(), modulePackage)
                        && !isInPackage(javaClass.getPackageName(), apiPackage));
    }

    /**
     * 判断包名是否等于或位于指定包之下。
     *
     * @param packageName 待判断包名
     * @param parentPackage 目标父包
     * @return 是否位于目标包
     */
    private static boolean isInPackage(String packageName, String parentPackage) {
        return packageName.equals(parentPackage) || packageName.startsWith(parentPackage + ".");
    }
}
