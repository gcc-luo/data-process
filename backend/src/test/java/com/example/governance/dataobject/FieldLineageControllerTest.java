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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
class FieldLineageControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectStore store;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM data_object_field_lineage");
        jdbc.update("DELETE FROM data_object_fields");
        jdbc.update("DELETE FROM data_object_operation_steps");
        jdbc.update("DELETE FROM data_object_drafts");
        jdbc.update("DELETE FROM data_object_operations");
        jdbc.update("DELETE FROM data_objects");
        jdbc.update("DELETE FROM object_directories");
        jdbc.update("DELETE FROM data_sources");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (8802,'血缘接口测试源','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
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
    private long registerObject(String table, String label, String... fieldNames) {
        long root = store.createDirectory("血缘接口测试目录" + table, null);
        var fields = new java.util.ArrayList<ObjectStore.Field>();
        for (int i = 0; i < fieldNames.length; i++) fields.add(new ObjectStore.Field(i + 1, fieldNames[i], "VARCHAR", null, null, "YES", "NO", null));
        return store.register(root, new ObjectStore.Identity(8802, "test", "schema_a", table, "TABLE"), label, "", fields);
    }
    private long customers() { return registerObject("customers", "客户表", "id", "phone"); }
    private long orders() { return registerObject("orders", "订单表", "id", "customer_phone"); }

    @Test void getRequiresPermissionAndReturnsEmpty() throws Exception {
        long target = customers();
        var session = login();
        mvc.perform(get("/api/data-objects/" + target + "/lineage").session(session)).andExpect(status().isForbidden());
        grant("datasource.object.read");
        mvc.perform(get("/api/data-objects/" + target + "/lineage").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.upstream.length()").value(0))
            .andExpect(jsonPath("$.downstream.length()").value(0));
    }
    @Test void putRoundtripExposesUpstreamDownstreamAndAudit() throws Exception {
        long target = customers(), source = orders();
        grant("datasource.object.read", "data.lineage.manage");
        var session = login();
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("""
                    {"fieldName":"phone","sources":[{"objectId":%d,"fieldName":"customer_phone"}]}
                    """.formatted(source)))
            .andExpect(status().isOk());
        mvc.perform(get("/api/data-objects/" + target + "/lineage").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.upstream.length()").value(1))
            .andExpect(jsonPath("$.upstream[0].targetField").value("phone"))
            .andExpect(jsonPath("$.upstream[0].sourceObjectId").value(source))
            .andExpect(jsonPath("$.upstream[0].sourceObjectName").value("订单表"))
            .andExpect(jsonPath("$.upstream[0].sourceField").value("customer_phone"))
            .andExpect(jsonPath("$.downstream.length()").value(0));
        mvc.perform(get("/api/data-objects/" + source + "/lineage").session(session))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.upstream.length()").value(0))
            .andExpect(jsonPath("$.downstream.length()").value(1))
            .andExpect(jsonPath("$.downstream[0].sourceField").value("customer_phone"))
            .andExpect(jsonPath("$.downstream[0].targetObjectId").value(target))
            .andExpect(jsonPath("$.downstream[0].targetObjectName").value("客户表"))
            .andExpect(jsonPath("$.downstream[0].targetField").value("phone"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE action='object.lineage.update' AND actor_id=10 AND object_id=" + target + " AND result='SUCCESS'", Integer.class));
    }
    @Test void putReplacesExistingSources() throws Exception {
        long target = customers(), source = orders();
        grant("datasource.object.read", "data.lineage.manage");
        var session = login();
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("""
                    {"fieldName":"phone","sources":[{"objectId":%d,"fieldName":"customer_phone"},{"objectId":%d,"fieldName":"id"}]}
                    """.formatted(source, target)))
            .andExpect(status().isOk());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage WHERE target_object_id=?", Integer.class, target));
        // 替换为空表示清除该字段全部上游
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("""
                    {"fieldName":"phone","sources":[]}
                    """))
            .andExpect(status().isOk());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage", Integer.class));
    }
    @Test void putValidatesFieldObjectAndDuplicate() throws Exception {
        long target = customers(), source = orders();
        grant("datasource.object.read", "data.lineage.manage");
        var session = login();
        // 目标字段不存在
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"ghost\",\"sources\":[]}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        // 来源对象不存在
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"phone\",\"sources\":[{\"objectId\":999999,\"fieldName\":\"id\"}]}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        // 来源字段不存在
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"phone\",\"sources\":[{\"objectId\":%d,\"fieldName\":\"ghost\"}]}".formatted(source)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        // 字段不能作为自己的上游
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"phone\",\"sources\":[{\"objectId\":%d,\"fieldName\":\"phone\"}]}".formatted(target)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        // 来源重复
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"phone\",\"sources\":[{\"objectId\":%d,\"fieldName\":\"customer_phone\"},{\"objectId\":%d,\"fieldName\":\"customer_phone\"}]}".formatted(source, source)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage", Integer.class));
    }
    @Test void putRejectsCycles() throws Exception {
        long target = customers(), source = orders();
        grant("datasource.object.read", "data.lineage.manage");
        var session = login();
        // 订单表.customer_phone ← 客户表.phone
        mvc.perform(put("/api/data-objects/" + source + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"customer_phone\",\"sources\":[{\"objectId\":%d,\"fieldName\":\"phone\"}]}".formatted(target)))
            .andExpect(status().isOk());
        // 反向再指回来形成循环：客户表.phone ← 订单表.customer_phone 应被拒绝
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"phone\",\"sources\":[{\"objectId\":%d,\"fieldName\":\"customer_phone\"}]}".formatted(source)))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("血缘关系形成循环，不能保存"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_field_lineage", Integer.class));
        // 已有的单条血缘仍可被清除
        mvc.perform(put("/api/data-objects/" + source + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"customer_phone\",\"sources\":[]}"))
            .andExpect(status().isOk());
    }
    @Test void putRequiresManagePermission() throws Exception {
        long target = customers();
        grant("datasource.object.read");
        var session = login();
        mvc.perform(put("/api/data-objects/" + target + "/lineage").session(session).with(csrf())
                .contentType("application/json").content("{\"fieldName\":\"phone\",\"sources\":[]}"))
            .andExpect(status().isForbidden());
    }
    @Test void referencedSourceObjectCannotBeDeletedUntilLineageCleared() throws Exception {
        long target = customers(), source = orders();
        jdbc.update("INSERT INTO data_object_field_lineage(source_object_id,source_field_name,target_object_id,target_field_name) VALUES (?,?,?,?)", source, "customer_phone", target, "phone");
        var error = assertThrows(IllegalStateException.class, () -> store.delete(source));
        assertTrue(error.getMessage().contains("血缘"));
        // 清理血缘后下游对象的删除不再被血缘阻断
        jdbc.update("DELETE FROM data_object_field_lineage WHERE source_object_id=?", source);
        store.delete(target);
        store.delete(source);
    }
}
