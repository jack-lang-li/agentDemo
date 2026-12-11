package com.example.agent.business;

import com.example.agent.agent.AgentRunner;
import com.example.agent.agent.DefaultAgentRunner;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.example.agent.business.chat.adapter.persistence.mapper.ChatConversationMapper;
import com.example.agent.business.chat.adapter.persistence.mapper.ChatMessageMapper;
import com.example.agent.business.integration.dify.DifyWorkflowClient;
import com.example.agent.business.order.adapter.persistence.mapper.OrderQueryMapper;
import com.example.agent.business.logistics.adapter.persistence.mapper.LogisticsQueryMapper;
import com.example.agent.business.security.session.SessionMaxLifetimeFilter;
import com.example.agent.business.security.session.SessionSecurityProperties;
import com.example.agent.business.security.session.SessionStorageExceptionFilter;
import com.example.agent.business.security.session.TenantUserIndexResolver;
import com.example.agent.business.tenant.async.TenantTaskDecorator;
import com.example.agent.business.tenant.config.TenantWriteGuardInnerInterceptor;
import com.example.agent.business.tenant.web.LoginTenantResolver;
import com.example.agent.business.tenant.web.TenantContextFilter;
import com.example.agent.llm.api.ModelClient;
import com.example.agent.llm.client.RemoteModelClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.session.IndexResolver;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** 保护真实装配，不使用 ModelClient Mock，避免业务集成测试掩盖缺失 Bean。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "agent.llm.client.base-url=http://llm.invalid",
        "agent.llm.client.internal-token=test-internal-token",
        "dify.api-key=test-dify-key",
        "dify.base-url=http://dify.invalid/v1",
        "logging.file.name=target/test-logs/business-service.log",
        "app.security.tenant-id=demo-tenant-1",
        "app.security.dev.alice-password=Alice-test-123",
        "app.security.dev.bob-password=Bob-test-123",
        "server.servlet.session.cookie.secure=false"
})
@ActiveProfiles({"dev", "dev-memory", "no-db-test"})
class BusinessServiceWiringTest {

    @MockitoBean
    private OrderQueryMapper orderMapper;

    @MockitoBean
    private LogisticsQueryMapper logisticsMapper;

    @MockitoBean
    private ChatConversationMapper chatConversationMapper;

    @MockitoBean
    private ChatMessageMapper chatMessageMapper;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private TestRestTemplate http;

    @Autowired
    private ObjectMapper mapper;

    @LocalServerPort
    private int port;

    @Test
    void shouldAssembleRemoteModelClientAgentAndDifyWithoutLocalProviderOrOtherServices() {
        assertThat(context.getBeansOfType(ModelClient.class)).hasSize(1);
        assertThat(context.getBean(ModelClient.class)).isInstanceOf(RemoteModelClient.class);
        assertThat(java.util.Arrays.stream(context.getBeanDefinitionNames())
                .map(context::getType)
                .filter(type -> type != null)
                .map(Class::getName))
                .noneMatch(name -> name.startsWith("com.example.agent.llm.provider.")
                        || name.startsWith("com.example.agent.llm.service."));
        assertThat(context.getBeansOfType(AgentRunner.class)).hasSize(1);
        assertThat(context.getBean(AgentRunner.class)).isInstanceOf(DefaultAgentRunner.class);
        assertThat(context.getBeansOfType(DifyWorkflowClient.class)).hasSize(1);
        assertThat(context.getBeansOfType(LoginTenantResolver.class)).hasSize(1);
        assertThat(context.getBeansOfType(TenantTaskDecorator.class)).hasSize(1);
        assertThat(context.getBeansOfType(TenantLineHandler.class)).hasSize(1);
        assertThat(context.getBeansOfType(MybatisPlusInterceptor.class)).hasSize(1);
        MybatisPlusInterceptor mybatisPlusInterceptor = context.getBean(MybatisPlusInterceptor.class);
        assertThat(mybatisPlusInterceptor.getInterceptors()).hasSize(2);
        assertThat(mybatisPlusInterceptor.getInterceptors().get(0))
                .isInstanceOf(TenantWriteGuardInnerInterceptor.class);
        assertThat(mybatisPlusInterceptor.getInterceptors().get(1))
                .isInstanceOf(TenantLineInnerInterceptor.class);
        assertThat(context.getBeansOfType(TenantContextFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(SessionMaxLifetimeFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(SessionStorageExceptionFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(SessionSecurityProperties.class)).hasSize(1);
        assertThat(context.getBean(SessionSecurityProperties.class).getMaxLifetime())
                .isEqualTo(Duration.ofHours(12));
        assertThat(context.getBeansOfType(IndexResolver.class)).hasSize(1);
        assertThat(context.getBean(IndexResolver.class)).isInstanceOf(TenantUserIndexResolver.class);
        FilterRegistrationBean<?> registration = context.getBean(
                "sessionStorageExceptionFilter", FilterRegistrationBean.class
        );
        assertThat(registration.getFilter()).isInstanceOf(SessionStorageExceptionFilter.class);
        assertThat(registration.getOrder()).isEqualTo(SessionRepositoryFilter.DEFAULT_ORDER - 1);
    }

    @Test
    void shouldServeHealthThroughRealHttpServer() {
        var response = http.getForEntity("/actuator/health", String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    @Test
    void shouldMaintainLoginAndLogoutThroughRealSessionCookie() throws Exception {
        // 使用真正的 HTTP 和 CookieJar，补充 MockMvc 的 session 注入验证。
        // 全程只调用认证入口，不访问模型或 Dify。
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient client = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        assertThat(get(client, "/api/auth/me").statusCode()).isEqualTo(401);
        HttpResponse<String> csrf = get(client, "/api/auth/csrf");
        assertThat(csrf.statusCode()).isEqualTo(200);
        assertThat(csrf.headers().allValues("set-cookie"))
                .anySatisfy(cookie -> assertThat(cookie).contains("JSESSIONID=", "HttpOnly", "SameSite=Lax"));
        JsonNode beforeLogin = mapper.readTree(csrf.body());

        HttpResponse<String> login = client.send(HttpRequest.newBuilder(endpoint("/api/auth/login"))
                        .timeout(Duration.ofSeconds(5))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header(beforeLogin.path("headerName").asText(), beforeLogin.path("token").asText())
                        .POST(HttpRequest.BodyPublishers.ofString("username=alice&password="
                                + URLEncoder.encode("Alice-test-123", StandardCharsets.UTF_8)))
                        .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(login.statusCode()).isEqualTo(204);
        assertThat(login.headers().firstValue("Location")).isEmpty();

        HttpResponse<String> me = get(client, "/api/auth/me");
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(me.body()).path("callerId").asText()).isEqualTo("demo-user-1");

        JsonNode afterLogin = mapper.readTree(get(client, "/api/auth/csrf").body());
        HttpResponse<String> logout = client.send(HttpRequest.newBuilder(endpoint("/api/auth/logout"))
                        .timeout(Duration.ofSeconds(5))
                        .header(afterLogin.path("headerName").asText(), afterLogin.path("token").asText())
                        .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(logout.statusCode()).isEqualTo(204);
        assertThat(cookies.getCookieStore().getCookies())
                .noneMatch(cookie -> cookie.getName().equals("JSESSIONID"));
        assertThat(get(client, "/api/auth/me").statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(endpoint(path)).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI endpoint(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
