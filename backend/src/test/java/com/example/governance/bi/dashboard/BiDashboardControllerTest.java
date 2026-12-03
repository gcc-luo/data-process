package com.example.governance.bi.dashboard;

import com.example.governance.GovernanceApplication;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.chart.BiChartModels.ChartDataRequest;
import com.example.governance.bi.chart.BiChartModels.ChartQueryConfig;
import com.example.governance.bi.chart.BiChartModels.DimensionField;
import com.example.governance.bi.chart.BiChartModels.FieldValuesRequest;
import com.example.governance.bi.chart.BiChartModels.MeasureField;
import com.example.governance.bi.chart.BiChartModels.SaveChartRequest;
import com.example.governance.bi.chart.BiChartModels.SaveDashboardRequest;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.realtime.IncrementalSyncExecutor;
import com.example.governance.workflow.CamelTaskRunner;
import com.fasterxml.jackson.databind.JsonNode;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = GovernanceApplication.class)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:bi_dash_ctrl;DB_CLOSE_DELAY=-1",
        "governance.realtime-poll-ms=3600000",
        "governance.schedule-poll-ms=3600000"
})
class BiDashboardControllerTest {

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
        jdbc.update("DELETE FROM bi_screens");
        jdbc.update("DELETE FROM bi_screen_groups");
        jdbc.update("DELETE FROM bi_charts");
        jdbc.update("DELETE FROM bi_dashboards");
        jdbc.update("DELETE FROM bi_dashboard_groups");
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
                new DataSourceDefinition("h2_sales", "H2:2.x", "127.0.0.1", 9092, "sales", "sa"),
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

