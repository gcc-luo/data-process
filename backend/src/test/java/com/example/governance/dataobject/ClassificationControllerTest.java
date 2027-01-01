package com.example.governance.dataobject;

import com.example.governance.GovernanceApplication;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
class ClassificationControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectStore store;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM data_object_fields");
        jdbc.update("DELETE FROM data_objects");
        jdbc.update("DELETE FROM object_directories");
        jdbc.update("DELETE FROM data_sources");
        jdbc.update("DELETE FROM user_roles"); jdbc.update("DELETE FROM role_permissions");
        jdbc.update("DELETE FROM users"); jdbc.update("DELETE FROM roles"); jdbc.update("DELETE FROM departments");
        jdbc.update("INSERT INTO departments(id,name) VALUES (10,'test')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) VALUES (10,'manager',?,10,TRUE,'version')", encoder.encode("password"));
        jdbc.update("INSERT INTO roles(id,name) VALUES (10,'manager')");
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (10,10)");
    }
    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf()).param("username", "manager").param("password", "password"))
            .andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
    }
    private void grant(String... permissions) {
        for (String permission : permissions) jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES (10,?)", permission);
    }
    private long registerObject() {
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (8801,'分级接口测试源','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
        long root = store.createDirectory("分级接口测试目录", null);
        var fields = List.of(
            new ObjectStore.Field(1, "id", "INT", null, null, "NO", "YES", null),
            new ObjectStore.Field(2, "phone", "VARCHAR", null, null, "YES", "NO", null),
            new ObjectStore.Field(3, "user_name", "VARCHAR", null, null, "YES", "NO", null));
        return store.register(root, new ObjectStore.Identity(8801, "test", "schema_a", "customers", "TABLE"), "客户分级接口", "", fields);
    }

    @Test void getReturnsEmptyListAndRequiresPermission() throws Exception {
        long objectId = registerObject();
        var session = login();
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session)).andExpect(status().isForbidden());
        grant("datasource.object.read");
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void putRoundtripPersistsAndWritesAudit() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"CONFIDENTIAL","strategy":"MASK"}]
                    """)).andExpect(status().isOk());
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].fieldName").value("phone"))
            .andExpect(jsonPath("$[0].level").value("CONFIDENTIAL"))
            .andExpect(jsonPath("$[0].strategy").value("MASK"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='object.classification.update' AND actor_id=10 AND object_id=" + objectId, Integer.class));
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"INTERNAL","strategy":"PARTIAL"},{"fieldName":"user_name","level":"PUBLIC","strategy":"NONE"}]
                    """)).andExpect(status().isOk());
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].level").value("INTERNAL"))
            .andExpect(jsonPath("$[0].strategy").value("PARTIAL"));
    }
    @Test void putFollowResolvesToDefaultStrategyForLevel() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        // 跟随级别（UI 哨兵值 FOLLOW）：机密→MASK、内部→PARTIAL、公开→NONE，落库为具体策略，FOLLOW 不持久化
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"CONFIDENTIAL","strategy":"FOLLOW"},{"fieldName":"id","level":"INTERNAL","strategy":"FOLLOW"},{"fieldName":"user_name","level":"PUBLIC","strategy":"FOLLOW"}]
                    """)).andExpect(status().isOk());
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[?(@.fieldName=='phone')].level").value("CONFIDENTIAL"))
            .andExpect(jsonPath("$[?(@.fieldName=='phone')].strategy").value("MASK"))
            .andExpect(jsonPath("$[?(@.fieldName=='id')].level").value("INTERNAL"))
            .andExpect(jsonPath("$[?(@.fieldName=='id')].strategy").value("PARTIAL"));
        assertEquals("NONE", jdbc.queryForObject("SELECT masking_strategy FROM data_object_fields WHERE object_id=" + objectId + " AND field_name='user_name'", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_fields WHERE object_id=" + objectId + " AND masking_strategy='FOLLOW'", Integer.class), "FOLLOW 不得作为存储值落库");
    }
    @Test void putRequiresManagePermission() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read");
        var session = login();
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"CONFIDENTIAL","strategy":"MASK"}]
                    """)).andExpect(status().isForbidden());
    }
    @Test void putRejectsInvalidLevel() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"XX","strategy":"MASK"}]
                    """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"CONFIDENTIAL","strategy":"XX"}]
                    """)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void putRejectsUnknownFieldName() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"ghost_field","level":"INTERNAL","strategy":"HASH"}]
                    """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
    @Test void autoDetectReturnsRecommendationsWithoutPersisting() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        mvc.perform(post("/api/data-objects/" + objectId + "/classifications/auto-detect").session(session).with(csrf()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[?(@.fieldName=='phone')].level").value("CONFIDENTIAL"))
            .andExpect(jsonPath("$[?(@.fieldName=='phone')].strategy").value("MASK"))
            .andExpect(jsonPath("$[?(@.fieldName=='id')].level").value("PUBLIC"))
            .andExpect(jsonPath("$[?(@.fieldName=='id')].strategy").value("NONE"))
            .andExpect(jsonPath("$[?(@.fieldName=='user_name')].level").value("PUBLIC"));
        mvc.perform(get("/api/data-objects/" + objectId + "/classifications").session(session))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
}
