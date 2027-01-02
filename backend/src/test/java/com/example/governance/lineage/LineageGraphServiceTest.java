package com.example.governance.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.governance.dataobject.ObjectStore;
import com.example.governance.workflow.OrchFixtures;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** 图组装：无向跳数、表级合并、未登记节点、未解析边、截断、字段两档与任务视图。 */
class LineageGraphServiceTest {
    private JdbcTemplate jdbc;
    private LineageGraphService service;
    private long aObjectId;
    private long bObjectId;
    private long cObjectId;

    @BeforeEach void setUp() {
        jdbc = new JdbcTemplate(OrchFixtures.h2());
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9401,'主库','MYSQL','MYSQL:8.x','localhost',3306,'test','u','c')");
        var objects = new ObjectStore(jdbc);
        long dir = objects.createDirectory("血缘图组装", null);
        aObjectId = objects.register(dir, new ObjectStore.Identity(9401, "", "", "t_a", "TABLE"), "A 表", "",
                List.of(new ObjectStore.Field(1, "a_id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "a_name", "VARCHAR", 32, null, "YES", "NO", null)));
        bObjectId = objects.register(dir, new ObjectStore.Identity(9401, "", "", "t_b", "TABLE"), "B 表", "",
                List.of(new ObjectStore.Field(1, "b_id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "b_name", "VARCHAR", 32, null, "YES", "NO", null)));
        cObjectId = objects.register(dir, new ObjectStore.Identity(9401, "", "", "t_c", "TABLE"), "C 表", "",
                List.of(new ObjectStore.Field(1, "c_id", "BIGINT", null, null, "NO", "YES", null),
                        new ObjectStore.Field(2, "c_name", "VARCHAR", 32, null, "YES", "NO", null)));
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9501,'A 到 B','ORCH',1)");
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9502,'B 到 C','ORCH',1)");
        insertEdge(9501, 9401, "t_a", "a_id", 9401, "t_b", "b_id", "DIRECT", "a_id → b_id", true);
        insertEdge(9501, 9401, "t_a", "a_name", 9401, "t_b", "b_name", "RENAME", "a_name → b_name", true);
        insertEdge(9502, 9401, "t_b", "b_id", 9401, "t_c", "c_id", "CAST", "b_id → c_id", true);
        service = new LineageGraphService(jdbc, new LineageGraphStore(jdbc), new TaskLineageStore(jdbc));
    }

    private void insertEdge(long taskId, long fromSource, String fromTable, String fromField,
                            long toSource, String toTable, String toField, String kind, String detail, boolean resolved) {
        jdbc.update("INSERT INTO task_field_lineage(task_id,task_version,source_source_id,source_schema,source_table,source_field," +
                        "target_source_id,target_schema,target_table,target_field,transform_kind,detail,resolved) VALUES (?,1,?,?,?,?,?,?,?,?,?,?,?)",
                taskId, fromSource, "", fromTable, fromField, toSource, "", toTable, toField, kind, detail, resolved);
    }

    private LineageGraphService.NodeView node(LineageGraphService.GraphView graph, String table) {
        return graph.nodes().stream().filter(n -> table.equals(n.table())).findFirst().orElseThrow();
    }

    @Test void objectsListMarksLinkedObjectsAndCountsBothDirections() {
        var rows = service.objects("");
        assertEquals(3, rows.size());
        var a = rows.stream().filter(o -> o.objectId() == aObjectId).findFirst().orElseThrow();
        assertEquals("A 表", a.name());
        assertEquals("主库", a.sourceName());
        assertEquals(2, a.fieldCount());
        assertEquals(0, a.upstreamObjectCount());
        assertEquals(1, a.downstreamObjectCount());
        assertTrue(a.linked());
        var b = rows.stream().filter(o -> o.objectId() == bObjectId).findFirst().orElseThrow();
        assertEquals(1, b.upstreamObjectCount());
        assertEquals(1, b.downstreamObjectCount());
        // 排序：有血缘的在前，上下游总数多的在前（B 上 1 下 1 排第一）
        assertEquals(bObjectId, rows.get(0).objectId());
        assertEquals(aObjectId, rows.get(1).objectId());
        assertEquals(cObjectId, rows.get(2).objectId());
        // 关键字过滤
        assertEquals(1, service.objects("C 表").size());
    }

    @Test void graphExpandsBothDirectionsWithUndirectedHops() {
        var graph = service.graph(bObjectId, "field", "1");
        assertEquals(LineageGraphStore.NodeKey.id(new LineageGraphStore.NodeKey(9401, "", "t_b")), graph.center());
        assertEquals(3, graph.nodes().size());
        // B 的 1 跳范围内：A→B 两条字段边 + B→C 一条
        assertEquals(3, graph.edges().size());
        assertFalse(graph.truncated());
        assertEquals(0, node(graph, "t_b").hops());
        // A 是上游、C 是下游，无向 1 跳都算 1
        assertEquals(1, node(graph, "t_a").hops());
        assertEquals(1, node(graph, "t_c").hops());
        assertEquals(bObjectId, node(graph, "t_b").objectId());
        assertTrue(node(graph, "t_b").registered());
    }

    @Test void graphDepthOneDoesNotReachTwoHops() {
        var graph = service.graph(aObjectId, "field", "1");
        assertEquals(2, graph.nodes().size());
        assertEquals(2, graph.edges().size());
        assertEquals(1, node(graph, "t_b").hops());
        var deeper = service.graph(aObjectId, "field", "2");
        assertEquals(3, deeper.nodes().size());
        assertEquals(3, deeper.edges().size());
        assertEquals(2, node(deeper, "t_c").hops());
        // all 与 2 等价（链只有 2 跳）
        assertEquals(3, service.graph(aObjectId, "field", "all").nodes().size());
    }

    @Test void fieldLevelEdgesExposeKindsAndFieldNames() {
        var graph = service.graph(aObjectId, "field", "1");
        var direct = graph.edges().stream().filter(e -> "a_id".equals(e.fromField())).findFirst().orElseThrow();
        assertEquals("b_id", direct.toField());
        assertEquals("DIRECT", direct.kind());
        assertEquals("A 到 B", direct.taskName());
        assertEquals(1, direct.taskVersion());
        assertTrue(direct.resolved());
        assertNull(direct.fieldCount());
        assertEquals(2, graph.nodes().stream().filter(n -> "t_a".equals(n.table())).findFirst().orElseThrow().fields().size());
        assertTrue(node(graph, "t_a").fields().stream().filter(f -> "a_id".equals(f.name())).findFirst().orElseThrow().hasLineage());
        assertTrue(node(graph, "t_a").fields().stream().filter(f -> "a_id".equals(f.name())).findFirst().orElseThrow().primaryKey());
    }

    @Test void tableLevelMergesEdgesPerTaskAndCountsKinds() {
        var graph = service.graph(bObjectId, "table", "all");
        assertEquals(2, graph.edges().size());
        var aToB = graph.edges().stream().filter(e -> e.from().endsWith(":t_a")).findFirst().orElseThrow();
        assertNull(aToB.fromField());
        assertNull(aToB.toField());
        assertEquals(2, aToB.fieldCount());
        assertEquals(2, aToB.kinds().get("DIRECT") + aToB.kinds().get("RENAME"));
        assertTrue(aToB.resolved());
        assertEquals(9501, aToB.taskId());
        // 表级不返回字段
        assertTrue(graph.nodes().stream().allMatch(n -> n.fields().isEmpty()));
    }

    @Test void unresolvedEdgesStayInTheGraphWithoutFieldNames() {
        insertEdge(9502, 9401, "t_c", null, 9401, "t_mart", null, "UNRESOLVED", "SQL 脚本写入，字段未解析", false);
        var graph = service.graph(cObjectId, "field", "1");
        var unresolved = graph.edges().stream().filter(e -> !e.resolved()).findFirst().orElseThrow();
        assertNull(unresolved.fromField());
        assertNull(unresolved.toField());
        assertEquals("UNRESOLVED", unresolved.kind());
        var mart = node(graph, "t_mart");
        assertFalse(mart.registered());
        assertNull(mart.objectId());
        assertEquals("t_mart", mart.name());
        // 未登记节点靠边里的字段名给字段列表；未解析边没有字段名，因此没有字段
        assertTrue(mart.fields().isEmpty());
        // 表级也保留未解析边（前端画虚线）
        var tableGraph = service.graph(cObjectId, "table", "1");
        assertTrue(tableGraph.edges().stream().anyMatch(e -> !e.resolved()));
    }

    @Test void unregisteredTableFieldsComeFromEdges() {
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9503,'写外部表','ORCH',1)");
        insertEdge(9503, 9401, "t_c", "c_name", 9401, "t_external", "ext_name", "DIRECT", "c_name → ext_name", true);
        var graph = service.graph(cObjectId, "field", "1");
        var external = node(graph, "t_external");
        assertFalse(external.registered());
        assertEquals(1, external.fields().size());
        assertEquals("ext_name", external.fields().get(0).name());
        assertEquals("", external.fields().get(0).type());
        assertTrue(external.fields().get(0).hasLineage());
    }

    @Test void largeGraphIsTruncatedToNodeLimit() {
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9504,'扇出','ORCH',1)");
        for (int i = 0; i < 70; i++) {
            insertEdge(9504, 9401, "t_a", "a_id", 9401, "fan_" + i, "f_id", "DIRECT", "扇出", true);
        }
        var graph = service.graph(aObjectId, "field", "1");
        assertTrue(graph.truncated());
        assertTrue(graph.nodes().size() <= 60, "nodes=" + graph.nodes().size());
        assertEquals(0, node(graph, "t_a").hops());
    }

    @Test void missingObjectReturnsEmpty() {
        assertNull(service.graph(999999L, "field", "1"));
        assertNull(service.field(999999L, "a_id", "1"));
        assertNull(service.task(999999L));
    }

    @Test void fieldDetailOneHopOnlyReturnsDirectNeighbours() {
        var oneHop = service.field(bObjectId, "b_id", "1");
        assertEquals("b_id", oneHop.field());
        assertEquals("BIGINT", oneHop.type());
        assertEquals(1, oneHop.maxDepth());
        assertEquals(1, oneHop.upstream().size());
        assertEquals(1, oneHop.downstream().size());
        var up = oneHop.upstream().get(0);
        assertEquals("a_id", up.counterpartField());
        assertEquals(1, up.hops());
        assertEquals("A 表", up.node().name());
        assertTrue(up.node().registered());
        assertEquals("DIRECT", up.kind());
        assertEquals("c_id", oneHop.downstream().get(0).counterpartField());
        assertEquals("CAST", oneHop.downstream().get(0).kind());
    }

    @Test void fieldDetailAllWalksTheWholeChainWithHops() {
        // C 是最末端：只有上游
        var leaf = service.field(cObjectId, "c_id", "1");
        assertEquals(1, leaf.upstream().size());
        assertEquals(0, leaf.downstream().size());

        var chain = service.field(bObjectId, "b_id", "all");
        assertEquals(1, chain.upstream().size());
        assertEquals(1, chain.downstream().size());
        assertEquals(1, chain.downstream().get(0).hops());
        assertEquals("c_id", chain.downstream().get(0).counterpartField());

        var deeper = service.field(aObjectId, "a_id", "all");
        assertEquals(0, deeper.upstream().size());
        assertEquals(2, deeper.downstream().size());
        assertEquals(1, deeper.downstream().get(0).hops());
        assertEquals("b_id", deeper.downstream().get(0).counterpartField());
        assertEquals(2, deeper.downstream().get(1).hops());
        assertEquals("c_id", deeper.downstream().get(1).counterpartField());
        assertEquals(2, deeper.maxDepth());
    }

    @Test void fieldDetailStopsAtUnresolvedEdge() {
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9506,'脚本写入','ORCH',1)");
        insertEdge(9506, 9401, "t_b", "b_id", 9401, "t_x", null, "UNRESOLVED", "SQL 脚本写入，字段未解析", false);
        var detail = service.field(bObjectId, "b_id", "all");
        assertTrue(detail.stoppedByUnresolved());
        // 未解析的目标表不进字段明细（没有字段名可比对），但 c_id 这条正常链路照旧
        assertTrue(detail.downstream().stream().noneMatch(s -> "t_x".equals(s.node().table())), detail.downstream().toString());
        assertEquals(1, detail.downstream().size());
    }

