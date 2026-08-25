package com.haozgpt.module.agent.tool;

import com.haozgpt.web.error.HaozGptProblemException;
import java.util.Objects;

public final class HttpToolResponseException extends RuntimeException {

    private final int httpStatus;
    private final HaozGptProblemException problem;

    /**
     * 创建同时保留上游状态和稳定业务错误的 HTTP 工具异常。
     *
     * @param httpStatus 上游 HTTP 状态
     * @param problem 可安全返回的稳定业务错误
     */
    HttpToolResponseException(
            int httpStatus,
            HaozGptProblemException problem) {
        super(problem.getMessage(), problem);
        this.httpStatus = httpStatus;
        this.problem = Objects.requireNonNull(problem, "稳定业务错误不能为空");
    }

    /**
     * 返回上游服务的真实 HTTP 状态。
     *
     * @return HTTP 状态
     */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * 返回可继续按现有 Problem 协议处理的稳定错误。
     *
     * @return 稳定业务错误
     */
    public HaozGptProblemException problem() {
        return problem;
    }
}
