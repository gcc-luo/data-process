package com.example.governance.serviceapi;

import com.example.governance.GovernanceApplication;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.driver.ConnectionFactory;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:external_object_svc;DB_CLOSE_DELAY=-1",
    "governance.realtime-poll-ms=3600000",
    "governance.schedule-poll-ms=3600000"
})
class ExternalObjectServiceApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired DataSourceStore sources;
    @Autowired ObjectStore objects;
    @Autowired ObjectMetadata metadata;
    @MockitoBean ConnectionFactory connectionFactory;

    private DriverManagerDataSource bizDb;
    private long sourceId;
    private long objectId;

    @BeforeEach void setup() throws Exception {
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
        jdbc.update("DELETE FROM service_source_credentials");
        jdbc.update("DELETE FROM data_object_fields");
        jdbc.update("DELETE FROM data_objects");
        jdbc.update("DELETE FROM object_directories");
        jdbc.update("DELETE FROM data_sources");
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM role_permissions");
        jdbc.update("DELETE FROM users");
        jdbc.update("DELETE FROM roles");
        jdbc.update("DELETE FROM departments");

        jdbc.update("INSERT INTO departments(id,name) VALUES (10,'dept')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (10,'admin',?,10,TRUE,'v')", encoder.encode("password"));
        jdbc.update("INSERT INTO roles(id,name) VALUES (10,'admin')");
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (10,10)");
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'datasource.source.read'),(10,'datasource.object.read'),(10,'datasource.object.preview'),"
                + "(10,'service.definition.read'),(10,'service.definition.create'),(10,'service.definition.update'),"
                + "(10,'service.definition.debug'),(10,'service.definition.publish'),(10,'service.definition.offline'),"
                + "(10,'service.space.read'),(10,'service.space.create'),(10,'service.space.update'),"
                + "(10,'service.space.disable'),(10,'service.space.manage_key'),(10,'service.space.manage_grant'),"
                + "(10,'service.space.read_usage'),(10,'service.credential.manage')");

        bizDb = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var bizJdbc = new JdbcTemplate(bizDb);
        bizJdbc.execute("CREATE SCHEMA \"crm\"");
        bizJdbc.execute("CREATE TABLE \"crm\".\"customer\" (\"customer_id\" VARCHAR(64), \"customer_name\" VARCHAR(64), \"phone\" VARCHAR(64))");
        bizJdbc.update("INSERT INTO \"crm\".\"customer\" VALUES ('1001','张三','13800000001'),('1002','李四','13800000002')");
        when(connectionFactory.open(any(), anyString())).thenAnswer(inv -> bizDb.getConnection());

        String catalog;
        try (var conn = bizDb.getConnection()) { catalog = conn.getCatalog(); }
        sourceId = sources.create(new DataSourceDefinition("pg", "POSTGRESQL:16", "localhost", 5432, catalog, "writer"), "secret");
        long dirId = objects.createDirectory("客户域", null);
        var identity = new ObjectStore.Identity(sourceId, catalog, "crm", "customer", "TABLE");
        List<ObjectStore.Field> fields;
        try (var conn = bizDb.getConnection()) {
            fields = metadata.columns(conn, identity).stream()
                    .map(c -> new ObjectStore.Field(c.ordinal(), c.name(), c.type(), c.length(), c.scale(), c.nullable(), c.primaryKey(), c.remarks()))
                    .toList();
        }
        objectId = objects.register(dirId, identity, "客户", "", fields);
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf()).param("username", "admin").param("password", "password"))
                .andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
    }

    @Test void fullGetAndPostLifecycleIsolationQuotaAndFailClosedChecks() throws Exception {
        var session = login();

        // 1. Configure and attest dedicated read-only credential
        mvc.perform(put("/api/data-service-admin/sources/" + sourceId + "/credential").session(session).with(csrf())
                .contentType("application/json").content("{\"username\":\"ro_reader\",\"password\":\"ro_pass\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/data-service-admin/sources/" + sourceId + "/credential").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attested").value(false))
                .andExpect(jsonPath("$.password").doesNotExist());
        mvc.perform(post("/api/data-service-admin/sources/" + sourceId + "/credential/attest").session(session).with(csrf())
                .contentType("application/json").content("{\"revision\":1}"))
                .andExpect(status().isNoContent());

        // 2. Create GET object service and verify object deletion is now blocked
        String getDraftBody = """
            {
              "name":"客户信息查询",
              "description":"只返回姓名",
              "method":"GET",
              "path":"crm/customer",
              "mode":"OBJECT",
              "sourceId":%d,
              "objectIds":[%d],
              "outputFields":["customer_id","customer_name"],
              "parameters":[{"name":"customerId","type":"STRING","required":true}],
              "conditions":[{"field":"customer_id","operator":"EQ","parameter":"customerId"}],
              "sort":[{"field":"customer_id","direction":"ASC"}],
              "sql":null,
              "maxPageSize":50
            }
            """.formatted(sourceId, objectId);
        var created = mvc.perform(post("/api/data-service-admin/services").session(session).with(csrf())
                .contentType("application/json").content(getDraftBody))
                .andExpect(status().isCreated()).andReturn();
        long serviceId = mapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();

        assertThrows(IllegalStateException.class, () -> objects.delete(objectId));

        // 3. Draft debug works before publish
        mvc.perform(post("/api/data-service-admin/services/" + serviceId + "/debug").session(session).with(csrf())
                .contentType("application/json").content("{\"revision\":1,\"params\":{\"customerId\":\"1001\"},\"page\":1,\"size\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].customer_name").value("张三"))
                .andExpect(jsonPath("$.data[0].phone").doesNotExist());

        // 4. Publish service v1
        mvc.perform(post("/api/data-service-admin/services/" + serviceId + "/publish").session(session).with(csrf())
                .contentType("application/json").content("{\"revision\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // 5. Create two spaces & keys, grant only Space A (limit 2/min)
        long spaceA = mapper.readTree(mvc.perform(post("/api/data-service-admin/spaces").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"空间A\"}")).andReturn().getResponse().getContentAsString()).get("id").asLong();
        long spaceB = mapper.readTree(mvc.perform(post("/api/data-service-admin/spaces").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"空间B\"}")).andReturn().getResponse().getContentAsString()).get("id").asLong();
        var keyARes = mapper.readTree(mvc.perform(post("/api/data-service-admin/spaces/" + spaceA + "/keys").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"k1\"}")).andReturn().getResponse().getContentAsString());
        String tokenA1 = keyARes.get("token").asText();
        long keyA1Id = keyARes.get("id").asLong();
        String tokenB = mapper.readTree(mvc.perform(post("/api/data-service-admin/spaces/" + spaceB + "/keys").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"kb\"}")).andReturn().getResponse().getContentAsString()).get("token").asText();

        mvc.perform(put("/api/data-service-admin/spaces/" + spaceA + "/services/" + serviceId).session(session).with(csrf())
                .contentType("application/json").content("{\"limitPerMinute\":2}"))
                .andExpect(status().isNoContent());

        // 6. Auth / isolation / method / parameter validation checks on /api/data-service/**
        mvc.perform(get("/api/data-service/crm/customer")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(get("/api/data-service/crm/customer?customerId=1001").header("Authorization", "Bearer " + tokenB))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post("/api/data-service/crm/customer").header("Authorization", "Bearer " + tokenA1)
                .contentType("application/json").content("{\"customerId\":\"1001\"}"))
                .andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        // Valid GET call succeeds and hides phone
        mvc.perform(get("/api/data-service/crm/customer?customerId=1001").header("Authorization", "Bearer " + tokenA1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].customer_id").value("1001"))
                .andExpect(jsonPath("$.data[0].phone").doesNotExist())
                .andExpect(jsonPath("$.page.total").value(1))
                .andExpect(jsonPath("$.requestId").isString());

        // Duplicate GET parameter rejected with 400 (consumes 2nd permit of 2/min)
        mvc.perform(get("/api/data-service/crm/customer?customerId=1001&customerId=1002").header("Authorization", "Bearer " + tokenA1))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETERS"));

        // 3rd call hits 429 rate limit
        mvc.perform(get("/api/data-service/crm/customer?customerId=1001").header("Authorization", "Bearer " + tokenA1))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));

        // Raise limit to 20, edit draft to POST without publishing -> published GET still works; then republish as POST
        mvc.perform(put("/api/data-service-admin/spaces/" + spaceA + "/services/" + serviceId).session(session).with(csrf())
                .contentType("application/json").content("{\"limitPerMinute\":20}"))
                .andExpect(status().isNoContent());

        String postDraft = """
            {
              "revision":1,
              "definition":{
                "name":"客户信息POST",
                "description":"v2",
                "method":"POST",
                "path":"crm/customer",
                "mode":"OBJECT",
                "sourceId":%d,
                "objectIds":[%d],
                "outputFields":["customer_id"],
                "parameters":[{"name":"customerId","type":"STRING","required":true}],
                "conditions":[{"field":"customer_id","operator":"EQ","parameter":"customerId"}],
                "sort":[],
                "sql":null,
                "maxPageSize":50
              }
            }
            """.formatted(sourceId, objectId);
        mvc.perform(put("/api/data-service-admin/services/" + serviceId + "/draft").session(session).with(csrf())
                .contentType("application/json").content(postDraft))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));

        // Published v1 GET still serves customer_name
        mvc.perform(get("/api/data-service/crm/customer?customerId=1001").header("Authorization", "Bearer " + tokenA1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].customer_name").value("张三"));

        // Publish v2 -> now POST works and duplicate JSON key is rejected
        mvc.perform(post("/api/data-service-admin/services/" + serviceId + "/publish").session(session).with(csrf())
                .contentType("application/json").content("{\"revision\":2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));

        mvc.perform(post("/api/data-service/crm/customer").header("Authorization", "Bearer " + tokenA1)
                .contentType("application/json").content("{\"customerId\":\"1002\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].customer_id").value("1002"))
                .andExpect(jsonPath("$.data[0].customer_name").doesNotExist());

        mvc.perform(post("/api/data-service/crm/customer").header("Authorization", "Bearer " + tokenA1)
                .contentType("application/json").content("{\"customerId\":\"1001\",\"customerId\":\"1002\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETERS"));

        // Rotate key & offline service
        String tokenA2 = mapper.readTree(mvc.perform(post("/api/data-service-admin/spaces/" + spaceA + "/keys").session(session).with(csrf())
                .contentType("application/json").content("{\"name\":\"k2\"}")).andReturn().getResponse().getContentAsString()).get("token").asText();
        mvc.perform(post("/api/data-service-admin/spaces/" + spaceA + "/keys/" + keyA1Id + "/disable").session(session).with(csrf()))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/data-service/crm/customer").header("Authorization", "Bearer " + tokenA1)
                .contentType("application/json").content("{\"customerId\":\"1002\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/data-service/crm/customer").header("Authorization", "Bearer " + tokenA2)
                .contentType("application/json").content("{\"customerId\":\"1002\"}"))
                .andExpect(status().isOk());

        mvc.perform(post("/api/data-service-admin/services/" + serviceId + "/offline").session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/data-service/crm/customer").header("Authorization", "Bearer " + tokenA2)
                .contentType("application/json").content("{\"customerId\":\"1002\"}"))
                .andExpect(status().isNotFound());
    }
}