    @Test void fieldDetailDeduplicatesTheSameCounterpartReachedTwice() {
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9507,'并行写入','ORCH',1)");
        insertEdge(9507, 9401, "t_b", "b_id", 9401, "t_c", "c_id", "DIRECT", "b_id → c_id", true);
        var detail = service.field(bObjectId, "b_id", "1");
        assertEquals(1, detail.downstream().size());
    }

    @Test void fieldDetailKeepsEntriesForFieldsMissingFromTheCurrentStructure() {
        var detail = service.field(bObjectId, "removed_field", "1");
        assertEquals("removed_field", detail.field());
        assertEquals("", detail.type());
        assertTrue(detail.upstream().isEmpty());
    }

    @Test void taskViewListsEdgesWithNodeBriefs() {
        var task = service.task(9501);
        assertEquals(9501, task.taskId());
        assertEquals("A 到 B", task.taskName());
        assertEquals(1, task.taskVersion());
        assertEquals(1, task.sourceObjectCount());
        assertEquals(1, task.targetObjectCount());
        assertEquals(2, task.edges().size());
        var edge = task.edges().stream().filter(e -> "a_name".equals(e.fromField())).findFirst().orElseThrow();
        assertEquals("t_a", edge.from().table());
        assertEquals(aObjectId, edge.from().objectId());
        assertEquals("A 表", edge.from().name());
        assertEquals("RENAME", edge.kind());
        assertEquals("b_name", edge.toField());
    }

    @Test void taskViewKeepsUnregisteredTargets() {
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (9508,'写未登记表','ORCH',1)");
        insertEdge(9508, 9401, "t_c", "c_id", 9401, "t_ghost", "g_id", "DIRECT", "c_id → g_id", true);
        var task = service.task(9508);
        assertFalse(task.edges().get(0).to().registered());
        assertEquals("t_ghost", task.edges().get(0).to().table());
        assertNull(task.edges().get(0).to().objectId());
        assertEquals(1, Optional.ofNullable(task.targetObjectCount()).orElse(1));
    }
}
