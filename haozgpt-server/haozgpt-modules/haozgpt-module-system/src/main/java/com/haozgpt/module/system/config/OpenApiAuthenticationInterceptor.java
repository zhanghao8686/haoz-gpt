package com.haozgpt.module.system.config;

import com.haozgpt.module.system.api.OpenApiAuthorizationApi;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.HandlerInterceptor;

final class OpenApiAuthenticationInterceptor implements HandlerInterceptor {

    private final OpenApiAuthorizationApi authorizationApi;

    /**
     * 创建开放 API 独立认证拦截器。
     *
     * @param authorizationApi 开放认证 API
     */
    OpenApiAuthenticationInterceptor(
            OpenApiAuthorizationApi authorizationApi) {
        this.authorizationApi = authorizationApi;
    }

    /**
     * 校验开放请求并把认证结果写入请求属性。
     *
     * @param request HTTP 请求
     * @param response HTTP 响应
     * @param handler 当前处理器
     * @return 是否继续处理
     */
    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler) {
        if (request.getDispatcherType() == DispatcherType.ASYNC
                || request.getAttribute(
                        OpenApiAuthorizationApi.REQUEST_CONTEXT_ATTRIBUTE)
                != null) {
            return true;
        }
        request.setAttribute(
                OpenApiAuthorizationApi.REQUEST_CONTEXT_ATTRIBUTE,
                authorizationApi.authenticateAndConsume(
                        request.getHeader(HttpHeaders.AUTHORIZATION),
                        request.getRemoteAddr()));
        return true;
    }
}
