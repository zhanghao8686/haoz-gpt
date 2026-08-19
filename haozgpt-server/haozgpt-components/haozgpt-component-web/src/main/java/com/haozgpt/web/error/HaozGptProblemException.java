package com.haozgpt.web.error;

import java.util.Objects;
import org.springframework.http.HttpStatusCode;

public final class HaozGptProblemException extends RuntimeException {

    private final HttpStatusCode status;
    private final String type;
    private final String title;

    /**
     * 创建可安全返回给调用方的稳定业务错误。
     *
     * @param status HTTP 状态
     * @param type 稳定错误类型
     * @param title 错误标题
     * @param detail 不包含敏感信息的错误说明
     */
    public HaozGptProblemException(
            HttpStatusCode status,
            String type,
            String title,
            String detail) {
        super(Objects.requireNonNull(detail, "错误说明不能为空"));
        this.status = Objects.requireNonNull(status, "HTTP 状态不能为空");
        this.type = Objects.requireNonNull(type, "错误类型不能为空");
        this.title = Objects.requireNonNull(title, "错误标题不能为空");
    }

    /**
     * 返回 HTTP 状态。
     *
     * @return HTTP 状态
     */
    public HttpStatusCode status() {
        return status;
    }

    /**
     * 返回稳定错误类型。
     *
     * @return 错误类型
     */
    public String type() {
        return type;
    }

    /**
     * 返回错误标题。
     *
     * @return 错误标题
     */
    public String title() {
        return title;
    }
}
