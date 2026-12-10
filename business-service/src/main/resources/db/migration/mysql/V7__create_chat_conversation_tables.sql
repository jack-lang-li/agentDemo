-- 多轮聊天会话、消息与工具调用轨迹表。
-- 所有表均按租户与本人归属隔离，写入由服务端自动补齐 tenant_id。

CREATE TABLE biz_chat_conversation
(
    tenant_id VARCHAR(64) NOT NULL
        COMMENT '所属客户或租户ID',

    conversation_id VARCHAR(64) NOT NULL
        COMMENT '租户内聊天会话ID，由应用生成',

    owner_user_id VARCHAR(64) NOT NULL
        COMMENT '会话归属的内部用户ID',

    channel_code VARCHAR(32) NOT NULL
        COMMENT '聊天执行通道编码：local-agent 或 dify-workflow',

    title VARCHAR(100) NOT NULL
        COMMENT '会话标题',

    last_message_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        COMMENT '最后一条消息时间，约定UTC',

    created_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        COMMENT '创建时间，约定UTC',

    updated_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3)
        COMMENT '最后更新时间，约定UTC',

    PRIMARY KEY (tenant_id, conversation_id),

    KEY idx_biz_chat_conv_owner_active (tenant_id, owner_user_id, last_message_at DESC),

    CONSTRAINT fk_biz_chat_conv_owner
        FOREIGN KEY (tenant_id, owner_user_id)
            REFERENCES iam_user (tenant_id, user_id)
            ON DELETE RESTRICT
            ON UPDATE RESTRICT,

    CONSTRAINT ck_biz_chat_conv_channel
        CHECK (channel_code IN ('local-agent', 'dify-workflow')),

    CONSTRAINT ck_biz_chat_conv_title
        CHECK (CHAR_LENGTH(TRIM(title)) > 0)
)
    ENGINE = InnoDB
DEFAULT CHARACTER SET = utf8mb4
COLLATE = utf8mb4_0900_as_cs
COMMENT = '多轮聊天会话';


CREATE TABLE biz_chat_message
(
    tenant_id VARCHAR(64) NOT NULL
        COMMENT '所属客户或租户ID',

    message_id VARCHAR(64) NOT NULL
        COMMENT '消息ID，由应用生成',

    conversation_id VARCHAR(64) NOT NULL
        COMMENT '所属聊天会话ID',

    seq_no INT UNSIGNED NOT NULL
        COMMENT '会话内单调递增消息序号，从1开始',

    role VARCHAR(16) NOT NULL
        COMMENT '消息角色：USER 或 ASSISTANT',

    content MEDIUMTEXT NOT NULL
        COMMENT '消息正文',

    status VARCHAR(16) NOT NULL
        COMMENT '消息状态：COMPLETED 或 FAILED',

    created_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        COMMENT '创建时间，约定UTC',

    PRIMARY KEY (tenant_id, message_id),

    UNIQUE KEY uk_biz_chat_msg_conv_seq (tenant_id, conversation_id, seq_no),

    CONSTRAINT fk_biz_chat_msg_conv
        FOREIGN KEY (tenant_id, conversation_id)
            REFERENCES biz_chat_conversation (tenant_id, conversation_id)
            ON DELETE RESTRICT
            ON UPDATE RESTRICT,

    CONSTRAINT ck_biz_chat_msg_role
        CHECK (role IN ('USER', 'ASSISTANT')),

    CONSTRAINT ck_biz_chat_msg_status
        CHECK (status IN ('COMPLETED', 'FAILED'))
)
    ENGINE = InnoDB
DEFAULT CHARACTER SET = utf8mb4
COLLATE = utf8mb4_0900_as_cs
COMMENT = '聊天消息记录';


CREATE TABLE biz_chat_tool_trace
(
    tenant_id VARCHAR(64) NOT NULL
        COMMENT '所属客户或租户ID',

    trace_id VARCHAR(64) NOT NULL
        COMMENT '工具轨迹ID，由应用生成',

    conversation_id VARCHAR(64) NOT NULL
        COMMENT '所属聊天会话ID',

    assistant_message_id VARCHAR(64) NOT NULL
        COMMENT '关联的助手回答消息ID',

    call_id VARCHAR(128) NOT NULL
        COMMENT '模型生成的工具调用ID',

    tool_name VARCHAR(64) NOT NULL
        COMMENT '工具名称',

    arguments_json TEXT NOT NULL
        COMMENT '模型传入的工具参数JSON',

    result_json MEDIUMTEXT NOT NULL
        COMMENT '回传给模型的工具执行结果JSON',

    status VARCHAR(16) NOT NULL
        COMMENT '执行状态：SUCCESS 或 ERROR',

    duration_ms INT UNSIGNED NOT NULL
        COMMENT '工具执行耗时（毫秒）',

    created_at DATETIME(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        COMMENT '创建时间，约定UTC',

    PRIMARY KEY (tenant_id, trace_id),

    KEY idx_biz_chat_trace_msg (tenant_id, assistant_message_id, created_at),

    KEY idx_biz_chat_trace_conv (tenant_id, conversation_id, created_at),

    CONSTRAINT fk_biz_chat_trace_conv
        FOREIGN KEY (tenant_id, conversation_id)
            REFERENCES biz_chat_conversation (tenant_id, conversation_id)
            ON DELETE RESTRICT
            ON UPDATE RESTRICT,

    CONSTRAINT fk_biz_chat_trace_msg
        FOREIGN KEY (tenant_id, assistant_message_id)
            REFERENCES biz_chat_message (tenant_id, message_id)
            ON DELETE RESTRICT
            ON UPDATE RESTRICT,

    CONSTRAINT ck_biz_chat_trace_status
        CHECK (status IN ('SUCCESS', 'ERROR'))
)
    ENGINE = InnoDB
DEFAULT CHARACTER SET = utf8mb4
COLLATE = utf8mb4_0900_as_cs
COMMENT = 'Agent 工具调用审计轨迹';