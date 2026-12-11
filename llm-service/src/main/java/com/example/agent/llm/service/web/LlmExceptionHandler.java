package com.example.agent.llm.service.web;

import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 仅作用于 InternalModelController 的异常处理，避免覆盖其他未知路径默认的 404 语义。
 */
@RestControllerAdvice(assignableTypes = InternalModelController.class)
public class LlmExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(LlmExceptionHandler.class);

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail handleInvalidRequest(IllegalArgumentException exception) {
        String detail = safeDetail(exception.getMessage(), "请求参数不合法");
        logger.warn("内部模型请求参数不合法：{}", detail);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setProperty("code", LlmInternalProtocol.ERROR_CODE_BAD_REQUEST);
        return problem;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail handleUnreadableBody(HttpMessageNotReadableException exception) {
        logger.warn("内部模型请求体解析失败：{}", exception.getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_REQUEST,
                "请求体必须是合法的 JSON 对象"
        );
        problem.setProperty("code", LlmInternalProtocol.ERROR_CODE_BAD_REQUEST);
        return problem;
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUpstreamFailure(Exception exception) {
        logger.error("上游模型同步调用失败", exception);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.BAD_GATEWAY,
                "上游模型服务调用失败"
        );
        problem.setProperty("code", LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR);
        return problem;
    }

    private String safeDetail(String message, String fallback) {
        if (message == null || message.isBlank()) {
            return fallback;
        }
        return message;
    }
}