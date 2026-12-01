package com.example.governance.serviceapi;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ServiceQueryCompilerTest {
    @Test void injectionIsBoundAsValueAndOnlySelectedColumnsAreReturned() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        String attack = "x' OR 1=1 --";
        try (var connection = db.getConnection(); var st = connection.createStatement()) {
            st.execute("CREATE SCHEMA \"crm\"");
            st.execute("CREATE TABLE \"crm\".\"customer\" (\"id\" VARCHAR(80), \"name\" VARCHAR(80), \"phone\" VARCHAR(80))");
            try (var insert = connection.prepareStatement("INSERT INTO \"crm\".\"customer\" VALUES (?,?,?)")) {
                insert.setString(1, attack); insert.setString(2, "A"); insert.setString(3, "secret"); insert.executeUpdate();
                insert.setString(1, "other"); insert.setString(2, "B"); insert.setString(3, "secret2"); insert.executeUpdate();
            }
            var table = new ServiceQueryCompiler.Table(ServiceQueryCompiler.Engine.POSTGRESQL, "db", "crm", "customer", Set.of("id", "name", "phone"));
            var parsed = new ServiceInput.Parsed(1, 20, Map.of("customerId", attack));
            var query = ServiceQueryCompiler.compile(table, List.of("id", "name"),
                List.of(new ServiceDefinition.Condition("id", "EQ", "customerId")),
                List.of(new ServiceDefinition.Sort("id", "ASC")), parsed);
            assertFalse(query.pageSql().contains(attack));
            try (var ps = connection.prepareStatement(query.pageSql())) {
                for (int i = 0; i < query.pageValues().size(); i++) ps.setObject(i + 1, query.pageValues().get(i));
                try (var rows = ps.executeQuery()) {
                    assertEquals(2, rows.getMetaData().getColumnCount());
                    assertTrue(rows.next()); assertEquals(attack, rows.getString(1)); assertEquals("A", rows.getString(2));
                    assertFalse(rows.next());
                }
            }
        }
    }

    @Test void rejectsUnregisteredIdentifiersAndUnboundedOffsets() {
        var table = new ServiceQueryCompiler.Table(ServiceQueryCompiler.Engine.MYSQL, "db", "", "customer", Set.of("id"));
        assertThrows(IllegalArgumentException.class, () -> ServiceQueryCompiler.compile(table, List.of("id; DROP TABLE customer"), List.of(), List.of(), new ServiceInput.Parsed(1, 20, Map.of())));
        assertThrows(IllegalArgumentException.class, () -> ServiceQueryCompiler.compile(table, List.of("id"), List.of(), List.of(), new ServiceInput.Parsed(10002, 20, Map.of())));
    }

    @Test void emitsDatabaseSpecificPagination() {
        for (var engine : ServiceQueryCompiler.Engine.values()) {
            var table = new ServiceQueryCompiler.Table(engine, "db", "crm", "customer", Set.of("id"));
            var q = ServiceQueryCompiler.compile(table, List.of("id"), List.of(), List.of(), new ServiceInput.Parsed(2, 10, Map.of()));
            switch (engine) {
                case MYSQL, POSTGRESQL -> { assertTrue(q.pageSql().endsWith("LIMIT ? OFFSET ?")); assertEquals(List.of(10, 10L), q.pageValues()); }
                case ORACLE -> { assertTrue(q.pageSql().contains("ROWNUM <= ?")); assertEquals(List.of(20L, 10L), q.pageValues()); }
                case SQLSERVER -> { assertTrue(q.pageSql().endsWith("OFFSET ? ROWS FETCH NEXT ? ROWS ONLY")); assertEquals(List.of(10L, 10), q.pageValues()); }
            }
        }
    }
}
