package com.example.governance.dataobject;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.driver.KingbaseProfile;
import com.example.governance.assets.driver.ProfileParams;
import com.example.governance.bi.engine.BiDialect;
import com.example.governance.bi.engine.BiSqlGuard;
import com.example.governance.serviceapi.ServiceDefinition;
import com.example.governance.serviceapi.ServiceDefinitionValidator;
import com.example.governance.serviceapi.ServiceInput;
import com.example.governance.serviceapi.ServiceQueryCompiler;
import com.example.governance.serviceapi.SqlDialectSupport;
import com.example.governance.serviceapi.SqlReadOnlyValidator;
import com.example.governance.workflow.OrchComponents;
import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.engine.camel.CamelRouteExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;

class KingbaseSupportTest {

    @Test
    void profileAndParams() {
        var p = new KingbaseProfile();
        assertEquals("KINGBASE:general", p.id());
        assertEquals("KINGBASE", p.type());
        assertEquals(54321, p.defaultPort());
        assertEquals("com.kingbase8.Driver", p.driverClassName());
        assertEquals("builtin-kingbase", p.defaultDriverKey());
        var d = new DataSourceDefinition("kb-db", p.id(), "localhost", 54321, "kingbase", "system");
        assertEquals("jdbc:kingbase8://localhost:54321/kingbase", p.jdbcUrl(d));
        assertDoesNotThrow(() -> ProfileParams.validate(p, Map.of(
            "connectTimeout", "5",
            "socketTimeout", "10",
            "sslmode", "require",
            "currentSchema", "public")));
        assertThrows(IllegalArgumentException.class, () -> ProfileParams.validate(p, Map.of("unknownParam", "1")));
        assertThrows(IllegalArgumentException.class, () -> ProfileParams.validate(p, Map.of("sslmode", "bogus")));
    }

    @Test
    void ddlAndPagination() throws Exception {
        var d = ObjectDialect.forProfile("KINGBASE:general");
        var id = new ObjectDialect.Field("id", "INTEGER", null, null, false, true, "主键");
        var name = new ObjectDialect.Field("name", "VARCHAR", 100, null, true, false, "名称");
        var before = new ObjectDialect.Table("public", "items", List.of(id));
        var after = new ObjectDialect.Table("public", "items", List.of(id, name));

        List<String> createStmts = d.createStatements(after);
        assertEquals(3, createStmts.size());
        assertTrue(createStmts.get(0).contains("\"public\".\"items\""));
        assertTrue(createStmts.get(0).contains("\"name\" VARCHAR(100)"));
        assertTrue(createStmts.get(1).contains("COMMENT ON COLUMN \"public\".\"items\".\"id\" IS '主键'"));

        List<ObjectDialect.Change> addChanges = d.planChanges(before, after);
        assertEquals(2, addChanges.size());
        assertTrue(addChanges.get(0).sql().contains("ADD COLUMN \"name\" VARCHAR(100)"));
        assertTrue(addChanges.get(1).sql().contains("COMMENT ON COLUMN"));

        var widened = new ObjectDialect.Table("public", "items", List.of(id, new ObjectDialect.Field("name", "VARCHAR", 200, null, false, false)));
        List<ObjectDialect.Change> modifyChanges = d.planChanges(after, widened);
        assertEquals(2, modifyChanges.size());
        assertTrue(modifyChanges.get(0).sql().contains("ALTER COLUMN \"name\" TYPE VARCHAR(200)"));
        assertTrue(modifyChanges.get(1).sql().contains("ALTER COLUMN \"name\" SET NOT NULL"));

        assertThrows(IllegalArgumentException.class, () -> d.quoteIdentifier("a".repeat(64)));

        var md = mock(DatabaseMetaData.class);
        when(md.getDatabaseProductName()).thenReturn("KingbaseES");
        var p = PreviewPagination.forDatabase(md);
        assertEquals("SELECT id FROM items LIMIT ? OFFSET ?", p.sql("SELECT id FROM items", List.of("id")));
        var st = mock(PreparedStatement.class);
        p.bind(st, 1, 20, 10);
        verify(st).setInt(1, 10);
        verify(st).setLong(2, 20);
    }

