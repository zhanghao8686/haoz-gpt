package com.haozgpt.module.agent.service;

import com.haozgpt.module.agent.repository.AgentRepository;
import com.haozgpt.module.agent.repository.ToolSkillRepository;
import com.haozgpt.module.agent.repository.ToolSkillRepository.SkillRecord;
import com.haozgpt.module.agent.repository.ToolSkillRepository.ToolRecord;
import com.haozgpt.module.agent.skill.SkillManifestValidator;
import com.haozgpt.module.agent.skill.SkillManifestValidator.SkillManifest;
import com.haozgpt.module.agent.tool.HttpToolExecutor;
import com.haozgpt.module.agent.tool.HttpToolExecutor.HttpToolResult;
import com.haozgpt.module.agent.tool.HttpToolExecutor.HttpToolRuntimeConfiguration;
import com.haozgpt.module.agent.tool.HttpToolTargetPolicy;
import com.haozgpt.module.knowledge.api.KnowledgeBaseAvailabilityApi;
import com.haozgpt.operatelog.core.OperateLogRecorder;
import com.haozgpt.security.core.AesGcmCredentialCipher;
import com.haozgpt.web.error.HaozGptProblemException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ToolSkillService {

    private static final int MAX_CONNECT_TIMEOUT_MS = 5000;
    private static final int MAX_READ_TIMEOUT_MS = 30000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final int MAX_OUTPUT_BYTES = 256 * 1024;
    private static final Set<String> HTTP_METHODS =
            Set.of("GET", "POST", "PUT", "PATCH", "DELETE");
    private static final Set<String> FORBIDDEN_HEADERS = Set.of(
            "host",
            "content-length",
            "connection",
            "proxy-authorization");
    private static final TypeReference<List<String>> STRING_LIST_TYPE =
            new TypeReference<>() {
            };
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE =
            new TypeReference<>() {
            };

    private final ToolSkillRepository repository;
    private final AgentRepository agentRepository;
    private final KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi;
    private final HttpToolTargetPolicy targetPolicy;
    private final HttpToolExecutor executor;
    private final SkillManifestValidator manifestValidator;
    private final AesGcmCredentialCipher credentialCipher;
    private final ObjectMapper objectMapper;
    private final OperateLogRecorder operateLogRecorder;

    /**
     * 创建工具与技能管理服务。
     *
     * @param repository 工具技能仓储
     * @param agentRepository Agent 仓储
     * @param knowledgeBaseAvailabilityApi 知识库可用性接口
     * @param targetPolicy HTTP 目标安全策略
     * @param executor HTTP 工具执行器
     * @param manifestValidator 技能声明校验器
     * @param credentialCipher 凭证加密器
     * @param objectMapper JSON 编解码器
     * @param operateLogRecorder 操作日志记录器
     */
    public ToolSkillService(
            ToolSkillRepository repository,
            AgentRepository agentRepository,
            KnowledgeBaseAvailabilityApi knowledgeBaseAvailabilityApi,
            HttpToolTargetPolicy targetPolicy,
            HttpToolExecutor executor,
            SkillManifestValidator manifestValidator,
            AesGcmCredentialCipher credentialCipher,
            ObjectMapper objectMapper,
            OperateLogRecorder operateLogRecorder) {
        this.repository = repository;
        this.agentRepository = agentRepository;
        this.knowledgeBaseAvailabilityApi = knowledgeBaseAvailabilityApi;
        this.targetPolicy = targetPolicy;
        this.executor = executor;
        this.manifestValidator = manifestValidator;
        this.credentialCipher = credentialCipher;
        this.objectMapper = objectMapper;
        this.operateLogRecorder = operateLogRecorder;
    }

    /**
     * 查询全部工具，不返回凭证明文或密文。
     *
     * @return 工具列表
     */
    public List<ToolView> listTools() {
        return repository.findAllTools().stream().map(this::toView).toList();
    }

    /**
     * 创建受控 HTTP 工具。
     *
     * @param command 工具配置
     * @return 已保存工具
     */
    @Transactional
    public ToolView createTool(ToolWriteCommand command) {
        ValidatedTool validated = validateTool(command, false);
        ToolRecord tool = toRecord(null, validated, encryptedCredential(command, null));
        try {
            long toolId = repository.createTool(tool);
            ToolView result = toView(requireTool(toolId));
            recordToolOperation("HTTP_TOOL_CREATE", result);
            return result;
        } catch (DataIntegrityViolationException exception) {
            throw conflict("工具名称或配置已存在");
        }
    }

    /**
     * 更新受控 HTTP 工具，凭证留空时保留已有密文。
     *
     * @param toolId 工具主键
     * @param command 工具配置
     * @return 已保存工具
     */
    @Transactional
    public ToolView updateTool(long toolId, ToolWriteCommand command) {
        ToolRecord existing = requireTool(toolId);
        boolean existingCredentialConfigured =
                existing.encryptedCredential() != null
                        && !existing.encryptedCredential().isBlank();
        ValidatedTool validated = validateTool(command, existingCredentialConfigured);
        ToolRecord tool = toRecord(
                toolId,
                validated,
                encryptedCredential(command, existing.encryptedCredential()));
        try {
            repository.updateTool(tool);
            ToolView result = toView(requireTool(toolId));
            recordToolOperation("HTTP_TOOL_UPDATE", result);
            return result;
        } catch (DataIntegrityViolationException exception) {
            throw conflict("工具名称或配置已存在");
        }
    }

    /**
     * 使用空参数测试已注册 HTTP 工具。
     *
     * @param toolId 工具主键
     * @return 工具输出
     */
    public HttpToolResult testTool(long toolId) {
        ToolRecord tool = requireEnabledTool(toolId);
        return executor.execute(toRuntimeConfiguration(tool), Map.of());
    }

    /**
     * 执行当前 Agent 草稿直接绑定的启用工具。
     *
     * @param agentId Agent 主键
     * @param toolId 工具主键
     * @param parameters 工作流参数
     * @return 受限工具输出
     */
    public HttpToolResult executeBoundTool(
            long agentId,
            long toolId,
            Set<Long> skillToolIds,
            Map<String, Object> parameters) {
        requireAgent(agentId);
        boolean directlyBound =
                repository.findBoundEnabledToolIds(agentId, Set.of(toolId)).contains(toolId);
        if (!directlyBound && !skillToolIds.contains(toolId)) {
            throw referenceInvalid("工具 " + toolId + " 未绑定到当前 Agent 或不可用");
        }
        Set<Long> authorizedToolIds = new LinkedHashSet<>(skillToolIds);
        if (directlyBound) {
            authorizedToolIds.add(toolId);
        }
        return executeAuthorizedTool(toolId, authorizedToolIds, parameters);
    }

    /**
     * 执行执行快照明确授权的启用工具。
     *
     * @param toolId 工具主键
     * @param authorizedToolIds 快照授权的工具主键
     * @param parameters 工作流参数
     * @return 受限工具输出
     */
    public HttpToolResult executeAuthorizedTool(
            long toolId,
            Set<Long> authorizedToolIds,
            Map<String, Object> parameters) {
        if (!authorizedToolIds.contains(toolId)) {
            throw referenceInvalid("工具 " + toolId + " 未被当前执行快照授权");
        }
        return executor.execute(
                toRuntimeConfiguration(requireEnabledTool(toolId)),
                parameters == null ? Map.of() : Map.copyOf(parameters));
    }

    /**
     * 读取当前 Agent 绑定且仍然有效的技能运行能力。
     *
     * @param agentId Agent 主键
     * @return 合并后的提示词、知识库和工具
     */
    public SkillRuntimeCapabilities resolveBoundSkillCapabilities(long agentId) {
        requireAgent(agentId);
        Set<Long> skillIds = repository.findAgentSkillIds(agentId);
        requireEnabledSkills(skillIds);
        List<String> prompts = new ArrayList<>();
        Set<Long> knowledgeBaseIds = new LinkedHashSet<>();
        Set<Long> toolIds = new LinkedHashSet<>();
        skillIds.stream().sorted().forEach(skillId -> {
            SkillManifest manifest = manifestValidator.validate(
                    readJson(requireSkill(skillId).manifest()));
            Set<Long> skillToolIds = Set.copyOf(manifest.toolIds());
            requireEnabledTools(skillToolIds);
            Set<Long> skillKnowledgeBaseIds = Set.copyOf(manifest.knowledgeBaseIds());
            Set<Long> activeKnowledgeBaseIds =
                    knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(
                            skillKnowledgeBaseIds);
            if (!activeKnowledgeBaseIds.containsAll(skillKnowledgeBaseIds)) {
                throw referenceInvalid("技能 " + skillId + " 引用的知识库不可用");
            }
            if (manifest.prompt() != null) {
                prompts.add(manifest.prompt());
            }
            knowledgeBaseIds.addAll(skillKnowledgeBaseIds);
            toolIds.addAll(skillToolIds);
        });
        return new SkillRuntimeCapabilities(
                String.join("\n\n", prompts),
                Set.copyOf(knowledgeBaseIds),
                Set.copyOf(toolIds));
    }

    /**
     * 查询全部声明式技能。
     *
     * @return 技能列表
     */
    public List<SkillView> listSkills() {
        return repository.findAllSkills().stream().map(this::toView).toList();
    }

    /**
     * 导入声明式技能。
     *
     * @param command 技能写入命令
     * @return 已保存技能
     */
    @Transactional
    public SkillView createSkill(SkillWriteCommand command) {
        SkillManifest manifest = validateSkill(command);
        SkillRecord record = new SkillRecord(
                null,
                manifest.name(),
                manifest.description(),
                writeJson(command.manifest()),
                normalizedStatus(command.status()),
                "VALID");
        try {
            long skillId = repository.createSkill(record);
            return toView(requireSkill(skillId));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("技能名称已存在");
        }
    }

    /**
     * 更新声明式技能。
     *
     * @param skillId 技能主键
     * @param command 技能写入命令
     * @return 已保存技能
     */
    @Transactional
    public SkillView updateSkill(long skillId, SkillWriteCommand command) {
        requireSkill(skillId);
        SkillManifest manifest = validateSkill(command);
        SkillRecord record = new SkillRecord(
                skillId,
                manifest.name(),
                manifest.description(),
                writeJson(command.manifest()),
                normalizedStatus(command.status()),
                "VALID");
        try {
            repository.updateSkill(record);
            return toView(requireSkill(skillId));
        } catch (DataIntegrityViolationException exception) {
            throw conflict("技能名称已存在");
        }
    }

    /**
     * 查询 Agent 草稿当前绑定的工具和技能。
     *
     * @param agentId Agent 主键
     * @return 能力绑定
     */
    public AgentCapabilityView getAgentBindings(long agentId) {
        requireAgent(agentId);
        return new AgentCapabilityView(
                new ArrayList<>(repository.findAgentToolIds(agentId)),
                new ArrayList<>(repository.findAgentSkillIds(agentId)));
    }

    /**
     * 替换 Agent 草稿绑定的可用工具和技能。
     *
     * @param agentId Agent 主键
     * @param command 能力绑定
     * @return 更新后的绑定
     */
    @Transactional
    public AgentCapabilityView updateAgentBindings(
            long agentId,
            AgentCapabilityCommand command) {
        requireAgent(agentId);
        Set<Long> toolIds = normalizedIds(command == null ? null : command.toolIds(), "工具");
        Set<Long> skillIds = normalizedIds(command == null ? null : command.skillIds(), "技能");
        requireEnabledTools(toolIds);
        requireEnabledSkills(skillIds);
        repository.replaceAgentBindings(agentId, toolIds, skillIds);
        return getAgentBindings(agentId);
    }

    /**
     * 校验 HTTP 工具配置及目标主机。
     *
     * @param command 工具配置
     * @param existingCredentialConfigured 是否已有服务端凭证
     * @return 规范化工具配置
     */
    private ValidatedTool validateTool(
            ToolWriteCommand command,
            boolean existingCredentialConfigured) {
        if (command == null
                || command.name() == null
                || command.name().isBlank()
                || command.name().length() > 100) {
            throw invalid("工具名称不能为空且不能超过 100 个字符");
        }
        if (command.description() != null && command.description().length() > 500) {
            throw invalid("工具说明不能超过 500 个字符");
        }
        String method = command.method() == null
                ? ""
                : command.method().trim().toUpperCase(Locale.ROOT);
        if (!HTTP_METHODS.contains(method)) {
            throw invalid("HTTP 请求方法不受支持");
        }
        if (command.urlTemplate() == null
                || command.urlTemplate().isBlank()
                || command.urlTemplate().length() > 2000) {
            throw invalid("HTTP 目标地址不能为空且不能超过 2000 个字符");
        }
        Set<String> allowedHosts = normalizedHosts(command.allowedHosts());
        URI validationUri = templateValidationUri(command.urlTemplate());
        targetPolicy.validate(validationUri, allowedHosts);
        Map<String, String> requestHeaders = normalizedHeaders(
                command.requestHeaders(),
                command.credentialHeader());
        validateLimits(command);
        String credentialHeader = blankToNull(command.credentialHeader());
        String credential = blankToNull(command.credential());
        if (credentialHeader == null && credential != null) {
            throw invalid("凭证请求头和凭证必须同时填写或同时留空");
        }
        if (credentialHeader != null
                && credential == null
                && !existingCredentialConfigured) {
            throw invalid("凭证请求头和凭证必须同时填写或同时留空");
        }
        if (credentialHeader != null && FORBIDDEN_HEADERS.contains(credentialHeader.toLowerCase())) {
            throw invalid("凭证请求头名称不允许使用");
        }
        return new ValidatedTool(
                command.name().trim(),
                blankToNull(command.description()),
                method,
                command.urlTemplate().trim(),
                allowedHosts,
                requestHeaders,
                command.parameterSchema() == null
                        ? objectMapper.createObjectNode()
                        : command.parameterSchema().deepCopy(),
                command.requestBodyTemplate() == null
                        ? objectMapper.createObjectNode()
                        : command.requestBodyTemplate().deepCopy(),
                blankToNull(command.responseJsonPointer()),
                command.connectTimeoutMs(),
                command.readTimeoutMs(),
                command.maxResponseBytes(),
                command.maxOutputBytes(),
                credentialHeader,
                normalizedStatus(command.status()));
    }

    /**
     * 校验技能声明和能力引用。
     *
     * @param command 技能写入命令
     * @return 规范化技能声明
     */
    private SkillManifest validateSkill(SkillWriteCommand command) {
        if (command == null) {
            throw invalid("技能配置不能为空");
        }
        SkillManifest manifest = manifestValidator.validate(command.manifest());
        Set<Long> knowledgeBaseIds = Set.copyOf(manifest.knowledgeBaseIds());
        Set<Long> activeKnowledgeBaseIds =
                knowledgeBaseAvailabilityApi.findAvailableKnowledgeBaseIds(knowledgeBaseIds);
        for (Long knowledgeBaseId : knowledgeBaseIds) {
            if (!activeKnowledgeBaseIds.contains(knowledgeBaseId)) {
                throw referenceInvalid("知识库 " + knowledgeBaseId + " 不存在或不可用");
            }
        }
        requireEnabledTools(Set.copyOf(manifest.toolIds()));
        normalizedStatus(command.status());
        return manifest;
    }

    /**
     * 校验工具限制不超过首版硬上限。
     *
     * @param command 工具配置
     */
    private void validateLimits(ToolWriteCommand command) {
        if (command.connectTimeoutMs() < 100
                || command.connectTimeoutMs() > MAX_CONNECT_TIMEOUT_MS) {
            throw invalid("HTTP 工具连接超时必须在 100 到 5000 毫秒之间");
        }
        if (command.readTimeoutMs() < 100
                || command.readTimeoutMs() > MAX_READ_TIMEOUT_MS) {
            throw invalid("HTTP 工具读取超时必须在 100 到 30000 毫秒之间");
        }
        if (command.maxResponseBytes() <= 0
                || command.maxResponseBytes() > MAX_RESPONSE_BYTES) {
            throw invalid("HTTP 工具响应体上限不能超过 1 MiB");
        }
        if (command.maxOutputBytes() <= 0
                || command.maxOutputBytes() > MAX_OUTPUT_BYTES) {
            throw invalid("HTTP 工具节点输出上限不能超过 256 KiB");
        }
    }

    /**
     * 使用安全占位值解析目标地址，主机部分不允许模板化。
     *
     * @param urlTemplate 目标地址模板
     * @return 可执行安全校验的地址
     */
    private URI templateValidationUri(String urlTemplate) {
        try {
            String resolved = urlTemplate.replaceAll(
                    "\\{\\{[A-Za-z][A-Za-z0-9_.-]*}}",
                    "value");
            if (resolved.contains("{{") || resolved.contains("}}")) {
                throw new IllegalArgumentException();
            }
            return URI.create(resolved);
        } catch (IllegalArgumentException exception) {
            throw invalid("HTTP 目标地址模板无效");
        }
    }

    /**
     * 规范化工具声明的主机列表。
     *
     * @param allowedHosts 输入主机
     * @return 不重复主机
     */
    private Set<String> normalizedHosts(List<String> allowedHosts) {
        if (allowedHosts == null || allowedHosts.isEmpty()) {
            throw invalid("HTTP 工具至少声明一个允许主机");
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String host : allowedHosts) {
            if (host == null || host.isBlank() || host.contains("/") || host.contains(":")) {
                throw invalid("HTTP 工具允许主机格式无效");
            }
            normalized.add(host.trim().toLowerCase(Locale.ROOT));
        }
        return Set.copyOf(normalized);
    }

    /**
     * 规范化公开请求头，并避免覆盖服务端凭证或受限请求头。
     *
     * @param headers 请求头
     * @param credentialHeader 凭证请求头
     * @return 规范化请求头
     */
    private Map<String, String> normalizedHeaders(
            Map<String, String> headers,
            String credentialHeader) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue();
            if (name == null
                    || name.isBlank()
                    || value == null
                    || FORBIDDEN_HEADERS.contains(name.toLowerCase(Locale.ROOT))
                    || (credentialHeader != null
                            && name.equalsIgnoreCase(credentialHeader))) {
                throw invalid("HTTP 工具请求头配置无效");
            }
            normalized.put(name.trim(), value);
        }
        return Map.copyOf(normalized);
    }

    /**
     * 规范化不重复的正数主键。
     *
     * @param ids 输入主键
     * @param fieldName 字段名称
     * @return 规范化主键
     */
    private Set<Long> normalizedIds(List<Long> ids, String fieldName) {
        if (ids == null) {
            return Set.of();
        }
        Set<Long> normalized = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id == null || id <= 0 || !normalized.add(id)) {
                throw invalid(fieldName + "主键必须为不重复的正数");
            }
        }
        return Set.copyOf(normalized);
    }

    /**
     * 校验工具均存在且启用。
     *
     * @param toolIds 工具主键
     */
    private void requireEnabledTools(Set<Long> toolIds) {
        Set<Long> enabledIds = repository.findEnabledToolIds(toolIds);
        for (Long toolId : toolIds) {
            if (!enabledIds.contains(toolId)) {
                throw referenceInvalid("工具 " + toolId + " 不存在或不可用");
            }
        }
    }

    /**
     * 校验技能均存在、启用且 Manifest 有效。
     *
     * @param skillIds 技能主键
     */
    private void requireEnabledSkills(Set<Long> skillIds) {
        Set<Long> enabledIds = repository.findEnabledSkillIds(skillIds);
        for (Long skillId : skillIds) {
            if (!enabledIds.contains(skillId)) {
                throw referenceInvalid("技能 " + skillId + " 不存在或不可用");
            }
        }
    }

    /**
     * 查询必须存在的 Agent 草稿。
     *
     * @param agentId Agent 主键
     */
    private void requireAgent(long agentId) {
        if (agentRepository.findAgent(agentId).isEmpty()) {
            throw notFound("Agent 不存在");
        }
    }

    /**
     * 查询必须存在的 HTTP 工具。
     *
     * @param toolId 工具主键
     * @return 工具记录
     */
    private ToolRecord requireTool(long toolId) {
        return repository.findTool(toolId)
                .orElseThrow(() -> notFound("HTTP 工具不存在"));
    }

    /**
     * 查询必须存在且启用的 HTTP 工具。
     *
     * @param toolId 工具主键
     * @return 工具记录
     */
    private ToolRecord requireEnabledTool(long toolId) {
        ToolRecord tool = requireTool(toolId);
        if (!"ENABLED".equals(tool.status())) {
            throw referenceInvalid("工具 " + toolId + " 不存在或不可用");
        }
        return tool;
    }

    /**
     * 查询必须存在的声明式技能。
     *
     * @param skillId 技能主键
     * @return 技能记录
     */
    private SkillRecord requireSkill(long skillId) {
        return repository.findSkill(skillId)
                .orElseThrow(() -> notFound("技能不存在"));
    }

    /**
     * 生成新密文或保留已有密文。
     *
     * @param command 工具配置
     * @param existingEncryptedCredential 已有密文
     * @return 待保存密文
     */
    private String encryptedCredential(
            ToolWriteCommand command,
            String existingEncryptedCredential) {
        if (command.credential() == null || command.credential().isBlank()) {
            if (command.credentialHeader() == null || command.credentialHeader().isBlank()) {
                return null;
            }
            return existingEncryptedCredential;
        }
        return credentialCipher.encrypt(command.credential());
    }

    /**
     * 将已校验工具转换为仓储记录。
     *
     * @param id 工具主键
     * @param tool 已校验工具
     * @param encryptedCredential 加密凭证
     * @return 工具记录
     */
    private ToolRecord toRecord(
            Long id,
            ValidatedTool tool,
            String encryptedCredential) {
        String credentialHeader = encryptedCredential == null ? null : tool.credentialHeader();
        return new ToolRecord(
                id,
                tool.name(),
                tool.description(),
                "HTTP",
                tool.method(),
                tool.urlTemplate(),
                writeJson(tool.allowedHosts()),
                writeJson(tool.requestHeaders()),
                writeJson(tool.parameterSchema()),
                writeJson(tool.requestBodyTemplate()),
                tool.responseJsonPointer(),
                tool.connectTimeoutMs(),
                tool.readTimeoutMs(),
                tool.maxResponseBytes(),
                tool.maxOutputBytes(),
                credentialHeader,
                encryptedCredential,
                tool.status());
    }

    /**
     * 将工具记录转换为脱敏管理视图。
     *
     * @param tool 工具记录
     * @return 工具视图
     */
    private ToolView toView(ToolRecord tool) {
        return new ToolView(
                tool.id(),
                tool.name(),
                tool.description(),
                tool.method(),
                tool.urlTemplate(),
                readStringList(tool.allowedHosts()),
                readStringMap(tool.requestHeaders()),
                readJson(tool.parameterSchema()),
                readJson(tool.requestBodyTemplate()),
                tool.responseJsonPointer(),
                tool.connectTimeoutMs(),
                tool.readTimeoutMs(),
                tool.maxResponseBytes(),
                tool.maxOutputBytes(),
                tool.credentialHeader(),
                tool.encryptedCredential() != null && !tool.encryptedCredential().isBlank(),
                tool.status());
    }

    /**
     * 记录不包含请求头、模板和凭证的工具配置操作。
     *
     * @param operation 操作名称
     * @param tool 工具视图
     */
    private void recordToolOperation(String operation, ToolView tool) {
        operateLogRecorder.recordSuccess(
                operation,
                "HTTP_TOOL",
                tool.id(),
                Map.of(
                        "name", tool.name(),
                        "method", tool.method(),
                        "status", tool.status()));
    }

    /**
     * 将技能记录转换为管理视图。
     *
     * @param skill 技能记录
     * @return 技能视图
     */
    private SkillView toView(SkillRecord skill) {
        SkillManifest manifest = manifestValidator.validate(readJson(skill.manifest()));
        return new SkillView(
                skill.id(),
                manifest.name(),
                manifest.description(),
                manifest.prompt(),
                manifest.knowledgeBaseIds(),
                manifest.toolIds(),
                skill.status(),
                skill.validationResult());
    }

    /**
     * 将工具记录转换为执行配置。
     *
     * @param tool 工具记录
     * @return 工具执行配置
     */
    private HttpToolRuntimeConfiguration toRuntimeConfiguration(ToolRecord tool) {
        return new HttpToolRuntimeConfiguration(
                tool.id(),
                tool.name(),
                tool.method(),
                tool.urlTemplate(),
                Set.copyOf(readStringList(tool.allowedHosts())),
                readStringMap(tool.requestHeaders()),
                readJson(tool.requestBodyTemplate()).isEmpty()
                        ? null
                        : writeJson(readJson(tool.requestBodyTemplate())),
                tool.responseJsonPointer(),
                tool.connectTimeoutMs(),
                tool.readTimeoutMs(),
                tool.maxResponseBytes(),
                tool.maxOutputBytes(),
                tool.credentialHeader(),
                tool.encryptedCredential());
    }

    /**
     * 将对象序列化为 JSON。
     *
     * @param value 待序列化对象
     * @return JSON 文本
     */
    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JacksonException exception) {
            throw invalid("工具或技能 JSON 无法保存");
        }
    }

    /**
     * 读取 JSON 节点。
     *
     * @param json JSON 文本
     * @return JSON 节点
     */
    private JsonNode readJson(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的工具或技能 JSON 无效", exception);
        }
    }

    /**
     * 读取字符串列表 JSON。
     *
     * @param json JSON 文本
     * @return 字符串列表
     */
    private List<String> readStringList(String json) {
        try {
            return List.copyOf(objectMapper.readValue(json, STRING_LIST_TYPE));
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的允许主机 JSON 无效", exception);
        }
    }

    /**
     * 读取字符串映射 JSON。
     *
     * @param json JSON 文本
     * @return 字符串映射
     */
    private Map<String, String> readStringMap(String json) {
        try {
            return Map.copyOf(objectMapper.readValue(json, STRING_MAP_TYPE));
        } catch (JacksonException exception) {
            throw new IllegalStateException("数据库中的请求头 JSON 无效", exception);
        }
    }

    /**
     * 规范化启停状态。
     *
     * @param status 输入状态
     * @return 数据库状态
     */
    private String normalizedStatus(String status) {
        String normalized = status == null || status.isBlank()
                ? "ENABLED"
                : status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("ENABLED", "DISABLED").contains(normalized)) {
            throw invalid("配置状态不受支持");
        }
        return normalized;
    }

    /**
     * 把空白文本转换为空值。
     *
     * @param value 输入文本
     * @return 规范化文本
     */
    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * 创建输入校验错误。
     *
     * @param detail 错误说明
     * @return 输入错误
     */
    private HaozGptProblemException invalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.BAD_REQUEST,
                "tool-skill-validation-failed",
                "工具或技能配置校验失败",
                detail);
    }

    /**
     * 创建能力引用错误。
     *
     * @param detail 错误说明
     * @return 引用错误
     */
    private HaozGptProblemException referenceInvalid(String detail) {
        return new HaozGptProblemException(
                HttpStatus.UNPROCESSABLE_CONTENT,
                "tool-skill-reference-invalid",
                "工具或技能引用无效",
                detail);
    }

    /**
     * 创建配置冲突错误。
     *
     * @param detail 错误说明
     * @return 冲突错误
     */
    private HaozGptProblemException conflict(String detail) {
        return new HaozGptProblemException(
                HttpStatus.CONFLICT,
                "tool-skill-conflict",
                "工具或技能配置冲突",
                detail);
    }

    /**
     * 创建资源不存在错误。
     *
     * @param detail 错误说明
     * @return 不存在错误
     */
    private HaozGptProblemException notFound(String detail) {
        return new HaozGptProblemException(
                HttpStatus.NOT_FOUND,
                "tool-skill-not-found",
                "工具或技能不存在",
                detail);
    }

    private record ValidatedTool(
            String name,
            String description,
            String method,
            String urlTemplate,
            Set<String> allowedHosts,
            Map<String, String> requestHeaders,
            JsonNode parameterSchema,
            JsonNode requestBodyTemplate,
            String responseJsonPointer,
            int connectTimeoutMs,
            int readTimeoutMs,
            int maxResponseBytes,
            int maxOutputBytes,
            String credentialHeader,
            String status) {
    }

    public record ToolWriteCommand(
            String name,
            String description,
            String method,
            String urlTemplate,
            List<String> allowedHosts,
            Map<String, String> requestHeaders,
            JsonNode parameterSchema,
            JsonNode requestBodyTemplate,
            String responseJsonPointer,
            int connectTimeoutMs,
            int readTimeoutMs,
            int maxResponseBytes,
            int maxOutputBytes,
            String credentialHeader,
            String credential,
            String status) {
    }

    public record ToolView(
            long id,
            String name,
            String description,
            String method,
            String urlTemplate,
            List<String> allowedHosts,
            Map<String, String> requestHeaders,
            JsonNode parameterSchema,
            JsonNode requestBodyTemplate,
            String responseJsonPointer,
            int connectTimeoutMs,
            int readTimeoutMs,
            int maxResponseBytes,
            int maxOutputBytes,
            String credentialHeader,
            boolean credentialConfigured,
            String status) {
    }

    public record SkillWriteCommand(JsonNode manifest, String status) {
    }

    public record SkillView(
            long id,
            String name,
            String description,
            String prompt,
            List<Long> knowledgeBaseIds,
            List<Long> toolIds,
            String status,
            String validationResult) {
    }

    public record AgentCapabilityCommand(List<Long> toolIds, List<Long> skillIds) {
    }

    public record AgentCapabilityView(List<Long> toolIds, List<Long> skillIds) {
    }

    public record SkillRuntimeCapabilities(
            String prompt,
            Set<Long> knowledgeBaseIds,
            Set<Long> toolIds) {
    }
}
