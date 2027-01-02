package com.example.governance.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.governance.workflow.OrchDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaskLineageParserTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static OrchDefinition def(String json) {
        try { return OrchDefinition.parse(MAPPER.readTree(json)); }
        catch (Exception ex) { throw new RuntimeException(ex); }
    }

    private static TaskLineageParser.FieldLookup columns(Map<String, List<String>> byTable) {
        return (sourceId, schema, table) -> byTable.getOrDefault(table.toLowerCase(), List.of());
    }

    private static TaskLineageParser.Edge only(List<TaskLineageParser.Edge> edges) {
        assertEquals(1, edges.size(), "edges=" + edges);
        return edges.get(0);
    }

    @Test
    void fieldMapCreatesRenameEdgeBetweenRegisteredColumns() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"orders"}},
                  {"id":"n_map","component":"transform.field-map","name":"映射","enabled":true,"config":{"mappings":[{"from":"customer_phone","to":"phone","targetType":"STRING"}]}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"customers"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_map"},{"id":"e2","from":"n_map","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of("orders", List.of("id", "customer_phone", "amount"))));
        var edge = only(edges);
        assertEquals(1, edge.sourceSourceId());
        assertEquals("orders", edge.sourceTable());
        assertEquals("customer_phone", edge.sourceField());
        assertEquals("customers", edge.targetTable());
        assertEquals("phone", edge.targetField());
        assertEquals("RENAME", edge.kind());
        assertTrue(edge.resolved());
        assertTrue(edge.detail().contains("字段映射 customer_phone → phone（STRING）"), edge.detail());
    }

    @Test
    void unregisteredTableWithoutMappingFallsBackToTableLevelEdge() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"public.orders"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":2,"table":"archive"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_sink"}]}""");
        var edge = only(TaskLineageParser.parse(definition, columns(Map.of())));
        assertEquals(1, edge.sourceSourceId());
        assertEquals("public", edge.sourceSchema());
        assertEquals("orders", edge.sourceTable());
        assertEquals(null, edge.sourceField());
        assertEquals(2, edge.targetSourceId());
        assertEquals("archive", edge.targetTable());
        assertEquals(null, edge.targetField());
        assertEquals("UNRESOLVED", edge.kind());
        assertFalse(edge.resolved());
    }

    @Test
    void explicitMappingResolvesFieldsEvenWithoutRegisteredColumns() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"orders"}},
                  {"id":"n_map","component":"transform.field-map","name":"映射","enabled":true,"config":{"mappings":[{"from":"customer_phone","to":"phone","targetType":"STRING"}]}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"customers"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_map"},{"id":"e2","from":"n_map","to":"n_sink"}]}""");
        var edge = only(TaskLineageParser.parse(definition, columns(Map.of())));
        assertEquals("customer_phone", edge.sourceField());
        assertEquals("phone", edge.targetField());
        assertEquals("RENAME", edge.kind());
        assertTrue(edge.resolved());
    }

    @Test
    void simpleSelectParsesAliasesAndExpressions() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"SQL","sql":"SELECT id, phone AS mobile, UPPER(name) AS uname FROM customers WHERE id > 0"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"customers_clean"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of()));
        assertEquals(3, edges.size(), "edges=" + edges);
        var byTarget = edges.stream().collect(java.util.stream.Collectors.toMap(TaskLineageParser.Edge::targetField, e -> e));
        assertEquals("id", byTarget.get("id").sourceField());
        assertEquals("DIRECT", byTarget.get("id").kind());
        assertEquals("phone", byTarget.get("mobile").sourceField());
        assertEquals("RENAME", byTarget.get("mobile").kind());
        assertEquals("name", byTarget.get("uname").sourceField());
        assertEquals("CALC", byTarget.get("uname").kind());
        assertTrue(byTarget.get("uname").detail().contains("SQL 表达式 uname = UPPER(name)"), byTarget.get("uname").detail());
        assertTrue(edges.stream().allMatch(e -> "customers".equals(e.sourceTable()) && "customers_clean".equals(e.targetTable())));
    }

    @Test
    void complexSqlFallsBackToTableLevelEdges() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"SQL","sql":"SELECT id FROM orders UNION SELECT id FROM returns"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"all_ids"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of()));
        assertEquals(2, edges.size(), "edges=" + edges);
        assertTrue(edges.stream().allMatch(e -> e.kind().equals("UNRESOLVED") && !e.resolved() && e.targetField() == null));
        assertEquals(java.util.Set.of("orders", "returns"), edges.stream().map(TaskLineageParser.Edge::sourceTable).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void calcTracksReferencedSourceField() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"orders"}},
                  {"id":"n_calc","component":"transform.calc","name":"计算","enabled":true,"config":{"field":"total","expression":"amount * 100"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"summary"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_calc"},{"id":"e2","from":"n_calc","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of("orders", List.of("id", "amount"))));
        var total = edges.stream().filter(e -> "total".equals(e.targetField())).findFirst().orElseThrow();
        assertEquals("amount", total.sourceField());
        assertEquals("CALC", total.kind());
        assertTrue(total.detail().contains("字段计算 total = amount * 100"), total.detail());
        assertTrue(edges.stream().anyMatch(e -> "id".equals(e.targetField()) && "DIRECT".equals(e.kind())));
    }

    @Test
    void maskAndCleanAnnotatePassthroughFields() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"customers"}},
                  {"id":"n_mask","component":"transform.mask","name":"脱敏","enabled":true,"config":{"field":"phone"}},
                  {"id":"n_clean","component":"transform.clean","name":"清洗","enabled":true,"config":{"operations":[{"op":"TRIM","fields":["name"]}]}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"customers_clean"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_mask"},{"id":"e2","from":"n_mask","to":"n_clean"},{"id":"e3","from":"n_clean","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of("customers", List.of("phone", "name"))));
        var phone = edges.stream().filter(e -> "phone".equals(e.targetField())).findFirst().orElseThrow();
        var name = edges.stream().filter(e -> "name".equals(e.targetField())).findFirst().orElseThrow();
        assertEquals("MASK", phone.kind());
        assertEquals("字段脱敏 phone", phone.detail());
        assertEquals("CLEAN", name.kind());
        assertTrue(name.detail().contains("TRIM(name)"), name.detail());
    }

    @Test
    void multiHopKeepsOriginalOriginAndCombinesSteps() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"orders"}},
                  {"id":"n_map","component":"transform.field-map","name":"映射","enabled":true,"config":{"mappings":[{"from":"customer_phone","to":"phone","targetType":"STRING"}]}},
                  {"id":"n_calc","component":"transform.calc","name":"计算","enabled":true,"config":{"field":"phone_dup","expression":"CONCAT(phone, '-x')"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"customers"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_map"},{"id":"e2","from":"n_map","to":"n_calc"},{"id":"e3","from":"n_calc","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of("orders", List.of("customer_phone"))));
        var dup = edges.stream().filter(e -> "phone_dup".equals(e.targetField())).findFirst().orElseThrow();
        assertEquals("orders", dup.sourceTable());
        assertEquals("customer_phone", dup.sourceField());
        assertEquals("CALC", dup.kind());
        assertTrue(dup.detail().contains("字段映射 customer_phone → phone（STRING）"), dup.detail());
        assertTrue(dup.detail().contains("字段计算 phone_dup = CONCAT(phone, '-x')"), dup.detail());
    }

    @Test
    void transformSqlSelectFeedsSink() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_sql","component":"transform.sql","name":"SQL","enabled":true,"config":{"sourceId":1,"sqlMode":"SELECT","sql":"SELECT id, phone AS p FROM t1"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"t2"}}
                ],"edges":[{"id":"e1","from":"n_sql","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of()));
        assertEquals(2, edges.size(), "edges=" + edges);
        assertTrue(edges.stream().anyMatch(e -> "t1".equals(e.sourceTable()) && "id".equals(e.sourceField()) && "t2".equals(e.targetTable()) && "id".equals(e.targetField())));
        assertTrue(edges.stream().anyMatch(e -> "t1".equals(e.sourceTable()) && "phone".equals(e.sourceField()) && "t2".equals(e.targetTable()) && "p".equals(e.targetField()) && "RENAME".equals(e.kind())));
    }

    @Test
    void dmlNodeEmitsTableLevelEdgeToWrittenTable() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"orders"}},
                  {"id":"n_sql","component":"transform.sql","name":"SQL","enabled":true,"config":{"sourceId":1,"sqlMode":"DML","sql":"INSERT INTO archive SELECT * FROM orders"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_sql"}]}""");
        var edge = only(TaskLineageParser.parse(definition, columns(Map.of())));
        assertEquals("orders", edge.sourceTable());
        assertEquals("archive", edge.targetTable());
        assertEquals("UNRESOLVED", edge.kind());
        assertFalse(edge.resolved());
    }

    @Test
    void disabledNodesAreIgnored() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_src","component":"source.mysql","name":"来源","enabled":true,"config":{"sourceId":1,"readMode":"TABLE","table":"orders"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":false,"config":{"sourceId":1,"table":"customers"}}
                ],"edges":[{"id":"e1","from":"n_src","to":"n_sink"}]}""");
        assertTrue(TaskLineageParser.parse(definition, columns(Map.of())).isEmpty());
    }

    /** 回归：字符串字面量曾以变长方式屏蔽，导致 FROM 下标错位、来源表被解析成关键字。 */
    @Test
    void sqlWithStringLiteralsKeepsSourceTableAndAliasesIntact() {
        var definition = def("""
                {"schemaVersion":1,"variables":[],"nodes":[
                  {"id":"n_sql","component":"transform.sql","name":"SQL","enabled":true,"config":{"sourceId":1,"sqlMode":"SELECT","sql":"SELECT DATE_FORMAT(etl_date,'%Y%m') AS stat_month, ROUND(AVG(yield_per_mu),2) AS avg_yield_per_mu, SUM(CASE WHEN flag='Y' THEN 1 ELSE 0 END) AS flag_count FROM dwd_yly_planting_detail GROUP BY DATE_FORMAT(etl_date,'%Y%m')"}},
                  {"id":"n_sink","component":"sink.mysql","name":"写入","enabled":true,"config":{"sourceId":1,"table":"dws_yly_region_month"}}
                ],"edges":[{"id":"e1","from":"n_sql","to":"n_sink"}]}""");
        var edges = TaskLineageParser.parse(definition, columns(Map.of()));
        assertTrue(edges.stream().allMatch(e -> "dwd_yly_planting_detail".equals(e.sourceTable())),
                "来源表解析错误: " + edges.stream().map(TaskLineageParser.Edge::sourceTable).toList());
        var byTarget = edges.stream().collect(java.util.stream.Collectors.toMap(TaskLineageParser.Edge::targetField, e -> e));
        assertEquals(java.util.List.of("stat_month", "avg_yield_per_mu", "flag_count"), java.util.List.copyOf(byTarget.keySet()));
        assertEquals("etl_date", byTarget.get("stat_month").sourceField());
        assertEquals("yield_per_mu", byTarget.get("avg_yield_per_mu").sourceField());
        assertEquals("flag", byTarget.get("flag_count").sourceField());
        assertTrue(edges.stream().allMatch(TaskLineageParser.Edge::resolved));
    }
}
