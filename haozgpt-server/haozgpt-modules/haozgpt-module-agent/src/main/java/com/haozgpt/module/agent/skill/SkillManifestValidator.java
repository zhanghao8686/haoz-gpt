package com.haozgpt.module.agent.skill;

import com.haozgpt.web.error.HaozGptProblemException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class SkillManifestValidator {

    private static final Set<String> ALLOWED_FIELDS = Set.of(
            "schemaVersion",
            "name",
            "description",
            "prompt",
            "knowledgeBaseIds",
            "toolIds");

    /**
     * 校验并读取声明式技能 Manifest。
     *
     * @param manifest 技能声明
     * @return 规范化技能声明
     */
    public SkillManifest validate(JsonNode manifest) {
        if (manifest == null || !manifest.isObject()) {
            throw invalid("技能 Manifest 必须是 JSON 对象");
        }
        for (String field : manifest.propertyNames()) {
            if (!ALLOWED_FIELDS.contains(field)) {
                throw invalid("Manifest 不允许字段：" + field);
            }
        }
        if (manifest.path("schemaVersion").asInt(-1) != 1) {
            throw invalid("技能 Manifest 结构版本必须为 1");
        }
        String name = requiredText(manifest.path("name"), "技能名称不能为空", 100);
        String description = optionalText(manifest.path("description"), 500, "技能说明");
        String prompt = optionalText(manifest.path("prompt"), 20000, "技能提示词");
        Set<Long> knowledgeBaseIds =
                positiveUniqueIds(manifest.path("knowledgeBaseIds"), "知识库");
        Set<Long> toolIds = positiveUniqueIds(manifest.path("toolIds"), "工具");
        return new SkillManifest(
                name,
                description,
                prompt,
                List.copyOf(knowledgeBaseIds),
                List.copyOf(toolIds));
    }

    /**
     * 读取必填文本。
     *
     * @param value JSON 值
     * @param detail 错误说明
     * @param maxLength 最大长度
     * @return 规范化文本
     */
    private String requiredText(JsonNode value, String detail, int maxLength) {
        if (!value.isString()
                || value.asString().isBlank()
                || value.asString().length() > maxLength) {
            throw invalid(detail);
        }
        return value.asString().trim();
    }

    /**
     * 读取可选文本。
     *
     * @param value JSON 值
     * @param maxLength 最大长度
     * @param fieldName 字段名称
     * @return 规范化文本或空值
     */
    private String optionalText(JsonNode value, int maxLength, String fieldName) {
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (!value.isString() || value.asString().length() > maxLength) {
            throw invalid(fieldName + "必须是长度不超过 " + maxLength + " 的文本");
        }
        return value.asString().isBlank() ? null : value.asString().trim();
    }

    /**
     * 读取不重复的正数主键列表。
     *
     * @param values 主键数组
     * @param fieldName 字段名称
     * @return 规范化主键
     */
    private Set<Long> positiveUniqueIds(JsonNode values, String fieldName) {
        if (values.isMissingNode()) {
            return Set.of();
        }
        if (!values.isArray()) {
            throw invalid(fieldName + "主键必须是数组");
        }
        Set<Long> ids = new LinkedHashSet<>();
        for (JsonNode value : values) {
            long id = value.asLong(0);
            if (id <= 0 || !ids.add(id)) {
                throw invalid(fieldName + "主键必须为不重复的正数");
            }
        }
        return ids;
    }

    /**
     * 创建稳定的 Manifest 校验错误。
     *
     * @param detail 错误说明
     * @return Manifest 错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "skill-manifest-invalid",
                "技能 Manifest 无效",
                detail);
    }

    public record SkillManifest(
            String name,
            String description,
            String prompt,
            List<Long> knowledgeBaseIds,
            List<Long> toolIds) {
    }
}
