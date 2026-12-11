package com.example.agent.llm.client;

import com.example.agent.llm.api.model.ModelInput;
import com.example.agent.llm.api.model.ModelResult;
import com.example.agent.llm.api.protocol.LlmInternalProtocol;
import com.example.agent.llm.client.config.LlmClientConfiguration;
import com.example.agent.llm.client.config.LlmClientProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 使用真实本机 HttpServer 验证 RemoteModelClient 的无缓冲流式传输：
 * 必须在服务端结束响应前，客户端就能立刻收到第一段 delta 回调。
 */
class RemoteModelStreamingTransportTest {

    @Test
    void shouldDeliverFirstDeltaBeforeServerCompletesResponse() throws Exception {
        CountDownLatch firstDeltaReceived = new CountDownLatch(1);
        AtomicReference<String> receivedToken = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext(LlmInternalProtocol.PATH_GENERATE_STREAM, exchange -> {
            receivedToken.set(exchange.getRequestHeaders().getFirst(LlmInternalProtocol.HEADER_INTERNAL_TOKEN));
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream;charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);

            try (OutputStream out = exchange.getResponseBody()) {
                out.write("event: delta\ndata: {\"text\":\"第一段\"}\n\n".getBytes(StandardCharsets.UTF_8));
                out.flush();

                boolean unlocked = firstDeltaReceived.await(5, TimeUnit.SECONDS);
                if (!unlocked) {
                    return;
                }

                out.write("event: delta\ndata: {\"text\":\"第二段\"}\n\n".getBytes(StandardCharsets.UTF_8));
                out.write(("event: completed\n"
                        + "data: {\"text\":\"第一段第二段\",\"toolCalls\":[],\"outputItems\":[{\"type\":\"message\"}]}\n\n")
                        .getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();

        try {
            LlmClientProperties properties = new LlmClientProperties();
            properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.setInternalToken("live-stream-token");

            ObjectMapper objectMapper = new ObjectMapper();
            LlmClientConfiguration config = new LlmClientConfiguration();
            RestClient blocking = config.llmBlockingRestClient(properties);
            RestClient streaming = config.llmStreamRestClient(properties);
            RemoteModelClient client = (RemoteModelClient) config.remoteModelClient(
                    properties, blocking, streaming, config.remoteModelStreamReader(objectMapper), objectMapper
            );

            List<String> deltas = new ArrayList<>();
            ModelResult result = client.generateStream(ModelInput.text("真流式验证"), chunk -> {
                deltas.add(chunk);
                if ("第一段".equals(chunk)) {
                    firstDeltaReceived.countDown();
                }
            });

            assertThat(receivedToken.get()).isEqualTo("live-stream-token");
            assertThat(deltas).containsExactly("第一段", "第二段");
            assertThat(result.text()).isEqualTo("第一段第二段");
            assertThat(result.outputItems()).hasSize(1);
        } finally {
            server.stop(0);
        }
    }
}
