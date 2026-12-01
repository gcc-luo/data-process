package com.example.governance.serviceapi;

import com.example.governance.GovernanceApplication;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:space_mgmt_api;DB_CLOSE_DELAY=-1",
    "governance.realtime-poll-ms=3600000",
    "governance.schedule-poll-ms=3600000"
})
class SpaceManagementApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM object_service_invocations");
        jdbc.update("DELETE FROM service_space_quota_windows");
        jdbc.update("DELETE FROM service_space_grants");
        jdbc.update("DELETE FROM service_space_keys");
        jdbc.update("DELETE FROM service_spaces");
        jdbc.update("DELETE FROM object_service_routes");
        jdbc.update("DELETE FROM object_service_refs");
        jdbc.update("DELETE FROM object_service_draft_refs");
        jdbc.update("DELETE FROM object_service_versions");
        jdbc.update("DELETE FROM object_services");
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM role_permissions");
        jdbc.update("DELETE FROM users");
        jdbc.update("DELETE FROM roles");
        jdbc.update("DELETE FROM departments");

        jdbc.update("INSERT INTO departments(id,name) VALUES (10,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (10,'admin',?,10,TRUE,'v')", encoder.encode("password"));
        jdbc.update("INSERT INTO roles(id,name) VALUES (10,'role')");
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (10,10)");
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf()).param("username", "admin").param("password", "password"))
                .andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
    }

    @Test void enforcesPermissionsAndHidesKeySecretsInListsAndAudits() throws Exception {
        var session = login();
        mvc.perform(get("/api/data-service-admin/spaces").session(session)).andExpect(status().isForbidden());

        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'service.space.read'),(10,'service.space.create'),(10,'service.space.update'),"
                + "(10,'service.space.disable'),(10,'service.space.manage_key'),(10,'service.space.manage_grant'),(10,'service.space.read_usage')");

        var spaceRes = mvc.perform(post("/api/data-service-admin/spaces").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"华东合作方\",\"contactName\":\"王五\",\"contactInfo\":\"w@test\"}"))
                .andExpect(status().isCreated()).andReturn();
        long spaceId = mapper.readTree(spaceRes.getResponse().getContentAsString()).get("id").asLong();
        mvc.perform(delete("/api/data-service-admin/spaces/" + spaceId).session(session).with(csrf())).andExpect(status().isForbidden());

        var keyRes = mvc.perform(post("/api/data-service-admin/spaces/" + spaceId + "/keys").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"生产密钥\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.token").isString())
                .andReturn();
        String token = mapper.readTree(keyRes.getResponse().getContentAsString()).get("token").asText();
        long keyId = mapper.readTree(keyRes.getResponse().getContentAsString()).get("id").asLong();

        mvc.perform(get("/api/data-service-admin/spaces/" + spaceId + "/keys").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].token").doesNotExist())
                .andExpect(jsonPath("$[0].tokenHash").doesNotExist())
                .andExpect(jsonPath("$[0].enabled").value(true));

        mvc.perform(post("/api/data-service-admin/spaces/" + spaceId + "/keys/" + keyId + "/disable").session(session).with(csrf()))
                .andExpect(status().isNoContent());

        String auditMessages = String.join("|", jdbc.queryForList("SELECT message FROM audit_events", String.class));
        assertFalse(auditMessages.contains(token));
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES (10,'service.space.delete')");
        mvc.perform(delete("/api/data-service-admin/spaces/" + spaceId).session(session).with(csrf())).andExpect(status().isConflict());
        mvc.perform(post("/api/data-service-admin/spaces/" + spaceId + "/disable").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/data-service-admin/spaces/" + spaceId).session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get("/api/data-service-admin/spaces/" + spaceId).session(session)).andExpect(status().isBadRequest());
    }
}
