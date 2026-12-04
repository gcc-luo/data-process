package com.example.governance.bi.screen;

import com.example.governance.bi.screen.BiScreenModels.SaveScreenRequest;
import com.example.governance.bi.screen.BiScreenModels.ScreenDetail;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BiScreenStoreTest {

    @Test
    void acceptsWidgetAndDecorationTypesAndValidatesImageUrls() throws Exception {
        var db = new DriverManagerDataSource(
                "jdbc:h2:mem:bi_screen_store_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().locations("classpath:db/migration").dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db);
        var tx = new DataSourceTransactionManager(db);
        var mapper = new ObjectMapper();

        jdbc.update("INSERT INTO departments(id,name) VALUES (1,'研发部')");
        jdbc.update("INSERT INTO users(id,username,password_hash,department_id,enabled,security_version) "
                + "VALUES (1,'analyst','hash',1,TRUE,'v1')");

        var groupStore = new BiScreenGroupStore(jdbc, tx);
        var screenStore = new BiScreenStore(jdbc, tx, mapper, groupStore);

        JsonNode config = mapper.readTree("{\"width\":1920,\"height\":1080,\"themeId\":\"deep-space\"}");
        JsonNode pages = mapper.readTree("""
                [{
                  "id": "p1",
                  "name": "主屏",
                  "items": [
                    {"id":"i1","type":"screen-border","name":"边框","x":0,"y":0,"width":1920,"height":1080,"variant":"full-frame"},
                    {"id":"i2","type":"header","name":"标题","x":0,"y":0,"width":1920,"height":96,"variant":"bevel-glow","text":"监控中心"},
                    {"id":"i3","type":"section-title","name":"分栏","x":40,"y":120,"width":400,"height":40,"variant":"slash-line","text":"概览"},
                    {"id":"i4","type":"kpi-badge","name":"指标","x":540,"y":130,"width":220,"height":110,"variant":"hex","text":"订单","value":"116"},
                    {"id":"i5","type":"ring","name":"圆环","x":770,"y":148,"width":380,"height":380,"variant":"concentric-ticks","value":"8,710,000"}
                  ]
                }]
                """);

        long screenId = screenStore.create(new SaveScreenRequest(null, "科技装饰大屏", "测试", config, pages), 1L);
        assertTrue(screenId > 0);

        ScreenDetail detail = screenStore.find(screenId, false).orElseThrow();
        assertEquals(5, detail.pages().get(0).path("items").size());
        assertEquals("header", detail.pages().get(0).path("items").get(1).path("type").asText());

        JsonNode invalidPages = mapper.readTree("""
                [{
                  "id": "p1",
                  "name": "主屏",
                  "items": [
                    {"id":"i1","type":"unknown-widget","name":"非法","x":0,"y":0,"width":100,"height":100}
                  ]
                }]
                """);
        assertThrows(IllegalArgumentException.class, () -> screenStore.update(
                screenId, new SaveScreenRequest(null, "科技装饰大屏", "测试", config, invalidPages)));

        String smallPng = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4});
        JsonNode validMediaPages = mapper.readTree("""
                [{
                  "id": "p1",
                  "name": "多媒体屏",
                  "items": [
                    {"id":"m1","type":"image","name":"Logo","x":20,"y":20,"width":200,"height":100,"src":"%s"},
                    {"id":"m2","type":"clock","name":"时钟","x":1400,"y":20,"width":300,"height":50,"format":"YYYY-MM-DD HH:mm:ss"},
                    {"id":"m3","type":"filter","name":"筛选","x":40,"y":140,"width":320,"height":80,"widget":{"label":"地区","kind":"select"}}
                  ]
                }]
                """.formatted(smallPng));
        JsonNode validBgConfig = mapper.readTree("{\"width\":1920,\"height\":1080,\"background\":{\"mode\":\"image\",\"image\":\"https://example.com/bg.png\"}}");
        assertTrue(screenStore.update(screenId,
                new SaveScreenRequest(null, "科技装饰大屏", "测试", validBgConfig, validMediaPages)));

        JsonNode badBgProtocol = mapper.readTree("{\"width\":1920,\"height\":1080,\"background\":{\"mode\":\"image\",\"image\":\"javascript:alert(1)\"}}");
        assertThrows(IllegalArgumentException.class, () -> screenStore.update(
                screenId, new SaveScreenRequest(null, "科技装饰大屏", "测试", badBgProtocol, validMediaPages)));

        JsonNode badSvgData = mapper.readTree("""
                [{"id":"p1","name":"Bad","items":[{"id":"m1","type":"image","name":"Img","x":0,"y":0,"width":100,"height":100,"src":"data:image/svg+xml;base64,AAAA"}]}]
                """);
        assertThrows(IllegalArgumentException.class, () -> screenStore.update(
                screenId, new SaveScreenRequest(null, "科技装饰大屏", "测试", config, badSvgData)));

        String hugeDataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(new byte[2 * 1024 * 1024 + 64]);
        JsonNode oversizedPages = mapper.readTree("""
                [{"id":"p1","name":"Huge","items":[{"id":"m1","type":"image","name":"Img","x":0,"y":0,"width":100,"height":100,"src":"%s"}]}]
                """.formatted(hugeDataUrl));
        assertThrows(IllegalArgumentException.class, () -> screenStore.update(
                screenId, new SaveScreenRequest(null, "科技装饰大屏", "测试", config, oversizedPages)));

        JsonNode boundDecoPages = mapper.readTree("""
                [{
                  "id": "p1",
                  "name": "主屏",
                  "items": [
                    {"id":"d1","type":"kpi-badge","name":"绑定指标","x":20,"y":20,"width":220,"height":110,"dataMode":"dataset","datasetId":88,"metricField":"amount"},
                    {"id":"d2","type":"ring","name":"绑定圆环","x":280,"y":20,"width":320,"height":320,"dataMode":"dataset","datasetId":99,"metricField":"cnt"}
                  ]
                }]
                """);
        assertEquals(java.util.Set.of(88L, 99L), BiScreenStore.extractDatasetIds(boundDecoPages));
    }
}
