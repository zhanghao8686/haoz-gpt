package com.haozgpt.security.config;

import cn.dev33.satoken.stp.StpUtil;
import com.haozgpt.web.error.HaozGptProblemException;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;

final class AdminSessionInterceptor implements HandlerInterceptor {

    private static final String LOGIN_PATH = "/api/admin/v1/auth/login";
    private static final Set<String> WRITE_METHODS = Set.of(
            HttpMethod.POST.name(),
            HttpMethod.PUT.name(),
            HttpMethod.PATCH.name(),
            HttpMethod.DELETE.name());

    private final String publicOrigin;

    AdminSessionInterceptor(String publicOrigin) {
        this.publicOrigin = publicOrigin;
    }

    /**
     * 登录接口保持匿名，其余管理接口校验会话，管理写请求额外校验来源。
     *
     * @param request 当前请求
     * @param response 当前响应
     * @param handler 当前处理器
     * @return 是否继续处理请求
     */
    @Override
    public boolean preHandle(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler) {
        if (request.getDispatcherType() == DispatcherType.ASYNC) {
            return true;
        }
        if (LOGIN_PATH.equals(request.getRequestURI())) {
            validateTrustedOrigin(request);
            return true;
        }
        if (!StpUtil.isLogin()) {
            throw new HaozGptProblemException(
                    HttpStatus.UNAUTHORIZED,
                    "unauthenticated",
                    "未登录",
                    "请先登录管理员账号");
        }
        if (WRITE_METHODS.contains(request.getMethod())) {
            validateTrustedOrigin(request);
        }
        return true;
    }

    /**
     * 校验管理写请求来自部署配置的公开站点。
     *
     * @param request 当前请求
     */
    private void validateTrustedOrigin(HttpServletRequest request) {
        if (!publicOrigin.equals(request.getHeader(HttpHeaders.ORIGIN))) {
            throw new HaozGptProblemException(
                    HttpStatus.FORBIDDEN,
                    "request-origin-rejected",
                    "请求来源不可信",
                    "管理写请求来源校验失败");
        }
    }
}
