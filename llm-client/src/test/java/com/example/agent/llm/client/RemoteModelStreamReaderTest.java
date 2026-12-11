package com.example.agent.llm.client;

import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证内部三事件 SSE 解析器：正常增量与完成、跨分片中文、注释心跳、error 事件、提前 EOF 与中断取消。
 */
class RemoteModelStreamReaderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RemoteModelStreamReader reader = new RemoteModelStreamReader(objectMapper);

    @Test
    void shouldParseDeltasCommentsUnknownEventsAndCompletedWithToolCalls() throws Exception {
        String sse = ": keep-alive\r\n"
                + "\r\n"
                + "event: delta\r\n"
                + "data: {\"text\":\"你好\"}\r\n"
                + "\r\n"
                + "event: future_metric\r\n"
                + "data: {\"tokens\":12}\r\n"
                + "\r\n"
                + "event: delta\r\n"
                + "data: {\"text\":\"世界\"}\r\n"
                + "\r\n"
                + "event: completed\r\n"
                + "data: {\"text\":\"你好世界\",\"toolCalls\":[{\"callId\":\"c1\",\"name\":\"query_order\",\"arguments\":\"{\\\"orderId\\\":\\\"10001\\\"}\"}],\"outputItems\":[{\"type\":\"function_call\",\"call_id\":\"c1\"}]}\r\n"
                + "\r\n";

        List<String> deltas = new ArrayList<>();
        // 每次仅提供 3 个字节，验证跨字节分片的 UTF-8 中文解析无乱码。
        InputStream chunked = new ChunkedInputStream(sse.getBytes(StandardCharsets.UTF_8), 3);

        ModelResult result = reader.read(chunked, deltas::add);

        assertThat(deltas).containsExactly("你好", "世界");
        assertThat(result.text()).isEqualTo("你好世界");
        assertThat(result.toolCalls()).hasSize(1);
        assertThat(result.toolCalls().get(0).callId()).isEqualTo("c1");
        assertThat(result.outputItems()).hasSize(1);
        assertThat(result.outputItems().get(0).path("call_id").asText()).isEqualTo("c1");
    }

    @Test
    void shouldThrowRemoteModelCallExceptionOnErrorEvent() {
        String sse = "event: delta\n"
                + "data: {\"text\":\"半截\"}\n\n"
                + "event: error\n"
                + "data: {\"code\":\"MODEL_UPSTREAM_ERROR\",\"message\":\"上游限流\"}\n\n";

        List<String> deltas = new ArrayList<>();
        assertThatThrownBy(() -> reader.read(toStream(sse), deltas::add))
                .isInstanceOf(RemoteModelCallException.class)
                .hasMessage("上游限流")
                .extracting("errorCode")
                .isEqualTo(LlmInternalProtocol.ERROR_CODE_UPSTREAM_ERROR);
        assertThat(deltas).containsExactly("半截");
    }

    @Test
    void shouldFailOnPrematureEofWithoutCompletedEvent() {
        String sse = "event: delta\n"
                + "data: {\"text\":\"未完成\"}\n\n";

        assertThatThrownBy(() -> reader.read(toStream(sse), text -> { }))
                .isInstanceOf(RemoteModelCallException.class)
                .hasMessageContaining("提前结束");
    }

    @Test
    void shouldStopWhenThreadIsInterrupted() {
        String sse = "event: delta\n"
                + "data: {\"text\":\"片段\"}\n\n";

        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> reader.read(toStream(sse), text -> { }))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("已中断");
        } finally {
            Thread.interrupted();
        }
    }

    private InputStream toStream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    /** 每次 read 最多返回固定字节数，模拟网络拆包。 */
    private static final class ChunkedInputStream extends InputStream {

        private final byte[] bytes;
        private final int maxChunk;
        private int position;

        private ChunkedInputStream(byte[] bytes, int maxChunk) {
            this.bytes = bytes;
            this.maxChunk = maxChunk;
        }

        @Override
        public int read() {
            if (position >= bytes.length) {
                return -1;
            }
            return bytes[position++] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (position >= bytes.length) {
                return -1;
            }
            int size = Math.min(Math.min(length, maxChunk), bytes.length - position);
            System.arraycopy(bytes, position, buffer, offset, size);
            position += size;
            return size;
        }
    }
}
