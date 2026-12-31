package com.example.governance.agent;

import com.example.governance.GovernanceApplication;
import com.example.governance.agent.runtime.DynamicChatModelFactory;
import com.example.governance.agent.session.AgentPendingActionStore;
import com.example.governance.agent.session.AgentRunStore;
import com.example.governance.agent.session.AgentSessionModels;
import com.example.governance.agent.session.AgentSessionModels.AgentPendingAction;
import com.example.governance.agent.session.AgentSessionModels.AgentRun;
import com.example.governance.agent.session.AgentSessionStore;
import com.example.governance.agent.spi.AgentRunContext;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.spi.RiskLevel;
import com.example.governance.agent.spi.ToolResult;
import com.example.governance.security.PermissionCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import reactor.core.publisher.Flux;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = {GovernanceApplication.class, AgentSessionControllerTest.ExtraToolsConfig.class})
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:agent-ctrl-test;DB_CLOSE_DELAY=-1",
        "governance.agent.upload-dir=${java.io.tmpdir}/agent-ctrl-test-uploads"
})
class AgentSessionControllerTest {

    private static final long USER_A = 101L;
    private static final long USER_B = 102L;
    private static final long USER_NO_PERM = 103L;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper objectMapper;
    @Autowired AgentSessionStore sessionStore;
    @Autowired AgentRunStore runStore;
    @Autowired AgentPendingActionStore pendingActionStore;
    @MockitoBean DynamicChatModelFactory modelFactory;

    @TestConfiguration
    static class ExtraToolsConfig {
        @Bean
        PlatformAgentTool restrictedTestTool() {
            return new PlatformAgentTool() {
                @Override public String name() { return "test.restricted_action"; }
                @Override public String domain() { return "core"; }
                @Override public String description() { return "受限测试工具"; }
                @Override public String inputSchemaJson() { return "{\"type\":\"object\",\"properties\":{}}"; }
                @Override public Set<String> requiredPermissions() { return Set.of("agent.copilot.use", "datasource.source.delete"); }
                @Override public RiskLevel riskLevel() { return RiskLevel.HIGH_RISK; }
                @Override public ToolResult execute(JsonNode args, AgentRunContext ctx) {
                    return ToolResult.ok("restricted executed", Map.of("ok", true));
                }
            };
        }
    }

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM agent_attachments");
        jdbc.update("DELETE FROM agent_pending_actions");
        jdbc.update("DELETE FROM agent_messages");
        jdbc.update("DELETE FROM agent_runs");
        jdbc.update("DELETE FROM agent_sessions");
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM role_permissions");
        jdbc.update("DELETE FROM users");
        jdbc.update("DELETE FROM roles");
        jdbc.update("DELETE FROM departments");

