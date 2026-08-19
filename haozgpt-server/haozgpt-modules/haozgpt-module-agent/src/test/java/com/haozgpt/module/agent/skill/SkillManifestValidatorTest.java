package com.haozgpt.module.agent.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.haozgpt.web.error.HaozGptProblemException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SkillManifestValidatorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SkillManifestValidator validator = new SkillManifestValidator();

    /**
     * 验证声明式 Manifest 只提取提示词、知识库和已注册工具引用。
     */
    @Test
    void acceptsDeclarativeManifest() {
        var manifest = validator.validate(objectMapper.readTree(
                """
                {
                  "schemaVersion":1,
                  "name":"售后查询",
                  "description":"查询订单并结合售后知识回答",
                  "prompt":"回答前先查询订单状态",
                  "knowledgeBaseIds":[11],
                  "toolIds":[21]
                }
                """));

        assertThat(manifest.name()).isEqualTo("售后查询");
        assertThat(manifest.knowledgeBaseIds()).containsExactly(11L);
        assertThat(manifest.toolIds()).containsExactly(21L);
    }

    /**
     * 验证 Manifest 包含脚本、远程代码或依赖安装字段时明确拒绝。
     */
    @Test
    void rejectsScriptAndRemoteCodeFields() {
        for (String forbiddenField : new String[] {"script", "remoteCodeUrl", "dependencies"}) {
            String json = """
                    {
                      "schemaVersion":1,
                      "name":"危险技能",
                      "prompt":"运行扩展",
                      "knowledgeBaseIds":[],
                      "toolIds":[],
                      "%s":"blocked"
                    }
                    """.formatted(forbiddenField);

            assertThatThrownBy(() -> validator.validate(objectMapper.readTree(json)))
                    .isInstanceOf(HaozGptProblemException.class)
                    .hasMessageContaining("不允许字段")
                    .hasMessageContaining(forbiddenField);
        }
    }
}