    private void grantDashboardAndDatasetPermissions() {
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'bi.dashboard.read'),(10,'bi.dashboard.create'),(10,'bi.dashboard.update'),"
                + "(10,'bi.dashboard.delete'),(10,'bi.dashboard.publish'),"
                + "(10,'bi.dataset.read'),(10,'bi.dataset.create'),(10,'bi.dataset.update'),"
                + "(10,'bi.dataset.delete'),(10,'bi.dataset.preview')");
    }

    @Test
    void screenPermissionsAndLifecycleAreIndependentOfDashboards() throws Exception {
        var session = login();
        mvc.perform(get("/api/bi/screens/tree").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/api/bi/screens/chart-data").session(session).with(csrf()))
                .andExpect(status().isForbidden());
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'bi.screen.read'),(10,'bi.screen.create'),(10,'bi.screen.update'),"
                + "(10,'bi.screen.delete'),(10,'bi.screen.publish')");
        session = login();

        var folder = mvc.perform(post("/api/bi/screens/folders").session(session).with(csrf())
                        .contentType("application/json").content("{\"name\":\"投屏目录\"}"))
                .andExpect(status().isCreated()).andReturn();
        long folderId = mapper.readTree(folder.getResponse().getContentAsByteArray()).path("id").asLong();
        String definition = """
                {"parentId":%d,"name":"运营大屏","config":{"width":1920,"height":1080,"theme":"ocean"},
                 "pages":[{"id":"main","name":"主屏","items":[{"id":"heading","name":"标题","type":"text",
                   "text":"运营监控","x":120,"y":30,"width":400,"height":80,"groupId":"header-group"},
                 {"id":"border","name":"边框","type":"frame","x":100,"y":20,"width":440,"height":100,"groupId":"header-group"}]}]}
                """.formatted(folderId);
        var created = mvc.perform(post("/api/bi/screens").session(session).with(csrf())
                        .contentType("application/json").content(definition))
                .andExpect(status().isCreated()).andReturn();
        long screenId = mapper.readTree(created.getResponse().getContentAsByteArray()).path("id").asLong();
        String path = "/api/bi/screens/" + screenId;
        mvc.perform(get("/api/bi/screens/tree").session(session).param("keyword", "运营"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[1].screenId").value(screenId));
        mvc.perform(put(path).session(session).with(csrf()).contentType("application/json")
                        .content(definition.replace("运营监控", "销售监控")))
                .andExpect(status().isNoContent());
        mvc.perform(post(path + "/publish").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.pages[0].items[0].text").value("销售监控"))
                .andExpect(jsonPath("$.pages[0].items[0].groupId").value("header-group"))
                .andExpect(jsonPath("$.pages[0].items[1].groupId").value("header-group"));
        mvc.perform(put(path).session(session).with(csrf()).contentType("application/json")
                        .content(definition.replace("运营监控", "待发布监控")))
                .andExpect(status().isNoContent());
        mvc.perform(get(path + "/published").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.pages[0].items[0].text").value("销售监控"));
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.pages[0].items[0].text").value("待发布监控"));
        mvc.perform(post(path + "/restore").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(path).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.pages[0].items[0].text").value("销售监控"));
        mvc.perform(put(path).session(session).with(csrf()).contentType("application/json").content(definition))
                .andExpect(status().isNoContent());
        mvc.perform(post(path + "/publish").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(path + "/published").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.pages[0].items[0].text").value("运营监控"));
        mvc.perform(post(path + "/unpublish").session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(get(path + "/published").session(session)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/bi/screens/folders/" + folderId).session(session).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(delete(path).session(session).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/screens/folders/" + folderId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get(path).session(session)).andExpect(status().isNotFound());
    }

    @Test
    void enforcesRbacFolderDashboardChartLifecycleDatasetProtectionAndAudit() throws Exception {
        var session = login();

        // RBAC: 403 without permissions
        mvc.perform(get("/api/bi/dashboards/tree").session(session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/bi/charts/data").session(session).with(csrf())
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/bi/charts/field-values").session(session).with(csrf())
                        .contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());

        grantDashboardAndDatasetPermissions();

        // Null-body guards -> 400
        mvc.perform(post("/api/bi/dashboards/folders").session(session).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/bi/dashboards").session(session).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/bi/charts").session(session).with(csrf()))
                .andExpect(status().isBadRequest());

        // Folder CRUD + 409 duplicate sibling + 409 non-empty folder delete
        var f1Res = mvc.perform(post("/api/bi/dashboards/folders").session(session).with(csrf())
                        .contentType("application/json").content("{\"name\":\"经营驾驶舱\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long rootFolderId = mapper.readTree(f1Res.getResponse().getContentAsString()).get("id").asLong();

        var f2Res = mvc.perform(post("/api/bi/dashboards/folders").session(session).with(csrf())
                        .contentType("application/json")
                        .content("{\"parentId\":" + rootFolderId + ",\"name\":\"销售分析\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        long childFolderId = mapper.readTree(f2Res.getResponse().getContentAsString()).get("id").asLong();

        mvc.perform(post("/api/bi/dashboards/folders").session(session).with(csrf())
                        .contentType("application/json")
                        .content("{\"parentId\":" + rootFolderId + ",\"name\":\"销售分析\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").isString());

        mvc.perform(delete("/api/bi/dashboards/folders/" + rootFolderId).session(session).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").isString());

        mvc.perform(put("/api/bi/dashboards/folders/" + childFolderId).session(session).with(csrf())
                        .contentType("application/json")
                        .content("{\"parentId\":" + rootFolderId + ",\"name\":\"区域销售\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(put("/api/bi/dashboards/folders/99999").session(session).with(csrf())
                        .contentType("application/json").content("{\"name\":\"不存在\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/bi/dashboards/folders/99999").session(session).with(csrf()))
                .andExpect(status().isNotFound());

        // Create BI dataset first
        var saveDatasetReq = new SaveDatasetRequest(
                null,
                "订单销售数据集",
                "销售明细",
                new UnionNode("n_1", sourceId, "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(
                        new DatasetField(null, "n_1", "REGION", "地区", "TEXT", "DIMENSION", false, null, true, 0),
                        new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 1)));
        var dsRes = mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(saveDatasetReq)))
                .andExpect(status().isCreated())
                .andReturn();
        long datasetId = mapper.readTree(dsRes.getResponse().getContentAsString()).get("id").asLong();

        // Dashboard CRUD + publish / unpublish
        JsonNode canvasStyle = mapper.readTree("{\"background\":\"#ffffff\",\"cols\":12}");
        JsonNode layout = mapper.readTree("[{\"i\":\"c1\",\"x\":0,\"y\":0,\"w\":6,\"h\":4}]");
        var createDashReq = new SaveDashboardRequest(childFolderId, "销售总览", "月度核心指标", canvasStyle, layout);

        var dashRes = mvc.perform(post("/api/bi/dashboards").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(createDashReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long dashboardId = mapper.readTree(dashRes.getResponse().getContentAsString()).get("id").asLong();

        // Duplicate sibling dashboard -> 409
        mvc.perform(post("/api/bi/dashboards").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(createDashReq)))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/bi/dashboards/" + dashboardId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(dashboardId))
                .andExpect(jsonPath("$.name").value("销售总览"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.canvasStyle.cols").value(12))
                .andExpect(jsonPath("$.layout.length()").value(1));

        mvc.perform(get("/api/bi/dashboards/99999").session(session))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/bi/dashboards/tree").param("keyword", "销售总览").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));

        var updateDashReq = new SaveDashboardRequest(
                childFolderId, "销售总览_v2", "更新描述", canvasStyle, layout);
        mvc.perform(put("/api/bi/dashboards/" + dashboardId).session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(updateDashReq)))
                .andExpect(status().isNoContent());

        mvc.perform(put("/api/bi/dashboards/99999").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(updateDashReq)))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/bi/dashboards/" + dashboardId + "/publish").session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/bi/dashboards/" + dashboardId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.name").value("销售总览_v2"));

        mvc.perform(post("/api/bi/dashboards/" + dashboardId + "/unpublish").session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/bi/dashboards/" + dashboardId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));

        mvc.perform(post("/api/bi/dashboards/99999/publish").session(session).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/bi/dashboards/99999/unpublish").session(session).with(csrf()))
                .andExpect(status().isNotFound());

        // Chart CRUD
        JsonNode queryCfg = mapper.readTree(
                "{\"dimensions\":[{\"field\":\"地区\"}],\"measures\":[{\"field\":\"金额\",\"aggregation\":\"SUM\"}]}");
        JsonNode styleCfg = mapper.readTree("{\"showLegend\":true}");

        var createChartReq = new SaveChartRequest(dashboardId, datasetId, "各区销售额", "BAR", queryCfg, styleCfg);
        var chartRes = mvc.perform(post("/api/bi/charts").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(createChartReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andReturn();
        long chartId = mapper.readTree(chartRes.getResponse().getContentAsString()).get("id").asLong();

        mvc.perform(get("/api/bi/charts/dashboard/" + dashboardId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(chartId))
                .andExpect(jsonPath("$[0].name").value("各区销售额"))
                .andExpect(jsonPath("$[0].chartType").value("BAR"));

        var updateChartReq = new SaveChartRequest(dashboardId, datasetId, "各区销售额趋势", "LINE", queryCfg, styleCfg);
        mvc.perform(put("/api/bi/charts/" + chartId).session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(updateChartReq)))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/bi/charts/dashboard/" + dashboardId).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("各区销售额趋势"))
                .andExpect(jsonPath("$[0].chartType").value("LINE"));

        mvc.perform(put("/api/bi/charts/99999").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(updateChartReq)))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/bi/charts/99999").session(session).with(csrf()))
                .andExpect(status().isNotFound());

        // Referenced dataset delete protection -> 409 Conflict
        mvc.perform(delete("/api/bi/datasets/" + datasetId).session(session).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").isString());

        // Delete chart -> dataset delete succeeds -> dashboard delete -> folders delete
        mvc.perform(delete("/api/bi/charts/" + chartId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/datasets/" + datasetId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/dashboards/" + dashboardId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/dashboards/99999").session(session).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/bi/dashboards/folders/" + childFolderId).session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/bi/dashboards/folders/" + rootFolderId).session(session).with(csrf()))
                .andExpect(status().isNoContent());

        // Verify audit_events rows
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.folder.create' AND object_type='bi_dashboard_folder' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.folder.update' AND object_type='bi_dashboard_folder' AND actor_id=10",
                Integer.class));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.folder.delete' AND object_type='bi_dashboard_folder' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.create' AND object_type='bi_dashboard' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.update' AND object_type='bi_dashboard' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.publish' AND object_type='bi_dashboard' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.unpublish' AND object_type='bi_dashboard' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.dashboard.delete' AND object_type='bi_dashboard' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.chart.create' AND object_type='bi_chart' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.chart.update' AND object_type='bi_chart' AND actor_id=10",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_events WHERE action='bi.chart.delete' AND object_type='bi_chart' AND actor_id=10",
                Integer.class));
    }

    @Test
    void handlesChartDataAndFieldValuesQueriesAndErrorMapping() throws Exception {
        grantDashboardAndDatasetPermissions();
        var session = login();

        // Validation errors -> 400 on null/empty body or missing dataset/field
        mvc.perform(post("/api/bi/charts/data").session(session).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
        mvc.perform(post("/api/bi/charts/field-values").session(session).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        var missingDatasetReq = new ChartDataRequest(
                99999L,
                new ChartQueryConfig(
                        List.of(new DimensionField("地区", null, null)),
                        List.of(),
                        List.of(new MeasureField("金额", null, "SUM")),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of());
        mvc.perform(post("/api/bi/charts/data").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(missingDatasetReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        mvc.perform(post("/api/bi/charts/field-values").session(session).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(new FieldValuesRequest(99999L, "地区", null, Map.of(), 20))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        // Create dataset backed by an in-memory H2 database
        String dbUrl = "jdbc:h2:mem:bi_dash_exec_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection c = DriverManager.getConnection(dbUrl, "sa", ""); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE ORDERS (ID INT PRIMARY KEY, REGION VARCHAR(32), AMOUNT DECIMAL(10,2))");
            st.execute("INSERT INTO ORDERS VALUES (1, 'East', 120.00), (2, 'East', 80.00), (3, 'West', 50.00)");
        }
        when(executionSources.get(sourceId)).thenReturn(new DriverManagerDataSource(dbUrl, "sa", ""));

        var dsRes = mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(new SaveDatasetRequest(
                                null,
                                "图表查询测试集",
                                "",
                                new UnionNode("n_1", sourceId, "DB", null, null, "ORDERS", null, "t1", null, List.of(), List.of()),
                                List.of(),
                                List.of(
                                        new DatasetField(null, "n_1", "REGION", "地区", "TEXT", "DIMENSION", false, null, true, 0),
                                        new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 1))))))
                .andExpect(status().isCreated())
                .andReturn();
        long datasetId = mapper.readTree(dsRes.getResponse().getContentAsString()).get("id").asLong();

        // Unknown field -> 400
        var invalidFieldChartReq = new ChartDataRequest(
                datasetId,
                new ChartQueryConfig(
                        List.of(new DimensionField("不存在字段", null, null)),
                        List.of(),
                        List.of(new MeasureField("金额", null, "SUM")),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of());
        mvc.perform(post("/api/bi/charts/data").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(invalidFieldChartReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        mvc.perform(post("/api/bi/charts/field-values").session(session).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(new FieldValuesRequest(datasetId, "不存在字段", null, Map.of(), 20))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());

        // Valid chart data & field-values queries -> 200
        var validChartReq = new ChartDataRequest(
                datasetId,
                new ChartQueryConfig(
                        List.of(new DimensionField("地区", null, null)),
                        List.of(),
                        List.of(new MeasureField("金额", null, "SUM")),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of());
        mvc.perform(post("/api/bi/charts/data").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(validChartReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executedMode").value("SINGLE_SOURCE"))
                .andExpect(jsonPath("$.rows.length()").value(2));

        mvc.perform(post("/api/bi/charts/field-values").session(session).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(new FieldValuesRequest(datasetId, "地区", null, Map.of(), 20))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        // Execution error against missing underlying table -> 502 BAD_GATEWAY
        var missingTableDsRes = mvc.perform(post("/api/bi/datasets").session(session).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(new SaveDatasetRequest(
                                null,
                                "缺失表测试集",
                                "",
                                new UnionNode("n_1", sourceId, "DB", null, null, "MISSING_TBL", null, "t1", null, List.of(), List.of()),
                                List.of(),
                                List.of(
                                        new DatasetField(null, "n_1", "REGION", "地区", "TEXT", "DIMENSION", false, null, true, 0),
                                        new DatasetField(null, "n_1", "AMOUNT", "金额", "NUMBER", "MEASURE", false, null, true, 1))))))
                .andExpect(status().isCreated())
                .andReturn();
        long missingTableDsId = mapper.readTree(missingTableDsRes.getResponse().getContentAsString()).get("id").asLong();

        var badExecChartReq = new ChartDataRequest(
                missingTableDsId,
                new ChartQueryConfig(
                        List.of(new DimensionField("地区", null, null)),
                        List.of(),
                        List.of(new MeasureField("金额", null, "SUM")),
                        List.of(), List.of(), List.of(), false, 100),
                Map.of(), List.of(), List.of());
        mvc.perform(post("/api/bi/charts/data").session(session).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(badExecChartReq)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").isString());

        mvc.perform(post("/api/bi/charts/field-values").session(session).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(new FieldValuesRequest(missingTableDsId, "地区", null, Map.of(), 20))))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").isString());
    }
}
