package com.example.governance.dataobject;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.governance.assets.DataSourceDefinition;
import com.example.governance.assets.driver.DamengProfile;
import com.example.governance.assets.driver.ProfileParams;
import com.example.governance.bi.engine.BiDialect;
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

class DamengSupportTest {

    @Test
    void profileAndParams() {
        var p = new DamengProfile();
        assertEquals("DAMENG:general", p.id());
        assertEquals("DAMENG", p.type());
        assertEquals(5236, p.defaultPort());
        assertEquals("dm.jdbc.driver.DmDriver", p.driverClassName());
        assertEquals("builtin-dameng", p.defaultDriverKey());
        var d = new DataSourceDefinition("dm-db", p.id(), "localhost", 5236, "SYSDBA", "SYSDBA");
        assertEquals("jdbc:dm://localhost:5236?schema=SYSDBA", p.jdbcUrl(d));
        assertDoesNotThrow(() -> ProfileParams.validate(p, Map.of("connectTimeout", "5000", "socketTimeout", "10000")));
        assertThrows(IllegalArgumentException.class, () -> ProfileParams.validate(p, Map.of("unknownParam", "1")));
    }

    @Test
    void ddlAndPagination() throws Exception {
        var d = ObjectDialect.forProfile("DAMENG:general");
        var id = new ObjectDialect.Field("id", "INT", null, null, false, true, "主键");
        var name = new ObjectDialect.Field("name", "VARCHAR", 100, null, true, false, "名称");
        var before = new ObjectDialect.Table("SYSDBA", "items", List.of(id));
        var after = new ObjectDialect.Table("SYSDBA", "items", List.of(id, name));

        List<String> createStmts = d.createStatements(after);
        assertEquals(3, createStmts.size());
        assertTrue(createStmts.get(0).contains("\"SYSDBA\".\"items\""));
        assertTrue(createStmts.get(0).contains("\"name\" VARCHAR(100)"));
        assertTrue(createStmts.get(1).contains("COMMENT ON COLUMN \"SYSDBA\".\"items\".\"id\" IS '主键'"));
        assertTrue(createStmts.get(2).contains("COMMENT ON COLUMN \"SYSDBA\".\"items\".\"name\" IS '名称'"));

        List<ObjectDialect.Change> addChanges = d.planChanges(before, after);
        assertEquals(2, addChanges.size());
        assertTrue(addChanges.get(0).sql().contains("ADD COLUMN \"name\" VARCHAR(100)"));
        assertTrue(addChanges.get(1).sql().contains("COMMENT ON COLUMN"));

        var widened = new ObjectDialect.Table("SYSDBA", "items", List.of(id, new ObjectDialect.Field("name", "VARCHAR", 200, null, false, false)));
        List<ObjectDialect.Change> modifyChanges = d.planChanges(after, widened);
        assertEquals(1, modifyChanges.size());
        assertTrue(modifyChanges.get(0).sql().contains("MODIFY (\"name\" VARCHAR(200) NOT NULL)"));

        assertThrows(IllegalArgumentException.class, () -> d.createTable(
            new ObjectDialect.Table("SYSDBA", "items", List.of(new ObjectDialect.Field("c", "DECIMAL", 39, 0, true, false)))));
        assertThrows(IllegalArgumentException.class, () -> d.createTable(
            new ObjectDialect.Table("SYSDBA", "items", List.of(new ObjectDialect.Field("c", "VARCHAR", 4001, null, true, false)))));

        var md = mock(DatabaseMetaData.class);
        when(md.getDatabaseProductName()).thenReturn("DM DBMS");
        var p = PreviewPagination.forDatabase(md);
        assertEquals("SELECT id FROM items LIMIT ? OFFSET ?", p.sql("SELECT id FROM items", List.of("id")));
        var st = mock(PreparedStatement.class);
        p.bind(st, 1, 30, 10);
        verify(st).setInt(1, 10);
        verify(st).setLong(2, 30);
    }

