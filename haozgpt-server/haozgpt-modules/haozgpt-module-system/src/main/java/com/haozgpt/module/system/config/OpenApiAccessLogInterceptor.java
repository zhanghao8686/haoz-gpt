package com.haozgpt.module.system.config;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import com.haozgpt.module.system.api.OpenApiAuthorizationApi.OpenApiRequestContext;
import com.haozgpt.module.system.service.OpenApiAccessLogService;
import com.haozgpt.module.system.service.OpenApiAccessLogService.OpenApiAccessCommand;
import com.haozgpt.web.error.HaozGptProblemDetailsHandler;
import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

final class OpenApiAccessLogInterceptor implements HandlerInterceptor {

    private static final String START_NANOS_REQUEST_ATTRIBUTE =
            OpenApiAccessLogInterceptor.class.getName() + ".startNanos";
    private static final String RECORDED_REQUEST_ATTRIBUTE =
            OpenApiAccessLogInterceptor.class.getName() + ".recorded";
    private static final String TRACE_ID_HEADER = "X-Trace-Id";
    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final OpenApiAccessLogService accessLogService;
    private final LongSupplier nanoTime;

    /**
     * 创建使用系统时钟的开放访问日志拦截器。
     *
     * @param accessLogService 开放访问日志服务
     */
    OpenApiAccessLogInterceptor(
            OpenApiAccessLogService accessLogService) {
        this(accessLogService, System::nanoTime);
    }

    /**
     * 创建可测试的开放访问日志拦截器。
     *
     * @param accessLogService 开放访问日志服务
     * @param nanoTime 纳秒时钟
     */
    OpenApiAccessLogInterceptor(
            OpenApiAccessLogService accessLogService,
            LongSupplier nanoTime) {
        this.accessLogService = accessLogService;
        this.nanoTime = nanoTime;
    }

    /**
     * 记录请求开始时间，异步再次分派时沿用原时间。
     *
     * @param request HTTP 请求
     * @param response HTTP 响应
     * @param handler 当前处理器
     * @return 始终继续处理
     */
    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler) {
        if (request.getAttribute(START_NANOS_REQUEST_ATTRIBUTE) == null) {
            request.setAttribute(
                    START_NANOS_REQUEST_ATTRIBUTE,
                    nanoTime.getAsLong());
        }
        return true;
    }

    /**
     * 请求完成后保存一次脱敏的结构化访问事实。
     *
     * @param request HTTP 请求
     * @param response HTTP 响应
     * @param handler 当前处理器
     * @param exception 请求处理异常
     */
    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception exception) {
        if (Boolean.TRUE.equals(
                request.getAttribute(RECORDED_REQUEST_ATTRIBUTE))) {
            return;
        }
        request.setAttribute(RECORDED_REQUEST_ATTRIBUTE, true);
        accessLogService.recordOpenApi(new OpenApiAccessCommand(
                apiKeyId(request),
                response.getHeader(HaozGptRequestIdFilter.REQUEST_ID_HEADER),
                request.getHeader(TRACE_ID_HEADER),
                request.getHeader(IDEMPOTENCY_KEY_HEADER),
                request.getMethod(),
                pathTemplate(request),
                response.getStatus(),
                durationMs(request),
                attribute(
                        request,
                        HaozGptProblemDetailsHandler
                                .ERROR_TYPE_REQUEST_ATTRIBUTE),
                attribute(
                        request,
                        HaozGptProblemDetailsHandler
                                .ERROR_DETAIL_REQUEST_ATTRIBUTE)));
    }

    /**
     * 读取已认证的平台 Key 主键。
     *
     * @param request HTTP 请求
     * @return 平台 Key 主键，未认证时为空
     */
    private Long apiKeyId(HttpServletRequest request) {
        Object context = request.getAttribute(
                OpenApiAuthorizationApi.REQUEST_CONTEXT_ATTRIBUTE);
        return context instanceof OpenApiRequestContext requestContext
                ? requestContext.apiKeyId()
                : null;
    }

    /**
     * 读取匹配路径模板，未匹配时退回请求路径。
     *
     * @param request HTTP 请求
     * @return 路径模板
     */
    private String pathTemplate(HttpServletRequest request) {
        String template = attribute(
                request,
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return template == null ? request.getRequestURI() : template;
    }

    /**
     * 计算请求耗时。
     *
     * @param request HTTP 请求
     * @return 非负毫秒耗时，缺少开始时间时为空
     */
    private Long durationMs(HttpServletRequest request) {
        Object startNanos =
                request.getAttribute(START_NANOS_REQUEST_ATTRIBUTE);
        if (!(startNanos instanceof Long start)) {
            return null;
        }
        return TimeUnit.NANOSECONDS.toMillis(
                Math.max(0L, nanoTime.getAsLong() - start));
    }

    /**
     * 把可选请求属性转为字符串。
     *
     * @param request HTTP 请求
     * @param name 属性名
     * @return 属性文本，不存在时为空
     */
    private String attribute(
            HttpServletRequest request,
            String name) {
        Object value = request.getAttribute(name);
        return value == null ? null : value.toString();
    }
}
