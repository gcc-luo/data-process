package com.example.governance.bi.share;

import com.example.governance.GovernanceApplication;
import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.chart.BiChartModels;
import com.example.governance.bi.dataset.BiDatasetModels.DatasetField;
import com.example.governance.bi.dataset.BiDatasetModels.SaveDatasetRequest;
import com.example.governance.bi.dataset.BiDatasetModels.UnionNode;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.screen.BiScreenModels.SaveScreenRequest;
import com.example.governance.bi.screen.BiScreenStore;
import com.example.governance.realtime.IncrementalSyncExecutor;
import com.example.governance.workflow.CamelTaskRunner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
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
        "spring.datasource.url=jdbc:h2:mem:bi_share_ctrl;DB_CLOSE_DELAY=-1",
        "governance.realtime-poll-ms=3600000",
        "governance.schedule-poll-ms=3600000"
})
class BiShareAndExportTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired DataSourceStore dataSourceStore;
    @Autowired BiDatasetStore datasetStore;
    @Autowired BiScreenStore screenStore;

    @MockitoBean DatabaseInspector inspector;
    @MockitoBean ExecutionDataSourceProvider executionSources;
    @MockitoBean CamelTaskRunner runner;
    @MockitoBean IncrementalSyncExecutor incremental;

    private long sourceId;
    private long allowedDatasetId;
    private long otherDatasetId;
    private long screenId;
    private String extJdbcUrl;

    @BeforeEach
    void setup() throws Exception {
        jdbc.update("DELETE FROM bi_shares");
        jdbc.update("DELETE FROM audit_events");
        jdbc.update("DELETE FROM bi_screen_datasets");
        jdbc.update("DELETE FROM bi_screens");
        jdbc.update("DELETE FROM bi_screen_groups");
        jdbc.update("DELETE FROM bi_charts");
        jdbc.update("DELETE FROM bi_dashboards");
        jdbc.update("DELETE FROM bi_dashboard_groups");
        jdbc.update("DELETE FROM bi_dataset_fields");
        jdbc.update("DELETE FROM bi_dataset_tables");
        jdbc.update("DELETE FROM bi_datasets");
        jdbc.update("DELETE FROM bi_dataset_groups");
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
        jdbc.update("INSERT INTO role_permissions(role_id,permission) VALUES "
                + "(10,'bi.screen.read'),(10,'bi.screen.create'),(10,'bi.screen.update'),"
                + "(10,'bi.screen.delete'),(10,'bi.screen.publish'),(10,'bi.dataset.read')");

        extJdbcUrl = "jdbc:h2:mem:bi_ext_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(extJdbcUrl, "sa", "");
             Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE sales_metrics (province VARCHAR(64), amount DECIMAL(12,2))");
            st.execute("INSERT INTO sales_metrics VALUES ('广东', 1200.50), ('浙江', 850.25), ('广东', 300.00)");
        }
        sourceId = dataSourceStore.create(
                new DataSourceDefinition("ext_sales", "H2:2.x", "127.0.0.1", 9092, "sales", "sa"),
                "pw");
        when(executionSources.get(sourceId))
                .thenReturn(new DriverManagerDataSource(extJdbcUrl, "sa", ""));

        allowedDatasetId = datasetStore.create(new SaveDatasetRequest(
                null,
                "区域销售数据集",
                "",
                new UnionNode("n1", sourceId, "DB", null, "PUBLIC", "SALES_METRICS", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(
                        new DatasetField(null, "n1", "PROVINCE", "province", "TEXT", "DIMENSION", false, null, true, 0),
                        new DatasetField(null, "n1", "AMOUNT", "amount", "NUMBER", "MEASURE", false, null, true, 1))), 10L);

        otherDatasetId = datasetStore.create(new SaveDatasetRequest(
                null,
                "未授权数据集",
                "",
                new UnionNode("n1", sourceId, "DB", null, "PUBLIC", "SALES_METRICS", null, "t1", null, List.of(), List.of()),
                List.of(),
                List.of(
                        new DatasetField(null, "n1", "PROVINCE", "province", "TEXT", "DIMENSION", false, null, true, 0),
                        new DatasetField(null, "n1", "AMOUNT", "amount", "NUMBER", "MEASURE", false, null, true, 1))), 10L);

        JsonNode config = mapper.readTree("{\"width\":1920,\"height\":1080,\"themeId\":\"deep-space\"}");
        JsonNode pages = mapper.readTree("""
                [{
                  "id": "p1",
                  "name": "销售总览",
                  "items": [
                    {
                      "id": "c1",
                      "type": "chart",
                      "name": "省份销售分布",
                      "x": 40, "y": 40, "width": 600, "height": 400,
                      "chart": {
                        "name": "省份销售分布",
                        "datasetId": %d,
                        "chartType": "MAP",
                        "queryConfig": {
                          "dimensions": [{"field":"province","alias":"province","dateGranularity":"RAW"}],
                          "seriesFields": [],
                          "measures": [{"field":"amount","alias":"amount","aggregation":"SUM"}],
                          "filters": [], "sorts": [], "drillFields": [], "rawMode": false, "limit": 100
                        },
                        "styleConfig": {}
                      }
                    },
                    {
                      "id": "d1",
                      "type": "kpi-badge",
                      "name": "总销售额",
                      "x": 700, "y": 40, "width": 220, "height": 120,
                      "dataMode": "dataset",
                      "datasetId": %d,
                      "metricField": "amount",
                      "aggregation": "SUM"
                    }
                  ]
                }]
                """.formatted(allowedDatasetId, allowedDatasetId));
        screenId = screenStore.create(new SaveScreenRequest(null, "全国运营大屏", "测试大屏", config, pages), 10L);
        screenStore.publish(screenId, true);
    }

    private MockHttpSession login() throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/login")
                        .with(csrf())
                        .param("username", "analyst")
                        .param("password", "password"))
                .andExpect(status().isNoContent())
                .andReturn().getRequest().getSession(false);
    }

    @Test
    void chartTypesIncludeP1VisualsAndPublicShareLifecycleWorks() throws Exception {
        assertTrue(BiChartModels.CHART_TYPES.containsAll(List.of("SCROLL_TABLE", "LIQUID", "MAP")));

        MockHttpSession session = login();

        // Save password-protected share
        Instant future = Instant.now().plus(2, ChronoUnit.DAYS);
        String shareJson = mvc.perform(put("/api/bi/screens/" + screenId + "/share")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "enabled", true,
                                "password", "123456",
                                "clearPassword", false,
                                "expiresAt", future.toString(),
                                "regenerateToken", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasPassword").value(true))
                .andExpect(jsonPath("$.enabled").value(true))
                .andReturn().getResponse().getContentAsString();
        String token = mapper.readTree(shareJson).get("token").asText();

        // Unauthenticated meta works
        mvc.perform(get("/api/public/bi/shares/" + token + "/meta"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.requiresPassword").value(true))
                .andExpect(jsonPath("$.resourceType").value("SCREEN"));

        // Content blocked without access token
        mvc.perform(get("/api/public/bi/shares/" + token + "/content"))
                .andExpect(status().isUnauthorized());

        // Wrong password returns 401
        mvc.perform(post("/api/public/bi/shares/" + token + "/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized());

        // Right password issues accessToken
        String verifyJson = mvc.perform(post("/api/public/bi/shares/" + token + "/verify")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"123456\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String accessToken = mapper.readTree(verifyJson).get("accessToken").asText();

        // Content succeeds with accessToken
        mvc.perform(get("/api/public/bi/shares/" + token + "/content")
                        .header("X-Share-Access-Token", accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resourceType").value("SCREEN"))
                .andExpect(jsonPath("$.screen.name").value("全国运营大屏"));

        // Allowed datasetId query succeeds unauthenticated with accessToken
        String queryPayload = """
                {
                  "datasetId": %d,
                  "queryConfig": {
                    "dimensions": [{"field":"province","alias":"province","dateGranularity":"RAW"}],
                    "seriesFields": [],
                    "measures": [{"field":"amount","alias":"amount","aggregation":"SUM"}],
                    "filters": [], "sorts": [], "drillFields": [], "rawMode": false, "limit": 50
                  }
                }
                """;
        mvc.perform(post("/api/public/bi/shares/" + token + "/chart-data")
                        .header("X-Share-Access-Token", accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(queryPayload.formatted(allowedDatasetId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2));

        // Unauthorized datasetId rejected with 403
        mvc.perform(post("/api/public/bi/shares/" + token + "/chart-data")
                        .header("X-Share-Access-Token", accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(queryPayload.formatted(otherDatasetId)))
                .andExpect(status().isForbidden());

        // Public Excel export returns valid .xlsx workbook
        String exportPayload = """
                {
                  "title": "全国运营数据",
                  "sheets": [{
                    "name": "省份销售分布",
                    "datasetId": %d,
                    "queryConfig": {
                      "dimensions": [{"field":"province","alias":"province","dateGranularity":"RAW"}],
                      "seriesFields": [],
                      "measures": [{"field":"amount","alias":"amount","aggregation":"SUM"}],
                      "filters": [], "sorts": [], "drillFields": [], "rawMode": false, "limit": 50
                    }
                  }]
                }
                """.formatted(allowedDatasetId);
        byte[] xlsxBytes = mvc.perform(post("/api/public/bi/shares/" + token + "/export/excel")
                        .header("X-Share-Access-Token", accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exportPayload))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (var wb = new XSSFWorkbook(new ByteArrayInputStream(xlsxBytes))) {
            assertEquals(1, wb.getNumberOfSheets());
            assertEquals("省份销售分布", wb.getSheetAt(0).getSheetName());
            assertEquals(3, wb.getSheetAt(0).getPhysicalNumberOfRows());
        }

        // Expired link returns 410 Gone
        Instant past = Instant.now().minus(1, ChronoUnit.HOURS);
        mvc.perform(put("/api/bi/screens/" + screenId + "/share")
                        .session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "enabled", true,
                                "clearPassword", true,
                                "expiresAt", past.toString(),
                                "regenerateToken", false))))
                .andExpect(status().isOk());
        mvc.perform(get("/api/public/bi/shares/" + token + "/meta"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.expired").value(true));

        // Deleting share disables public access
        mvc.perform(delete("/api/bi/screens/" + screenId + "/share")
                        .session(session).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/public/bi/shares/" + token + "/meta"))
                .andExpect(status().isNotFound());
    }
}
