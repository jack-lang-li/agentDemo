package com.example.agent.llm.api.protocol;

/**
 * business-service 与 llm-service 之间的内部 HTTP/SSE 协议常量。
 */
public final class LlmInternalProtocol {

    /** 同步模型生成内部接口路径。 */
    public static final String PATH_GENERATE = "/internal/v1/model/generate";

    /** 流式模型生成内部接口路径。 */
    public static final String PATH_GENERATE_STREAM = "/internal/v1/model/generate/stream";

    /** 服务间鉴权令牌请求头名称。 */
    public static final String HEADER_INTERNAL_TOKEN = "X-Internal-Token";

    /** 内部流式正文增量事件名。 */
    public static final String EVENT_DELTA = "delta";

    /** 内部流式完成事件名，负载为完整的 ModelGenerateResponse。 */
    public static final String EVENT_COMPLETED = "completed";

    /** 内部流式错误事件名，负载为 ModelStreamErrorEvent。 */
    public static final String EVENT_ERROR = "error";

    /** 内部令牌缺失或校验不通过错误码。 */
    public static final String ERROR_CODE_UNAUTHORIZED = "INTERNAL_UNAUTHORIZED";

    /** 内部请求参数不合法错误码。 */
    public static final String ERROR_CODE_BAD_REQUEST = "INTERNAL_BAD_REQUEST";

    /** 上游模型调用失败错误码。 */
    public static final String ERROR_CODE_UPSTREAM_ERROR = "MODEL_UPSTREAM_ERROR";

    private LlmInternalProtocol() {
    }
}