    @Test
    void workflowComponentsAndCamelSupport() throws Exception {
        assertTrue(OrchComponents.find("source.dameng").isPresent());
        assertTrue(OrchComponents.find("sink.dameng").isPresent());
        String json = """
            {"schemaVersion":1,"variables":[],"nodes":[
              {"id":"n_src","component":"source.dameng","name":"达梦源","enabled":true,"position":{"x":0,"y":0},"timeoutSeconds":300,"config":{"sourceId":1,"readMode":"TABLE","table":"SYSDBA.SRC_TBL","fetchSize":500}},
              {"id":"n_sink","component":"sink.dameng","name":"达梦目标","enabled":true,"position":{"x":300,"y":0},"timeoutSeconds":300,"config":{"sourceId":2,"table":"SYSDBA.DST_TBL","writeMode":"APPEND","batchSize":500}}
            ],"edges":[{"id":"e1","from":"n_src","fromPort":"out","to":"n_sink","toPort":"in","kind":"DATA"}]}
            """;
        OrchDefinition def = OrchDefinition.parse(new ObjectMapper().readTree(json));
        List<OrchDefinition.Issue> issues = def.validate(id -> Optional.of("DAMENG"));
        assertTrue(issues.stream().noneMatch(i -> "ERROR".equals(i.severity())), () -> "Unexpected issues: " + issues);

        try (var camel = new DefaultCamelContext()) {
            var executor = new CamelRouteExecutor(camel, id -> null);
            assertTrue(executor.canExecute(def));
        }
    }

    @Test
    void serviceApiAndBiDialect() {
        assertEquals(ServiceQueryCompiler.Engine.DAMENG, ServiceDefinitionValidator.engineFor("DAMENG"));
        assertFalse(new SqlDialectSupport().isVerified(ServiceQueryCompiler.Engine.DAMENG));
        assertTrue(new SqlDialectSupport(List.of("DAMENG")).isVerified(ServiceQueryCompiler.Engine.DAMENG));

        var table = new ServiceQueryCompiler.Table(ServiceQueryCompiler.Engine.DAMENG, null, "SYSDBA", "USERS", Set.of("ID", "NAME"));
        var compiled = ServiceQueryCompiler.compile(
            table,
            List.of("ID", "NAME"),
            List.of(new ServiceDefinition.Condition("NAME", "CONTAINS", "kw")),
            List.of(new ServiceDefinition.Sort("ID", "ASC")),
            new ServiceInput.Parsed(2, 10, Map.of("kw", "a")));
        assertTrue(compiled.pageSql().contains("\"SYSDBA\".\"USERS\""));
        assertTrue(compiled.pageSql().endsWith("LIMIT ? OFFSET ?"));
        assertEquals(List.of("%a%", 10, 10L), compiled.pageValues());

        var allowed = List.of(new SqlReadOnlyValidator.AllowedTable(
            ServiceQueryCompiler.Engine.DAMENG, null, "SYSDBA", "USERS", Set.of("ID", "NAME")));
        var validated = SqlReadOnlyValidator.validate(
            "SELECT u.id, u.name FROM sysdba.users u WHERE u.id = :uid ORDER BY u.id ASC",
            ServiceQueryCompiler.Engine.DAMENG, "SYSDBA", allowed, Set.of("uid"));
        assertEquals(List.of("ID", "NAME"), validated.outputColumns());
        var paged = SqlReadOnlyValidator.compilePaged(
            validated, ServiceQueryCompiler.Engine.DAMENG, new ServiceInput.Parsed(2, 5, Map.of("uid", 42)));
        assertTrue(paged.pageSql().endsWith("LIMIT ? OFFSET ?"));
        assertEquals(List.of(42, 5, 5L), paged.pageValues());

        assertEquals(BiDialect.POSTGRESQL, BiDialect.fromSourceType("DAMENG"));
    }
}
