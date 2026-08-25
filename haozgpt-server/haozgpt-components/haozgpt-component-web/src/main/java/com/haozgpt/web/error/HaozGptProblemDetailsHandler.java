package com.haozgpt.web.error;

import com.haozgpt.web.filter.HaozGptRequestIdFilter;
import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class HaozGptProblemDetailsHandler extends ResponseEntityExceptionHandler {

    public static final String ERROR_TYPE_REQUEST_ATTRIBUTE =
            HaozGptProblemDetailsHandler.class.getName() + ".errorType";
    public static final String ERROR_DETAIL_REQUEST_ATTRIBUTE =
            HaozGptProblemDetailsHandler.class.getName() + ".errorDetail";

    private static final Logger LOGGER = LoggerFactory.getLogger(HaozGptProblemDetailsHandler.class);
    private static final URI VALIDATION_FAILED_TYPE = URI.create("urn:haozgpt:problem:validation-failed");
    private static final URI REQUEST_INVALID_TYPE = URI.create("urn:haozgpt:problem:request-invalid");
    private static final URI RESOURCE_NOT_FOUND_TYPE = URI.create("urn:haozgpt:problem:resource-not-found");
    private static final URI INTERNAL_SERVER_ERROR_TYPE =
            URI.create("urn:haozgpt:problem:internal-server-error");

    /**
     * 将业务模块声明的稳定错误转换为 Problem Details。
     *
     * @param exception 业务错误
     * @return 业务错误响应
     */
    @ExceptionHandler(HaozGptProblemException.class)
    public ResponseEntity<Object> handleProblemException(HaozGptProblemException exception) {
        return problem(
                exception.status(),
                HttpHeaders.EMPTY,
                URI.create("urn:haozgpt:problem:" + exception.type()),
                exception.title(),
                exception.getMessage());
    }

    /**
     * 将 Bean Validation 错误转换为统一 Problem Details。
     *
     * @param exception 参数校验异常
     * @param headers 响应头
     * @param status HTTP 状态
     * @param request 当前请求
     * @return 参数校验错误响应
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .orElse("请求参数不符合要求");
        return problem(
                status,
                headers,
                VALIDATION_FAILED_TYPE,
                "请求参数校验失败",
                detail);
    }

    /**
     * 将 Spring MVC 原生方法参数校验错误转换为统一 Problem Details。
     *
     * @param exception 方法参数校验异常
     * @param headers 响应头
     * @param status HTTP 状态
     * @param request 当前请求
     * @return 参数校验错误响应
     */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        return problem(
                status,
                headers,
                VALIDATION_FAILED_TYPE,
                "请求参数校验失败",
                "请求参数不符合要求");
    }

    /**
     * 将方法参数约束错误转换为统一 Problem Details。
     *
     * @param exception 方法参数约束异常
     * @return 参数校验错误响应
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Object> handleConstraintViolation(
            ConstraintViolationException exception) {
        return problem(
                HttpStatus.BAD_REQUEST,
                HttpHeaders.EMPTY,
                VALIDATION_FAILED_TYPE,
                "请求参数校验失败",
                "请求参数不符合要求");
    }

    /**
     * 将未匹配到接口的请求转换为 404 Problem Details。
     *
     * @param exception 接口未找到异常
     * @param headers 响应头
     * @param status HTTP 状态
     * @param request 当前请求
     * @return 资源不存在响应
     */
    @Override
    protected ResponseEntity<Object> handleNoHandlerFoundException(
            NoHandlerFoundException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        return resourceNotFound(status, headers);
    }

    /**
     * 将未匹配到静态资源的请求转换为 404 Problem Details。
     *
     * @param exception 资源未找到异常
     * @param headers 响应头
     * @param status HTTP 状态
     * @param request 当前请求
     * @return 资源不存在响应
     */
    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(
            NoResourceFoundException exception,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request) {
        return resourceNotFound(status, headers);
    }

    /**
     * 将 Spring MVC 已识别的请求异常转换为稳定且脱敏的 Problem Details。
     *
     * @param exception 请求处理异常
     * @param body Spring MVC 默认响应体
     * @param headers 响应头
     * @param statusCode HTTP 状态
     * @param request 当前请求
     * @return 统一错误响应
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception exception,
            Object body,
            HttpHeaders headers,
            HttpStatusCode statusCode,
            WebRequest request) {
        if (statusCode.is4xxClientError()) {
            return problem(
                    statusCode,
                    headers,
                    REQUEST_INVALID_TYPE,
                    "请求无效",
                    "请求方法或参数不符合要求");
        }
        logInternalError(exception);
        return problem(
                statusCode,
                headers,
                INTERNAL_SERVER_ERROR_TYPE,
                "服务器内部错误",
                "服务器处理请求时发生错误");
    }

    /**
     * 将未识别异常转换为不包含内部实现细节的 Problem Details。
     *
     * @param exception 未识别异常
     * @return 脱敏后的服务端错误响应
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnknownException(Exception exception) {
        logInternalError(exception);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                HttpHeaders.EMPTY,
                INTERNAL_SERVER_ERROR_TYPE,
                "服务器内部错误",
                "服务器处理请求时发生错误");
    }

    /**
     * 创建资源不存在的统一响应。
     *
     * @param status HTTP 状态
     * @param headers 响应头
     * @return 资源不存在响应
     */
    private ResponseEntity<Object> resourceNotFound(HttpStatusCode status, HttpHeaders headers) {
        return problem(
                status,
                headers,
                RESOURCE_NOT_FOUND_TYPE,
                "请求资源不存在",
                "请求的接口或资源不存在");
    }

    /**
     * 记录不包含异常消息和堆栈的服务端错误摘要。
     *
     * @param exception 服务端异常
     */
    private void logInternalError(Exception exception) {
        LOGGER.error(
                "请求处理失败，requestId={}，errorType={}",
                MDC.get(HaozGptRequestIdFilter.REQUEST_ID_MDC_KEY),
                exception.getClass().getSimpleName());
    }

    /**
     * 创建包含请求 ID 的标准 Problem Details 响应。
     *
     * @param status HTTP 状态
     * @param headers 响应头
     * @param type 稳定错误类型
     * @param title 错误标题
     * @param detail 错误说明
     * @return Problem Details 响应
     */
    private ResponseEntity<Object> problem(
            HttpStatusCode status,
            HttpHeaders headers,
            URI type,
            String title,
            String detail) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(status, detail);
        problemDetail.setType(type);
        problemDetail.setTitle(title);
        problemDetail.setProperty(
                HaozGptRequestIdFilter.REQUEST_ID_MDC_KEY,
                MDC.get(HaozGptRequestIdFilter.REQUEST_ID_MDC_KEY));
        exposeAccessLogFacts(type, detail);
        return ResponseEntity.status(status)
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problemDetail);
    }

    /**
     * 将稳定错误类型和安全说明暴露给请求完成日志。
     *
     * @param type Problem Details 类型
     * @param detail 安全错误说明
     */
    private void exposeAccessLogFacts(URI type, String detail) {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes)) {
            return;
        }
        String typeValue = type.toString();
        String prefix = "urn:haozgpt:problem:";
        attributes.getRequest().setAttribute(
                ERROR_TYPE_REQUEST_ATTRIBUTE,
                typeValue.startsWith(prefix)
                        ? typeValue.substring(prefix.length())
                        : typeValue);
        attributes.getRequest().setAttribute(
                ERROR_DETAIL_REQUEST_ATTRIBUTE,
                detail);
    }
}