    @Test
    void workflowComponentsAndCamelSupport() throws Exception {
        assertTrue(OrchComponents.find("source.kingbase").isPresent());
        assertTrue(OrchComponents.find("sink.kingbase").isPresent());
        String json = """
            {"schemaVersion":1,"variables":[],"nodes":[
              {"id":"n_src","component":"source.kingbase","name":"金仓源","enabled":true,"position":{"x":0,"y":0},"timeoutSeconds":300,"config":{"sourceId":1,"readMode":"TABLE","table":"public.src_tbl","fetchSize":500}},
              {"id":"n_sink","component":"sink.kingbase","name":"金仓目标","enabled":true,"position":{"x":300,"y":0},"timeoutSeconds":300,"config":{"sourceId":2,"table":"public.dst_tbl","writeMode":"APPEND","batchSize":500}}
            ],"edges":[{"id":"e1","from":"n_src","fromPort":"out","to":"n_sink","toPort":"in","kind":"DATA"}]}
            """;
        OrchDefinition def = OrchDefinition.parse(new ObjectMapper().readTree(json));
        List<OrchDefinition.Issue> issues = def.validate(id -> Optional.of("KINGBASE"));
        assertTrue(issues.stream().noneMatch(i -> "ERROR".equals(i.severity())), () -> "Unexpected issues: " + issues);

        try (var camel = new DefaultCamelContext()) {
            var executor = new CamelRouteExecutor(camel, id -> null);
            assertTrue(executor.canExecute(def));
        }
    }

    @Test
    void serviceApiAndBiGuard() {
        assertEquals(ServiceQueryCompiler.Engine.KINGBASE, ServiceDefinitionValidator.engineFor("KINGBASE"));
        assertFalse(new SqlDialectSupport().isVerified(ServiceQueryCompiler.Engine.KINGBASE));
        assertTrue(new SqlDialectSupport(List.of("KINGBASE")).isVerified(ServiceQueryCompiler.Engine.KINGBASE));

        var table = new ServiceQueryCompiler.Table(ServiceQueryCompiler.Engine.KINGBASE, null, "public", "users", Set.of("id", "name"));
        var compiled = ServiceQueryCompiler.compile(
            table,
            List.of("id", "name"),
            List.of(new ServiceDefinition.Condition("name", "CONTAINS", "kw")),
            List.of(new ServiceDefinition.Sort("id", "ASC")),
            new ServiceInput.Parsed(2, 10, Map.of("kw", "a")));
        assertTrue(compiled.pageSql().contains("\"public\".\"users\""));
        assertTrue(compiled.pageSql().endsWith("LIMIT ? OFFSET ?"));
        assertEquals(List.of("%a%", 10, 10L), compiled.pageValues());

        var allowed = List.of(new SqlReadOnlyValidator.AllowedTable(
            ServiceQueryCompiler.Engine.KINGBASE, null, "public", "users", Set.of("id", "name")));
        var validated = SqlReadOnlyValidator.validate(
            "SELECT u.ID, u.NAME FROM PUBLIC.USERS u WHERE u.ID = :uid ORDER BY u.ID ASC",
            ServiceQueryCompiler.Engine.KINGBASE, "public", allowed, Set.of("uid"));
        assertEquals(List.of("id", "name"), validated.outputColumns());
        var paged = SqlReadOnlyValidator.compilePaged(
            validated, ServiceQueryCompiler.Engine.KINGBASE, new ServiceInput.Parsed(2, 5, Map.of("uid", 42)));
        assertTrue(paged.pageSql().endsWith("LIMIT ? OFFSET ?"));
        assertEquals(List.of(42, 5, 5L), paged.pageValues());

        assertEquals(BiDialect.POSTGRESQL, BiDialect.fromSourceType("KINGBASE"));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.validateAndBindSql("SELECT SYS_SLEEP(1)", BiDialect.POSTGRESQL, List.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.validateAndBindSql("SELECT SYS_READ_FILE('/etc/passwd')", BiDialect.POSTGRESQL, List.of(), Map.of()));
    }
}
