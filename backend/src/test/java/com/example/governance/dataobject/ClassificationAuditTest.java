package com.example.governance.dataobject;

import com.example.governance.GovernanceApplication;
import java.util.List;
import java.util.Map;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Task 8 回归：分级变更必须落审计（操作人、对象、字段、旧值 → 新值），失败路径也要留痕。
 */
@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
class ClassificationAuditTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectStore store;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM object_service_refs"); jdbc.update("DELETE FROM object_service_draft_refs");
        jdbc.update("DELETE FROM data_object_operation_steps"); jdbc.update("DELETE FROM data_object_drafts"); jdbc.update("DELETE FROM data_object_operations");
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
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (8801,'分级审计测试源','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
        long root = store.createDirectory("分级审计测试目录", null);
        var fields = List.of(
            new ObjectStore.Field(1, "id", "INT", null, null, "NO", "YES", null),
            new ObjectStore.Field(2, "phone", "VARCHAR", null, null, "YES", "NO", null));
        return store.register(root, new ObjectStore.Identity(8801, "test", "schema_a", "customers_audit", "TABLE"), "客户分级审计", "", fields);
    }
    private List<Map<String, Object>> auditRows(long objectId) {
        return jdbc.queryForList("SELECT actor_id,action,object_type,object_id,result,message FROM audit_events WHERE object_id=" + objectId + " ORDER BY id");
    }

    @Test void putWritesAuditWithOperatorObjectFieldAndOldNewValues() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        // 第一次 PUT：phone 未分级 → CONFIDENTIAL/MASK
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"CONFIDENTIAL","strategy":"MASK"}]
                    """)).andExpect(status().isOk());
        var rows = auditRows(objectId);
        assertEquals(1, rows.size());
        var row = rows.get(0);
        assertEquals(10L, ((Number) row.get("ACTOR_ID")).longValue(), "操作人应记录为当前登录用户");
        assertEquals("object.classification.update", row.get("ACTION"));
        assertEquals("data_object", row.get("OBJECT_TYPE"));
        assertEquals("SUCCESS", row.get("RESULT"));
        assertEquals(String.valueOf(objectId), row.get("OBJECT_ID"));
        String message = (String) row.get("MESSAGE");
        assertTrue(message.contains("phone"), "审计明细应包含字段名");
        assertTrue(message.contains("未分级 → CONFIDENTIAL/MASK"), "审计明细应包含旧值→新值，实际：" + message);
        // 第二次 PUT：phone CONFIDENTIAL/MASK → INTERNAL/PARTIAL，变更明细记录旧值
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"INTERNAL","strategy":"PARTIAL"}]
                    """)).andExpect(status().isOk());
        rows = auditRows(objectId);
        assertEquals(2, rows.size());
        String second = (String) rows.get(1).get("MESSAGE");
        assertTrue(second.contains("phone：CONFIDENTIAL/MASK → INTERNAL/PARTIAL"), "第二次变更应记录旧值→新值，实际：" + second);
    }

    @Test void failedPutWritesFailureAuditAndPersistsNothing() throws Exception {
        long objectId = registerObject();
        grant("datasource.object.read", "data.classification.manage");
        var session = login();
        mvc.perform(put("/api/data-objects/" + objectId + "/classifications").session(session).with(csrf())
                .contentType("application/json").content("""
                    [{"fieldName":"phone","level":"XX","strategy":"MASK"}]
                    """)).andExpect(status().isBadRequest());
        var rows = auditRows(objectId);
        assertEquals(1, rows.size());
        assertEquals("FAILURE", rows.get(0).get("RESULT"));
        assertEquals("object.classification.update", rows.get(0).get("ACTION"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_fields WHERE object_id=" + objectId + " AND classification_level='CONFIDENTIAL'", Integer.class), "失败请求不得落任何分级配置");
    }

    @Test void auditDisplayLabelsCoverClassificationAction() {
        assertEquals("配置字段分级", com.example.governance.security.AuditCatalog.actionLabel("object.classification.update"));
        assertEquals("数据对象", com.example.governance.security.AuditCatalog.objectTypeLabel("data_object"));
    }
}
