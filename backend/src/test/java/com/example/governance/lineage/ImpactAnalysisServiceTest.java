package com.example.governance.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.governance.dataobject.ObjectStore;
import com.example.governance.workflow.OrchFixtures;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 影响分析：分层 BFS、转换类型在遍历中过滤、未解析边不跨越、截断与统计口径。
 *
 * <p>fixture 拓扑（A 为分析起点）：</p>
 * <pre>
 *   t_a --MASK(task 9601)--&gt; t_b --CALC(task 9601)--&gt; t_c
 *   t_a --DIRECT(task 9602)--&gt; t_d
 * </pre>
 */
class ImpactAnalysisServiceTest {
    private static final List<String> ALL_KINDS = List.of("DIRECT", "RENAME", "CAST", "CALC", "CLEAN", "MASK", "UNRESOLVED");

    private JdbcTemplate jdbc;
    private ImpactAnalysisService service;
    private long aObjectId;
    private long bObjectId;
    private long cObjectId;
    private long dObjectId;

    @BeforeEach void setUp() {
        jdbc = new JdbcTemplate(OrchFixtures.h2());
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) " +
                "VALUES (9401,'主库','MYSQL','MYSQL:8.x','localhost',3306,'test','u','c')");
        var objects = new ObjectStore(jdbc);
        long dir = objects.createDirectory("影响分析", null);
        aObjectId = register(objects, dir, "t_a", "A 表", "a_id");
        bObjectId = register(objects, dir, "t_b", "B 表", "b_id");
        cObjectId = register(objects, dir, "t_c", "C 表", "c_id");
        dObjectId = register(objects, dir, "t_d", "D 表", "d_id");
        task(9601, "主链路");
        task(9602, "旁路");
        edge(9601, "t_a", "a_id", "t_b", "b_id", "MASK", "a_id 脱敏为 b_id", true);
        edge(9601, "t_b", "b_id", "t_c", "c_id", "CALC", "b_id 参与计算", true);
        edge(9602, "t_a", "a_id", "t_d", "d_id", "DIRECT", "a_id → d_id", true);
        service = new ImpactAnalysisService(new LineageGraphStore(jdbc));
    }

    private long register(ObjectStore objects, long dir, String table, String name, String field) {
        return objects.register(dir, new ObjectStore.Identity(9401, "", "", table, "TABLE"), name, "",
                List.of(new ObjectStore.Field(1, field, "BIGINT", null, null, "NO", "YES", null)));
    }

    private void task(long id, String name) {
        jdbc.update("INSERT INTO processing_tasks(id,name,task_type,current_version) VALUES (?,?,'ORCH',1)", id, name);
    }

    private void edge(long taskId, String fromTable, String fromField, String toTable, String toField,
                      String kind, String detail, boolean resolved) {
        jdbc.update("INSERT INTO task_field_lineage(task_id,task_version,source_source_id,source_schema,source_table,source_field," +
                        "target_source_id,target_schema,target_table,target_field,transform_kind,detail,resolved) VALUES (?,1,9401,'',?,?,9401,'',?,?,?,?,?)",
                taskId, fromTable, fromField, toTable, toField, kind, detail, resolved);
    }

    private ImpactAnalysisService.ImpactRow row(ImpactAnalysisService.ImpactView view, String table) {
        return view.rows().stream().filter(r -> table.equals(r.node().table())).findFirst().orElseThrow();
    }

    private ImpactAnalysisService.ImpactView down(long objectId) {
        return service.analyze(objectId, null, "down", "all", ALL_KINDS, "table", "", 10000);
    }

    @Test void tableLevelWalksTheWholeChainWithHops() {
        var view = down(aObjectId);
        assertEquals(aObjectId, view.objectId());
        assertEquals("A 表", view.objectName());
        assertEquals("t_a", view.table());
        assertEquals("table", view.level());
        assertEquals("down", view.direction());
        assertEquals("all", view.maxDepth());
        assertEquals(3, view.total());
        assertFalse(view.truncated());
        assertEquals(3, view.rows().size());
        assertEquals(0, view.unresolvedCount());
        // 两个任务参与：主链路（B、C）与旁路（D）
        assertEquals(2, view.taskCount());
        // 排序：层级升序 → 对象名 → 字段名
        assertEquals("t_b", view.rows().get(0).node().table());
        assertEquals("t_d", view.rows().get(1).node().table());
        assertEquals("t_c", view.rows().get(2).node().table());
        assertEquals(1, row(view, "t_b").hops());
        assertEquals(1, row(view, "t_d").hops());
        assertEquals(2, row(view, "t_c").hops());
        assertEquals("主链路", row(view, "t_b").taskName());
        assertEquals(1, row(view, "t_b").taskVersion());
        assertEquals(9601L, row(view, "t_b").taskId());
        assertEquals(bObjectId, row(view, "t_b").node().objectId());
        assertTrue(row(view, "t_b").node().registered());
        assertEquals("t_a → t_b", row(view, "t_b").path());
        assertEquals(1, row(view, "t_b").pathCount());
        assertEquals(Map.of("MASK", 1), row(view, "t_b").kinds());
    }

    @Test void kindsFilterBlocksTraversalInsteadOfOnlyHidingRows() {
        // B 是靠 MASK 到达的：只要 CALC，B 就不可通行，C 因此也进不来
        var onlyCalc = service.analyze(aObjectId, null, "down", "all", List.of("CALC"), "table", "", 10000);
        assertEquals(0, onlyCalc.total(), onlyCalc.rows().toString());

        // 从 B 出发、只要 CALC：C 到达，A 不在（方向是下游）
        var fromB = service.analyze(bObjectId, null, "down", "all", List.of("CALC"), "table", "", 10000);
        assertEquals(1, fromB.total());
        assertEquals("t_c", fromB.rows().get(0).node().table());

        // 直通类型只留下 D
        var onlyDirect = service.analyze(aObjectId, null, "down", "all", List.of("DIRECT"), "table", "", 10000);
        assertEquals(1, onlyDirect.total());
        assertEquals("t_d", onlyDirect.rows().get(0).node().table());
    }

    @Test void maxDepthCapsTheNumberOfHops() {
        var one = service.analyze(aObjectId, null, "down", "1", ALL_KINDS, "table", "", 10000);
        assertEquals(2, one.total());
        assertEquals("1", one.maxDepth());
        assertEquals(List.of("t_b", "t_d"), one.rows().stream().map(r -> r.node().table()).toList());
        var two = service.analyze(aObjectId, null, "down", "2", ALL_KINDS, "table", "", 10000);
        assertEquals(3, two.total());
    }

    @Test void upstreamDirectionWalksTheChainBackwards() {
        var view = service.analyze(cObjectId, null, "up", "all", ALL_KINDS, "table", "", 10000);
        assertEquals(2, view.total());
        assertEquals("up", view.direction());
        assertEquals("t_b", row(view, "t_b").node().table());
        assertEquals(1, row(view, "t_b").hops());
        assertEquals(2, row(view, "t_a").hops());
        // 双向从 B 出发：A（上）与 C（下）都是 1 跳，A 的旁路 D 在 2 跳被继续走到
        var both = service.analyze(bObjectId, null, "both", "all", ALL_KINDS, "table", "", 10000);
        assertEquals(3, both.total());
        assertEquals(1, row(both, "t_a").hops());
        assertEquals(1, row(both, "t_c").hops());
        assertEquals(2, row(both, "t_d").hops());
    }

    @Test void sameNodeReachedTwiceIsReportedOnceWithExtraPathCount() {
        task(9603, "二次写入");
        edge(9603, "t_a", "a_id", "t_d", "d_id", "CAST", "a_id 转成字符串", true);
        var view = down(aObjectId);
        var dRows = view.rows().stream().filter(r -> "t_d".equals(r.node().table())).toList();
        assertEquals(1, dRows.size());
        assertEquals(1, dRows.get(0).hops());
        assertEquals(2, dRows.get(0).pathCount());
        assertEquals(2, dRows.get(0).kinds().get("DIRECT") + dRows.get(0).kinds().get("CAST"));
        assertEquals(3, view.total());
    }

    @Test void unresolvedEdgesAreListedButNotCrossed() {
        task(9604, "脚本写入");
        task(9605, "下游加工");
        jdbc.update("INSERT INTO task_field_lineage(task_id,task_version,source_source_id,source_schema,source_table,source_field," +
                "target_source_id,target_schema,target_table,target_field,transform_kind,detail,resolved) VALUES (9604,1,9401,'','t_b','b_id',9401,'','t_x',NULL,'UNRESOLVED','SQL 脚本写入，字段未解析',FALSE)");
        edge(9605, "t_x", "x_id", "t_y", "y_id", "DIRECT", "x_id → y_id", true);

        var view = down(aObjectId);
        var x = row(view, "t_x");
        assertEquals(2, x.hops());
        assertFalse(x.resolved());
        assertFalse(x.node().registered());
        assertNull(x.node().objectId());
        assertEquals("t_x", x.node().name());
        assertEquals(1, view.unresolvedCount());
        assertTrue(view.rows().stream().noneMatch(r -> "t_y".equals(r.node().table())), "未解析边不可跨越");
        assertEquals(4, view.total());
    }

    @Test void rowsAreTruncatedButTotalStaysTruthful() {
        var view = service.analyze(aObjectId, null, "down", "all", ALL_KINDS, "table", "", 2);
        assertTrue(view.truncated());
        assertEquals(2, view.rows().size());
        assertEquals(3, view.total());
    }

    @Test void fieldLevelReportsFieldsAndFullPath() {
        var view = service.analyze(aObjectId, "a_id", "down", "all", ALL_KINDS, "field", "", 10000);
        assertEquals("field", view.level());
        assertEquals("a_id", view.field());
        assertEquals(3, view.total());
        var b = row(view, "t_b");
        assertEquals("b_id", b.field());
        assertEquals("a_id", b.viaField());
        assertEquals(1, b.hops());
        assertEquals("t_a.a_id → t_b.b_id", b.path());
        var c = row(view, "t_c");
        assertEquals("c_id", c.field());
        assertEquals(2, c.hops());
        assertEquals("t_a.a_id → t_b.b_id → t_c.c_id", c.path());
        assertEquals(Map.of("CALC", 1), c.kinds());
    }

    @Test void keywordFiltersRowsWithoutChangingTraversal() {
        var view = service.analyze(aObjectId, null, "down", "all", ALL_KINDS, "table", "T_B", 10000);
        assertEquals(1, view.total());
        assertEquals("t_b", view.rows().get(0).node().table());
        var byName = service.analyze(aObjectId, null, "down", "all", ALL_KINDS, "table", "D 表", 10000);
        assertEquals(1, byName.total());
    }

    @Test void missingObjectAndFieldLevelWithoutFieldAreRejected() {
        assertNull(service.analyze(999999L, null, "down", "all", ALL_KINDS, "table", "", 10000));
        assertThrows(IllegalArgumentException.class,
                () -> service.analyze(aObjectId, " ", "down", "all", ALL_KINDS, "field", "", 10000));
        assertThrows(IllegalArgumentException.class,
                () -> service.analyze(aObjectId, null, "sideways", "all", ALL_KINDS, "table", "", 10000));
        assertThrows(IllegalArgumentException.class,
                () -> service.analyze(aObjectId, null, "down", "all", List.of("FOO"), "table", "", 10000));
    }
}
