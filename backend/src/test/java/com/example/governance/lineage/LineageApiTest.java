package com.example.governance.lineage;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.governance.GovernanceApplication;
import com.example.governance.dataobject.ObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** 血缘接口：权限、参数校验、404 与报文结构。 */
@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
class LineageApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectStore store;
    private long orderObjectId;
    private long customerObjectId;
    private long taskId;

    @BeforeEach void setup() {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM task_field_lineage");
        jdbc.update("DELETE FROM processing_task_versions");
        jdbc.update("DELETE FROM processing_tasks");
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

        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (8801,'血缘接口源','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
        long dir = store.createDirectory("血缘接口目录", null);
        orderObjectId = store.register(dir, new ObjectStore.Identity(8801, "", "", "e2e_orders", "TABLE"), "E2E 订单表", "",
                List.of(new ObjectStore.Field(1, "order_id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "customer_phone", "VARCHAR", 32, null, "YES", "NO", null)));
        customerObjectId = store.register(dir, new ObjectStore.Identity(8801, "", "", "e2e_customers", "TABLE"), "E2E 客户表", "",
                List.of(new ObjectStore.Field(1, "id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "phone", "VARCHAR", 32, null, "YES", "NO", null)));
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (8802,'客户信息同步','ORCH',1)");
        taskId = 8802;
        insertEdge("e2e_orders", "order_id", "e2e_customers", "id", "DIRECT", "order_id → id", true);
        insertEdge("e2e_orders", "customer_phone", "e2e_customers", "phone", "RENAME", "customer_phone → phone", true);
    }

    private void insertEdge(String fromTable, String fromField, String toTable, String toField, String kind, String detail, boolean resolved) {
        jdbc.update("INSERT INTO task_field_lineage(task_id,task_version,source_source_id,source_schema,source_table,source_field," +
                        "target_source_id,target_schema,target_table,target_field,transform_kind,detail,resolved) VALUES (?,1,8801,'',?,?,8801,'',?,?,?,?,?)",
                taskId, fromTable, fromField, toTable, toField, kind, detail, resolved);
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login").with(csrf()).param("username", "manager").param("password", "password"))
                .andExpect(status().isNoContent()).andReturn().getRequest().getSession(false);
    }

    private void grant(String... permissions) {
        for (String permission : permissions) jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES (10,?)", permission);
    }

    @Test void requiresAuthentication() throws Exception {
        mvc.perform(get("/api/lineage/objects")).andExpect(status().isUnauthorized());
    }

    @Test void forbidsWithoutLineagePermission() throws Exception {
        var session = login();
        grant("datasource.object.read");
        mvc.perform(get("/api/lineage/objects").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/lineage/graph?objectId=" + customerObjectId).session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/lineage/tasks/" + taskId).session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/lineage/impact?objectId=" + customerObjectId).session(session)).andExpect(status().isForbidden());
    }

    @Test void graphReturnsNodesAndEdgesForTheCentre() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/graph?objectId=" + customerObjectId + "&level=field&depth=1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.center").value("8801::e2e_customers"))
                .andExpect(jsonPath("$.level").value("field"))
                .andExpect(jsonPath("$.nodes.length()").value(2))
                .andExpect(jsonPath("$.edges.length()").value(2))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.nodes[?(@.table=='e2e_customers')].hops").value(0))
                .andExpect(jsonPath("$.nodes[?(@.table=='e2e_orders')].registered").value(true))
                .andExpect(jsonPath("$.edges[?(@.fromField=='customer_phone')].toField").value("phone"));
    }

    @Test void graphTableLevelMergesAndOmitsFields() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/graph?objectId=" + orderObjectId + "&level=table&depth=all").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.edges.length()").value(1))
                .andExpect(jsonPath("$.edges[0].fieldCount").value(2))
                .andExpect(jsonPath("$.edges[0].kinds.RENAME").value(1))
                .andExpect(jsonPath("$.nodes[0].fields.length()").value(0));
    }

    @Test void graphRejectsBadLevelAndDepth() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/graph?objectId=" + orderObjectId + "&level=bad").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        mvc.perform(get("/api/lineage/graph?objectId=" + orderObjectId + "&depth=0").session(session))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/lineage/graph?objectId=" + orderObjectId + "&depth=abc").session(session))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/lineage/graph?objectId=" + orderObjectId + "&depth=61").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test void unknownObjectOrTaskIs404() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/graph?objectId=999999").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/api/lineage/objects/999999/fields/id").session(session)).andExpect(status().isNotFound());
        mvc.perform(get("/api/lineage/tasks/999999").session(session)).andExpect(status().isNotFound());
    }

    @Test void fieldDetailSupportsBothDepths() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/objects/" + customerObjectId + "/fields/phone?depth=1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.field").value("phone"))
                .andExpect(jsonPath("$.type").value("VARCHAR"))
                .andExpect(jsonPath("$.maxDepth").value(1))
                .andExpect(jsonPath("$.upstream.length()").value(1))
                .andExpect(jsonPath("$.upstream[0].counterpartField").value("customer_phone"))
                .andExpect(jsonPath("$.upstream[0].node.name").value("E2E 订单表"))
                .andExpect(jsonPath("$.stoppedByUnresolved").value(false));
        mvc.perform(get("/api/lineage/objects/" + customerObjectId + "/fields/phone?depth=all").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.upstream.length()").value(1));
        mvc.perform(get("/api/lineage/objects/" + customerObjectId + "/fields/phone?depth=2").session(session))
                .andExpect(status().isBadRequest());
    }

    @Test void objectsListIsFilterableAndCapped() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/objects").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].linked").value(true));
        mvc.perform(get("/api/lineage/objects?keyword=客户").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("E2E 客户表"))
                .andExpect(jsonPath("$[0].upstreamObjectCount").value(1))
                .andExpect(jsonPath("$[0].fieldCount").value(2));
        mvc.perform(get("/api/lineage/objects?limit=1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test void taskViewListsGroupedEdges() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/tasks/" + taskId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(taskId))
                .andExpect(jsonPath("$.taskName").value("客户信息同步"))
                .andExpect(jsonPath("$.taskVersion").value(1))
                .andExpect(jsonPath("$.sourceObjectCount").value(1))
                .andExpect(jsonPath("$.targetObjectCount").value(1))
                .andExpect(jsonPath("$.edges.length()").value(2))
                .andExpect(jsonPath("$.edges[0].from.table").exists())
                .andExpect(jsonPath("$.edges[?(@.fromField=='customer_phone')].kind").value("RENAME"));
    }

    @Test void impactReturnsFullReachabilityWithKindsAndPath() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&direction=down&maxDepth=all&level=table").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.objectId").value(orderObjectId))
                .andExpect(jsonPath("$.objectName").value("E2E 订单表"))
                .andExpect(jsonPath("$.level").value("table"))
                .andExpect(jsonPath("$.direction").value("down"))
                .andExpect(jsonPath("$.maxDepth").value("all"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.taskCount").value(1))
                .andExpect(jsonPath("$.unresolvedCount").value(0))
                .andExpect(jsonPath("$.rows[0].hops").value(1))
                .andExpect(jsonPath("$.rows[0].node.name").value("E2E 客户表"))
                .andExpect(jsonPath("$.rows[0].path").value("e2e_orders → e2e_customers"))
                .andExpect(jsonPath("$.rows[0].kinds.DIRECT").value(1))
                .andExpect(jsonPath("$.rows[0].kinds.RENAME").value(1))
                .andExpect(jsonPath("$.rows[0].pathCount").value(2));
        // 字段级带字段名与完整路径
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&field=customer_phone&level=field").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.field").value("customer_phone"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.rows[0].field").value("phone"))
                .andExpect(jsonPath("$.rows[0].path").value("e2e_orders.customer_phone → e2e_customers.phone"));
        // kinds 过滤在遍历中生效
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&kinds=CAST").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test void impactHonoursLimitDepthAndKeyword() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&limit=1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(1));
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&maxDepth=1").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxDepth").value("1"));
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&keyword=不存在").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.rows.length()").value(0));
    }

    @Test void impactRejectsBadArgumentsAndUnknownObject() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&direction=sideways").session(session))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&level=row").session(session))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&maxDepth=9").session(session))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&kinds=NOPE").session(session))
                .andExpect(status().isBadRequest());
        // 字段级必须给字段
        mvc.perform(get("/api/lineage/impact?objectId=" + orderObjectId + "&level=field").session(session))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/lineage/impact?objectId=999999").session(session)).andExpect(status().isNotFound());
    }

    @Test void writesAreNotExposedAtAll() throws Exception {
        var session = login();
        grant("data.lineage.read");
        mvc.perform(post("/api/lineage/graph").session(session).with(csrf())).andExpect(status().is4xxClientError());
        // 只有 GET 允许：任何写动词都不应解析到血缘控制器
        var json = new ObjectMapper().writeValueAsString(java.util.Map.of("objectId", orderObjectId));
        mvc.perform(post("/api/lineage/objects").session(session).with(csrf()).contentType("application/json").content(json))
                .andExpect(status().is4xxClientError());
    }
}