        jdbc.update("INSERT INTO departments(id,name) VALUES (10,'测试部门')");
        String hash = encoder.encode("password");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES "
                + "(?,?,?,10,TRUE,'v1'),(?,?,?,10,TRUE,'v2'),(?,?,?,10,TRUE,'v3')",
                USER_A, "alice", hash,
                USER_B, "bob", hash,
                USER_NO_PERM, "charlie", hash);

        jdbc.update("INSERT INTO roles(id,name) VALUES (10,'copilot_user'),(11,'no_copilot'),(12,'copilot_admin')");
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'agent.copilot.use'),"
                + "(12,'agent.copilot.use'),"
                + "(12,'datasource.source.delete')");
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (?,10),(?,10),(?,11)",
                USER_A, USER_B, USER_NO_PERM);

        ChatModel stubModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("你好，这是测试回复。"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("你好，这是测试回复。")))));
            }
        };
        when(modelFactory.resolveChatModel(any())).thenReturn(stubModel);
        when(modelFactory.resolveMaxContextTokens(any())).thenReturn(16384);
    }

    private MockHttpSession login(String username) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login")
                        .with(csrf())
                        .param("username", username)
                        .param("password", "password"))
                .andExpect(status().isNoContent())
                .andReturn()
                .getRequest()
                .getSession(false);
    }

    @Test
    void permissionCatalogRegistersAgentCopilotPermissionAndRoutes() {
        assertTrue(PermissionCatalog.codes().contains("agent.copilot.use"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/agent"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.GET, "/api/agent/tools"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/agent/sessions"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.PATCH, "/api/agent/sessions/1"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.DELETE, "/api/agent/sessions/1"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/agent/attachments"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/agent/sessions/1/chat/stream"));
        assertEquals("agent.copilot.use", PermissionCatalog.permissionFor(HttpMethod.POST, "/api/agent/pending-actions/9/decision"));
    }

    @Test
    void unauthenticatedAccessReturns401() throws Exception {
        mvc.perform(get("/api/agent/sessions"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void authenticatedWithoutPermissionReturns403() throws Exception {
        MockHttpSession session = login("charlie");
        mvc.perform(get("/api/agent/sessions").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/agent/tools").session(session))
                .andExpect(status().isForbidden());
        MockMultipartFile file = new MockMultipartFile(
                "file", "sample.csv", "text/csv", "a,b\n1,2\n".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/agent/attachments").file(file).session(session).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void authorizedUserCompletesSessionCrud() throws Exception {
        MockHttpSession alice = login("alice");

        MvcResult createRes = mvc.perform(post("/api/agent/sessions")
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"初始会话\",\"context\":{\"activePage\":\"sources\"}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.title").value("初始会话"))
                .andReturn();
        long sessionId = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asLong();

        mvc.perform(get("/api/agent/sessions").session(alice).param("keyword", "初始").param("page", "1").param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(sessionId));

        mvc.perform(patch("/api/agent/sessions/" + sessionId)
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"已重命名\",\"pinned\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("已重命名"))
                .andExpect(jsonPath("$.pinned").value(true));

        mvc.perform(get("/api/agent/sessions/" + sessionId + "/messages")
                        .session(alice)
                        .param("limit", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        mvc.perform(delete("/api/agent/sessions/" + sessionId)
                        .session(alice)
                        .with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/agent/sessions").session(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void crossUserSessionAccessReturns404() throws Exception {
        MockHttpSession alice = login("alice");
        MockHttpSession bob = login("bob");

        MvcResult createRes = mvc.perform(post("/api/agent/sessions")
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Alice私密会话\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long aliceSessionId = objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asLong();

        mvc.perform(get("/api/agent/sessions/" + aliceSessionId + "/messages").session(bob))
                .andExpect(status().isNotFound());

        mvc.perform(patch("/api/agent/sessions/" + aliceSessionId)
                        .session(bob)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"窃取\"}"))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/agent/sessions/" + aliceSessionId)
                        .session(bob)
                        .with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void toolsEndpointFiltersByUserPermissions() throws Exception {
        MockHttpSession alice = login("alice");
        mvc.perform(get("/api/agent/tools").session(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name").value(hasItem("file.inspect_excel")))
                .andExpect(jsonPath("$[*].name").value(not(hasItem("test.restricted_action"))));

        // Elevate alice to copilot_admin role with datasource.source.delete
        jdbc.update("DELETE FROM user_roles WHERE user_id=?", USER_A);
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (?,12)", USER_A);
        MockHttpSession aliceAdmin = login("alice");
        mvc.perform(get("/api/agent/tools").session(aliceAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name").value(hasItem("test.restricted_action")));
    }

    @Test
    void cancelRunAllowsOwnerAndReturns404ForOtherUser() throws Exception {
        var session = sessionStore.create(USER_A, "取消会话", null, null);
        AgentRun run = runStore.create(session.id(), USER_A);

        MockHttpSession bob = login("bob");
        mvc.perform(post("/api/agent/runs/" + run.id() + "/cancel").session(bob).with(csrf()))
                .andExpect(status().isNotFound());

        MockHttpSession alice = login("alice");
        mvc.perform(post("/api/agent/runs/" + run.id() + "/cancel").session(alice).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelled").value(true));

        assertEquals(AgentSessionModels.RUN_CANCELLED, runStore.findById(run.id(), USER_A).orElseThrow().status());
    }

    @Test
    void chatStreamEmitsSseEventsAndRejectsCrossUser() throws Exception {
        var session = sessionStore.create(USER_A, "流式会话", null, null);
        MockHttpSession bob = login("bob");
        mvc.perform(post("/api/agent/sessions/" + session.id() + "/chat/stream")
                        .session(bob)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"偷看\"}"))
                .andExpect(status().isNotFound());

        MockHttpSession alice = login("alice");
        MvcResult asyncResult = mvc.perform(post("/api/agent/sessions/" + session.id() + "/chat/stream")
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\",\"pageContext\":{\"activePage\":\"sources\"}}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        asyncResult.getAsyncResult(10_000L);

        mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:run_started")))
                .andExpect(content().string(containsString("event:run_completed")));
    }

    @Test
    void pendingActionDecisionStreamsRejectValidatesStatusAndIsolatesUsers() throws Exception {
        var session = sessionStore.create(USER_A, "审批会话", null, null);
        AgentRun run = runStore.create(session.id(), USER_A);
        runStore.markStatus(run.id(), USER_A, AgentSessionModels.RUN_WAITING_CONFIRM, null);
        AgentPendingAction action = pendingActionStore.create(
                run.id(), session.id(), USER_A, "test.restricted_action", "HIGH_RISK",
                "{}", "{\"title\":\"确认\"}", Instant.now().plusSeconds(300));

        // Cross-user returns 404
        MockHttpSession bob = login("bob");
        mvc.perform(post("/api/agent/pending-actions/" + action.id() + "/decision")
                        .session(bob)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isNotFound());

        // Invalid decision returns 400
        MockHttpSession alice = login("alice");
        mvc.perform(post("/api/agent/pending-actions/" + action.id() + "/decision")
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"MAYBE\"}"))
                .andExpect(status().isBadRequest());

        // Reject streams SSE events and finishes
        MvcResult asyncResult = mvc.perform(post("/api/agent/pending-actions/" + action.id() + "/decision")
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECT\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        asyncResult.getAsyncResult(10_000L);

        mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(containsString("event:run_completed")));

        // Duplicate decision returns 409
        mvc.perform(post("/api/agent/pending-actions/" + action.id() + "/decision")
                        .session(alice)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"decision\":\"REJECT\"}"))
                .andExpect(status().isConflict());
    }
}
