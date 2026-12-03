package com.example.governance.bi.dataset;

import com.example.governance.GovernanceApplication;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.realtime.IncrementalSyncExecutor;
import com.example.governance.workflow.CamelTaskRunner;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:bi_ctrl_api;DB_CLOSE_DELAY=-1",
        "governance.realtime-poll-ms=3600000",
        "governance.schedule-poll-ms=3600000"
})
class BiDatasetControllerTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired DataSourceStore dataSourceStore;

    @MockitoBean DatabaseInspector inspector;
    @MockitoBean ExecutionDataSourceProvider executionSources;
    @MockitoBean CamelTaskRunner runner;
    @MockitoBean IncrementalSyncExecutor incremental;

    private long sourceId;

    @BeforeEach
    void setup() throws Exception {
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM bi_dataset_fields");
        jdbc.update("DELETE FROM bi_dataset_tables");
        jdbc.update("DELETE FROM bi_datasets");
        jdbc.update("DELETE FROM bi_dataset_groups");
        jdbc.update("DELETE FROM task_node_runs");
        jdbc.update("DELETE FROM task_runs");
        jdbc.update("DELETE FROM workflow_node_attempts");
        jdbc.update("DELETE FROM workflow_run_nodes");
        jdbc.update("DELETE FROM workflow_runs");
        jdbc.update("DELETE FROM workflow_schedules");
        jdbc.update("DELETE FROM workflow_edges");
        jdbc.update("DELETE FROM workflow_nodes");
        jdbc.update("DELETE FROM workflow_versions");
        jdbc.update("DELETE FROM workflow_definitions");
        jdbc.update("DELETE FROM task_drafts");
        jdbc.update("DELETE FROM task_watermarks");
        jdbc.update("DELETE FROM task_schedules");
        jdbc.update("DELETE FROM processing_task_versions");
        jdbc.update("DELETE FROM processing_tasks");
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
        jdbc.update("DELETE FROM dashboard_reports");
        jdbc.update("DELETE FROM dashboards");
        jdbc.update("DELETE FROM reports");
        jdbc.update("DELETE FROM realtime_jobs");
        jdbc.update("DELETE FROM dataset_role_fields");
        jdbc.update("DELETE FROM dataset_role_rules");
        jdbc.update("DELETE FROM dataset_fields");
        jdbc.update("DELETE FROM datasets");
        jdbc.update("DELETE FROM data_sources");
        jdbc.update("DELETE FROM user_roles");
        jdbc.update("DELETE FROM role_permissions");
        jdbc.update("DELETE FROM users");
        jdbc.update("DELETE FROM roles");
        jdbc.update("DELETE FROM departments");

        jdbc.update("INSERT INTO departments(id,name) VALUES (10,'BI分析部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) "
                + "VALUES (10,'analyst',?,10,TRUE,'v1')", encoder.encode("password"));
        jdbc.update("INSERT INTO roles(id,name) VALUES (10,'bi_analyst')");
        jdbc.update("INSERT INTO user_roles(user_id,role_id) VALUES (10,10)");

        sourceId = dataSourceStore.create(
                new DataSourceDefinition("mysql_sales", "MYSQL:8.x", "127.0.0.1", 3306, "sales", "bi_reader"),
                "secret-pw");
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login")
                        .with(csrf())
                        .param("username", "analyst")
                        .param("password", "password"))
                .andExpect(status().isNoContent())
                .andReturn()
                .getRequest()
                .getSession(false);
    }

    private void grantAllBiAndSourceDelete() {
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'bi.dataset.read'),(10,'bi.dataset.create'),(10,'bi.dataset.update'),"
                + "(10,'bi.dataset.delete'),(10,'bi.dataset.preview'),(10,'datasource.source.delete')");
    }

    @Test
    void enforcesRbacFolderCrudAndDatasetLifecycleWithAuditAndSourceProtection() throws Exception {
        var session = login();

        // RBAC: all endpoints return 403 without permissions
        mvc.perform(get("/api/bi/datasets/tree").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/bi/datasets/folders").session(session).with(csrf())
                        .contentType("application/json").content("{\"name\":\"财务域\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/bi/datasets/sources").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/bi/datasets/calc-field/validate").session(session).with(csrf())
                        .contentType("application/json").content("{\"expression\":\"1+1\",\"fields\":[]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/bi/datasets/preview").session(session).with(csrf())
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());

        grantAllBiAndSourceDelete();

        // Create root and child folders
        var f1Res = mvc.perform(post("/api/bi/datasets/folders").session(session).with(csrf())
                        .contentType("application/json").content("{\"name\":\"财务域\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long rootFolderId = mapper.readTree(f1Res.getResponse().getContentAsString()).get("id").asLong();

        var f2Res = mvc.perform(post("/api/bi/datasets/folders").session(session).with(csrf())
                        .contentType("application/json").content("{\"parentId\":" + rootFolderId + ",\"name\":\"订单域\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long childFolderId = mapper.readTree(f2Res.getResponse().getContentAsString()).get("id").asLong();

        // 409 duplicate sibling folder
        mvc.perform(post("/api/bi/datasets/folders").session(session).with(csrf())
                        .contentType("application/json").content("{\"parentId\":" + rootFolderId + ",\"name\":\"订单域\"}"))
                .andExpect(status().isConflict());

        // 409 non-empty folder delete
        mvc.perform(delete("/api/bi/datasets/folders/" + rootFolderId).session(session).with(csrf()))
                .andExpect(status().isConflict());

        // Update folder + 404 missing folder
        mvc.perform(put("/api/bi/datasets/folders/" + childFolderId).session(session).with(csrf())
                        .contentType("application/json").content("{\"parentId\":" + rootFolderId + ",\"name\":\"订单主题\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/bi/datasets/folders/99999").session(session).with(csrf())
                        .contentType("application/json").content("{\"name\":\"不存在\"}"))
                .andExpect(status().isNotFound());

        // Create dataset under childFolderId
        var saveReq = new SaveDatasetRequest(
                childFolderId,
                "订单明细数据集",
                "核心销售订单",
                new UnionNode("n_1", sourceId, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(
                        new DatasetField(null, "n_1", "id", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                        new DatasetField(null, "n_1", "amount", "金额", "NUMBER", "MEASURE", false, null, true, 1)));

        var dsRes = mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(saveReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long datasetId = mapper.readTree(dsRes.getResponse().getContentAsString()).get("id").asLong();

        // 409 duplicate sibling dataset
        mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(saveReq)))
                .andExpect(status().isConflict());

        // Tree search & GET dataset detail
        mvc.perform(get("/api/bi/datasets/tree").param("keyword", "订单明细").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));

        mvc.perform(get("/api/bi/datasets/" + datasetId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(datasetId))
                .andExpect(jsonPath("$.name").value("订单明细数据集"))
                .andExpect(jsonPath("$.mode").value("SINGLE_SOURCE"))
                .andExpect(jsonPath("$.fields.length()").value(2));

        // 409 deleting referenced datasource via DELETE /api/data-sources/{id}
        mvc.perform(delete("/api/data-sources/" + sourceId).session(session).with(csrf()))
                .andExpect(status().isConflict());

        // Update dataset
        var updateReq = new SaveDatasetRequest(
                childFolderId,
                "订单明细数据集_v2",
                "更新描述",
                new UnionNode("n_1", sourceId, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(
                        new DatasetField(null, "n_1", "id", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                        new DatasetField(null, "n_1", "amount", "订单金额", "NUMBER", "MEASURE", false, null, true, 1)));
        mvc.perform(put("/api/bi/datasets/" + datasetId).session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(updateReq)))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/bi/datasets/" + datasetId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("订单明细数据集_v2"))
                .andExpect(jsonPath("$.fields[1].displayName").value("订单金额"));

        // Delete dataset, then folders become empty and deletable, and datasource becomes deletable
        mvc.perform(delete("/api/bi/datasets/" + datasetId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/bi/datasets/" + datasetId).session(session))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/bi/datasets/folders/" + childFolderId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/datasets/folders/" + rootFolderId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/data-sources/" + sourceId).session(session).with(csrf()))
                .andExpect(status().isNoContent());

        // Verify audit_events rows
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.folder.create' AND object_type='bi_dataset_folder' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.folder.update' AND object_type='bi_dataset_folder' AND actor_id=10",
                Integer.class));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.folder.delete' AND object_type='bi_dataset_folder' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.create' AND object_type='bi_dataset' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.update' AND object_type='bi_dataset' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.delete' AND object_type='bi_dataset' AND actor_id=10",
                Integer.class));
    }

    @Test
    void supportsSourcesCalcValidationSyncAndPreviewErrorMapping() throws Exception {
        grantAllBiAndSourceDelete();
        var session = login();

        // Sources list (without secrets)
        mvc.perform(get("/api/bi/datasets/sources").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(sourceId))
                .andExpect(jsonPath("$[0].name").value("mysql_sales"))
                .andExpect(jsonPath("$[0].type").value("MYSQL"))
                .andExpect(jsonPath("$[0].database").value("sales"))
                .andExpect(jsonPath("$[0].password").doesNotExist());

        // Tables & columns endpoints
        when(inspector.tables(any(), eq("secret-pw"), isNull(), isNull()))
                .thenReturn(List.of(new DatabaseInspector.Table("sales", "sales", "orders", "TABLE")));
        mvc.perform(get("/api/bi/datasets/sources/" + sourceId + "/tables").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("orders"));

        mvc.perform(get("/api/bi/datasets/sources/99999/tables").session(session))
                .andExpect(status().isNotFound());

        when(inspector.columns(any(), eq("secret-pw"), isNull(), eq("sales"), eq("orders")))
                .thenReturn(List.of(
                        new DatabaseInspector.Column("id", "BIGINT", 20, false),
                        new DatabaseInspector.Column("amount", "DECIMAL", 10, true),
                        new DatabaseInspector.Column("created_at", "DATETIME", 0, true)));
        mvc.perform(get("/api/bi/datasets/sources/" + sourceId + "/columns")
                        .param("schema", "sales")
                        .param("table", "orders")
                        .session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].dataType").value("NUMBER"))
                .andExpect(jsonPath("$[0].fieldGroup").value("MEASURE"))
                .andExpect(jsonPath("$[2].dataType").value("TIME"))
                .andExpect(jsonPath("$[2].fieldGroup").value("DIMENSION"));

        // Calc field validation: valid, invalid, and null/blank expression
        var calcValid = Map.of(
                "expression", "ROUND([amount] - [cost], 2)",
                "fields", List.of(
                        new DatasetField(null, "n_1", "amount", "金额", "NUMBER", "MEASURE", false, null, true, 0),
                        new DatasetField(null, "n_1", "cost", "成本", "NUMBER", "MEASURE", false, null, true, 1)));
        mvc.perform(post("/api/bi/datasets/calc-field/validate").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(calcValid)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.dataType").value("NUMBER"));

        var calcInvalid = Map.of(
                "expression", "SLEEP(5)",
                "fields", List.of());
        mvc.perform(post("/api/bi/datasets/calc-field/validate").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(calcInvalid)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.error").isString());

        mvc.perform(post("/api/bi/datasets/calc-field/validate").session(session).with(csrf())
                        .contentType("application/json").content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.error").isString());

        // Preview validation error -> 400
        mvc.perform(post("/api/bi/datasets/preview").session(session).with(csrf())
                        .contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        // SQL parse-fields, preview success, preview 502 error & sync-fields against an in-memory H2 source
        String dbUrl = "jdbc:h2:mem:bi_ctrl_exec_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(dbUrl, "sa", ""); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE orders (id INT PRIMARY KEY, amount DECIMAL(10,2), cost DECIMAL(10,2))");
            st.execute("INSERT INTO orders VALUES (1, 150.00, 90.00)");
        }
        when(executionSources.get(sourceId)).thenReturn(new DriverManagerDataSource(dbUrl, "sa", ""));

        var parseReq = new BiDatasetController.ParseSqlFieldsRequest(
                sourceId,
                "SELECT id, amount FROM orders WHERE amount >= ${min_amt}",
                List.of(new SqlParam("min_amt", "NUMBER", "10", "")),
                Map.of());
        mvc.perform(post("/api/bi/datasets/sql/parse-fields").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(parseReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        var previewReq = new BiDatasetModels.PreviewRequest(
                new UnionNode("n_1", sourceId, "SQL", null, null, null,
                        "SELECT id, amount, cost FROM orders WHERE amount >= ${min_amt}", "t1", null, List.of(), List.of()),
                List.of(new SqlParam("min_amt", "NUMBER", "100", "")),
                List.of(
                        new DatasetField(null, "n_1", "ID", "订单ID", "NUMBER", "MEASURE", false, null, true, 0),
                        new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 1),
                        new DatasetField(null, "n_1", "COST", "成本", "NUMBER", "MEASURE", false, null, false, 2),
                        new DatasetField(null, null, "profit", "毛利", "NUMBER", "MEASURE", true, "[AMOUNT] - [COST]", true, 3)),
                Map.of("min_amt", "100"),
                10);
        mvc.perform(post("/api/bi/datasets/preview").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(previewReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executedMode").value("SINGLE_SOURCE"))
                .andExpect(jsonPath("$.rows.length()").value(1));

        var badTablePreview = new BiDatasetModels.PreviewRequest(
                new UnionNode("n_1", sourceId, "DB", null, null, "MISSING_TABLE", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(new DatasetField(null, "n_1", "ID", "订单ID", "NUMBER", "MEASURE", false, null, true, 0)),
                Map.of(),
                10);
        mvc.perform(post("/api/bi/datasets/preview").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(badTablePreview)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").isString());

        org.mockito.Mockito.doThrow(DatabaseInspector.InspectionException.class)
                .when(inspector).tables(any(), eq("secret-pw"), eq("bad"), isNull());
        mvc.perform(get("/api/bi/datasets/sources/" + sourceId + "/tables")
                        .param("catalog", "bad")
                        .session(session))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        // Create dataset with only 1 field and sync-fields to add the missing columns from inspector
        var dsRes = mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(new SaveDatasetRequest(
                                null,
                                "同步测试集",
                                "",
                                new UnionNode("n_1", sourceId, "DB", null, "sales", "orders", null, "t1", null, List.of(), List.of()),
                                List.of(),
                                List.of(new DatasetField(null, "n_1", "id", "id", "NUMBER", "MEASURE", false, null, true, 0))))))
                .andExpect(status().isCreated())
                .andReturn();
        long syncDatasetId = mapper.readTree(dsRes.getResponse().getContentAsString()).get("id").asLong();

        mvc.perform(post("/api/bi/datasets/" + syncDatasetId + "/sync-fields").session(session).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(2));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dataset.sync' AND object_type='bi_dataset' AND actor_id=10",
                Integer.class));
    }
}
