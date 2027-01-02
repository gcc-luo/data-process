package com.example.governance.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.governance.dataobject.ObjectStore;
import com.example.governance.workflow.OrchFixtures;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 图查询存储层：只按 schema + 表名归一匹配，未登记表与未解析边都必须能取到。 */
class LineageGraphStoreTest {
    private JdbcTemplate jdbc;
    private LineageGraphStore store;
    private long orderObjectId;
    private long customerObjectId;

    @BeforeEach void setUp() {
        jdbc = new JdbcTemplate(OrchFixtures.h2());
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9201,'订单库','MYSQL','MYSQL:8.x','localhost',3306,'test','u','c')");
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9202,'客户库','MYSQL','MYSQL:8.x','localhost',3306,'test','u','c')");
        var objects = new ObjectStore(jdbc);
        long dir = objects.createDirectory("血缘图", null);
        orderObjectId = objects.register(dir, new ObjectStore.Identity(9201, "", "", "t_order", "TABLE"), "订单表", "",
                List.of(new ObjectStore.Field(1, "order_id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "customer_phone", "VARCHAR", 32, null, "YES", "NO", null)));
        customerObjectId = objects.register(dir, new ObjectStore.Identity(9202, "", "", "t_customer", "TABLE"), "客户表", "",
                List.of(new ObjectStore.Field(1, "id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "phone", "VARCHAR", 32, null, "YES", "NO", null)));
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9301,'客户信息同步','ORCH',1)");
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9302,'历史版本任务','ORCH',2)");
        insertEdge(9301, 1, 9201, "", "t_order", "order_id", 9202, "", "t_customer", "id", "DIRECT", "order_id → id", true);
        insertEdge(9301, 1, 9201, "", "t_order", "customer_phone", 9202, "", "t_customer", "phone", "RENAME", "customer_phone → phone", true);
        // 未登记目标表 + 未解析（字段为空）
        insertEdge(9301, 1, 9202, "", "t_customer", null, 9202, "", "t_report", null, "UNRESOLVED", "无法解析字段", false);
        // 旧版本的边：task 9302 当前版本是 2，version=1 的行必须被忽略
        insertEdge(9302, 1, 9201, "", "t_order", "order_id", 9202, "", "t_stale", "id", "DIRECT", "旧版本", true);
        store = new LineageGraphStore(jdbc);
    }

    private void insertEdge(long taskId, int version, long fromSource, String fromSchema, String fromTable, String fromField,
                            long toSource, String toSchema, String toTable, String toField, String kind, String detail, boolean resolved) {
        jdbc.update("INSERT INTO task_field_lineage(task_id,task_version,source_source_id,source_schema,source_table,source_field," +
                        "target_source_id,target_schema,target_table,target_field,transform_kind,detail,resolved) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                taskId, version, fromSource, fromSchema, fromTable, fromField, toSource, toSchema, toTable, toField, kind, detail, resolved);
    }

    @Test void nodeKeyRoundTripsThroughId() {
        var key = new LineageGraphStore.NodeKey(9201, "", "T_Order");
        assertEquals("9201::t_order", LineageGraphStore.NodeKey.id(key));
        assertEquals(key, LineageGraphStore.NodeKey.of("9201::T_Order"));
        assertEquals(new LineageGraphStore.NodeKey(9201, "public", "t_order"), LineageGraphStore.NodeKey.of("9201:PUBLIC:t_order"));
    }

    @Test void objectsMatchByKeywordAndCarrySourceAndSchema() {
        var all = store.objects("", 50);
        assertEquals(2, all.size());
        var rows = store.objects("客户", 50);
        assertEquals(1, rows.size());
        var customer = rows.get(0);
        assertEquals(customerObjectId, customer.objectId());
        assertEquals("客户表", customer.name());
        assertEquals("TABLE", customer.objectType());
        assertEquals(9202, customer.sourceId());
        assertEquals("客户库", customer.sourceName());
        assertEquals("", customer.schema());
        assertEquals("t_customer", customer.table());
        // 表名同样参与匹配
        assertEquals(1, store.objects("t_order", 50).size());
        assertTrue(store.objects("不存在的对象", 50).isEmpty());
    }

    @Test void edgesOfReturnsAnsweredEdgesIncludingUnresolvedAndSkipsStaleVersions() {
        var rows = store.edgesOf(Set.of(new LineageGraphStore.NodeKey(9201, "", "t_order"), new LineageGraphStore.NodeKey(9202, "", "t_customer")));
        assertEquals(3, rows.size());
        assertFalse(rows.stream().anyMatch(r -> "t_stale".equals(r.toId()) || r.toId().endsWith(":t_stale")));
        var unresolved = rows.stream().filter(r -> !r.resolved()).findFirst().orElseThrow();
        assertEquals("9202::t_customer", unresolved.fromId());
        assertEquals("9202::t_report", unresolved.toId());
        assertNull(unresolved.fromField());
        assertNull(unresolved.toField());
        assertEquals("UNRESOLVED", unresolved.kind());
        assertEquals("客户信息同步", unresolved.taskName());
        assertEquals(1, unresolved.taskVersion());
        var rename = rows.stream().filter(r -> "phone".equals(r.toField())).findFirst().orElseThrow();
        assertEquals("customer_phone", rename.fromField());
        assertEquals("RENAME", rename.kind());
        assertEquals("customer_phone → phone", rename.detail());
        assertTrue(rename.resolved());
        assertEquals(9301, rename.taskId());
    }

    @Test void edgesOfOnlyLooksAtRequestedNodesAndReturnsEmptyForUnknown() {
        var onlyReport = store.edgesOf(Set.of(new LineageGraphStore.NodeKey(9202, "", "t_report")));
        assertEquals(1, onlyReport.size());
        assertTrue(store.edgesOf(Set.of()).isEmpty());
        assertTrue(store.edgesOf(Set.of(new LineageGraphStore.NodeKey(9999, "", "t_missing"))).isEmpty());
    }

    @Test void schemaIsPartOfTheMatch() {
        insertEdge(9301, 1, 9201, "other", "t_order", "order_id", 9202, "other", "t_customer", "id", "DIRECT", "跨模式", true);
        var emptySchema = store.edgesOf(Set.of(new LineageGraphStore.NodeKey(9201, "", "t_order")));
        assertEquals(2, emptySchema.size());
        var otherSchema = store.edgesOf(Set.of(new LineageGraphStore.NodeKey(9201, "other", "t_order")));
        assertEquals(1, otherSchema.size());
        assertEquals("9202:other:t_customer", otherSchema.get(0).toId());
    }

    @Test void fieldsOfGroupsRegisteredColumnsAndToleratesUnknownObjects() {
        var fields = store.fieldsOf(List.of(customerObjectId));
        assertEquals(2, fields.get(customerObjectId).size());
        assertEquals("id", fields.get(customerObjectId).get(0).name());
        assertTrue(fields.get(customerObjectId).get(0).primaryKey());
        assertFalse(fields.get(customerObjectId).get(1).primaryKey());
        assertEquals("VARCHAR", fields.get(customerObjectId).get(1).type());
        assertTrue(store.fieldsOf(List.of(999999L)).isEmpty());
        assertEquals(2, store.fieldsOf(List.of(orderObjectId, customerObjectId)).size());
    }

    @Test void registeredObjectsAreLookedUpByKeyAndUnregisteredTablesAreAbsent() {
        var map = store.objectsByKey(Set.of(new LineageGraphStore.NodeKey(9201, "", "t_order"),
                new LineageGraphStore.NodeKey(9202, "", "t_customer"), new LineageGraphStore.NodeKey(9202, "", "t_report")));
        assertEquals(2, map.size());
        assertEquals("订单表", map.get(new LineageGraphStore.NodeKey(9201, "", "t_order")).name());
        assertNull(map.get(new LineageGraphStore.NodeKey(9202, "", "t_report")));
        assertTrue(store.objectsByKey(Set.of()).isEmpty());
    }

    @Test void fieldsInEdgesCollectsFieldNamesPerNodeForUnregisteredTables() {
        var keys = Set.of(new LineageGraphStore.NodeKey(9202, "", "t_report"));
        var reportFields = store.fieldsInEdges(keys);
        assertTrue(reportFields.isEmpty());
        var customerFields = store.fieldsInEdges(Set.of(new LineageGraphStore.NodeKey(9202, "", "t_customer")));
        assertTrue(customerFields.contains("phone"), customerFields.toString());
        assertTrue(customerFields.contains("id"), customerFields.toString());
    }

    @Test void linksReturnDistinctNodePairsForObjectCounts() {
        List<LineageGraphStore.Link> links = store.links();
        // 两条字段边指向同一对表 → 只算一条；旧版本的边不算
        assertEquals(2, links.size());
        var pair = new LineageGraphStore.Link(new LineageGraphStore.NodeKey(9201, "", "t_order"), new LineageGraphStore.NodeKey(9202, "", "t_customer"));
        assertTrue(links.contains(pair), links.toString());
        assertFalse(links.stream().anyMatch(l -> "t_stale".equals(l.to().table())));
    }

    @Test void edgesCarryTheirVersionSoTheUiCanShowIt() {
        Map<String, Integer> versions = new java.util.HashMap<>();
        store.edgesOf(Set.of(new LineageGraphStore.NodeKey(9201, "", "t_order"))).forEach(e -> versions.put(e.toId(), e.taskVersion()));
        assertEquals(1, versions.get("9202::t_customer"));
    }
}
