package com.example.agent.llm.client;

/**
 * 远程调用 llm-service 失败时抛出的统一异常，携带可选 HTTP 状态码与业务错误码。
 */
public class RemoteModelCallException extends RuntimeException {

    private final Integer httpStatus;
    private final String errorCode;

    public RemoteModelCallException(String message) {
        this(null, null, message, null);
    }

    public RemoteModelCallException(String message, Throwable cause) {
        this(null, null, message, cause);
    }

    public RemoteModelCallException(Integer httpStatus, String errorCode, String message) {
        this(httpStatus, errorCode, message, null);
    }

    public RemoteModelCallException(
            Integer httpStatus,
            String errorCode,
            String message,
            Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }
}