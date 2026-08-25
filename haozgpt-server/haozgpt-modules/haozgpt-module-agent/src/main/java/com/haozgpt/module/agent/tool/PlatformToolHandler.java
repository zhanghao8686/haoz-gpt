package com.haozgpt.module.agent.tool;

import java.util.Map;
import tools.jackson.databind.JsonNode;

public interface PlatformToolHandler {

    /**
     * 返回处理器对应的工具类型。
     *
     * @return 工具类型
     */
    String toolType();

    /**
     * 返回编译期注册编码。
     *
     * @return 工具编码
     */
    String code();

    /**
     * 执行内置或业务 API 工具。
     *
     * @param parameters 调用参数
     * @return 工具结果
     */
    ToolExecutionResult execute(Map<String, Object> parameters);

    /**
     * 使用函数创建一个轻量编译期工具处理器。
     *
     * @param toolType 工具类型
     * @param code 工具编码
     * @param executor 执行函数
     * @return 工具处理器
     */
    static PlatformToolHandler of(
            String toolType,
            String code,
            ToolExecutor executor) {
        return new PlatformToolHandler() {
            /**
             * 返回固定工具类型。
             *
             * @return 工具类型
             */
            @Override
            public String toolType() {
                return toolType;
            }

            /**
             * 返回固定工具编码。
             *
             * @return 工具编码
             */
            @Override
            public String code() {
                return code;
            }

            /**
             * 调用注册的执行函数。
             *
             * @param parameters 调用参数
             * @return 工具结果
             */
            @Override
            public ToolExecutionResult execute(Map<String, Object> parameters) {
                return executor.execute(parameters);
            }
        };
    }

    @FunctionalInterface
    interface ToolExecutor {

        /**
         * 执行工具函数。
         *
         * @param parameters 调用参数
         * @return 工具结果
         */
        ToolExecutionResult execute(Map<String, Object> parameters);
    }

    public record ToolExecutionResult(
            Integer httpStatus,
            JsonNode output) {

        /**
         * 创建没有 HTTP 状态的工具结果。
         *
         * @param output 工具输出
         * @return 工具结果
         */
        public static ToolExecutionResult of(JsonNode output) {
            return new ToolExecutionResult(null, output);
        }

        /**
         * 创建包含 HTTP 状态的业务 API 结果。
         *
         * @param httpStatus HTTP 状态
         * @param output 工具输出
         * @return 工具结果
         */
        public static ToolExecutionResult http(
                int httpStatus,
                JsonNode output) {
            return new ToolExecutionResult(httpStatus, output);
        }
    }
}
