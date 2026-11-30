package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.*;
import com.example.governance.workflow.engine.ExecutionContext;
import com.example.governance.workflow.engine.ExecutionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class CamelSqlTransformTest {
    private static final ObjectMapper M = new ObjectMapper();
    private static final LocalDate DATE = LocalDate.of(2026, 11, 30);

    private DefaultCamelContext camelContext;

    @BeforeEach
    void setUp() throws Exception {
        camelContext = new DefaultCamelContext();
        camelContext.setStreamCaching(true);
        camelContext.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (camelContext != null) camelContext.stop();
    }

    @Test
    void sqlTransformSelectStartsChainAndLandsRows() throws Exception {
        var source = db();
        var target = db();
        exec(source, "CREATE TABLE src(id INT, amount DECIMAL(10,2))");
        exec(source, "INSERT INTO src VALUES (1,10.00),(2,50.00),(3,75.00),(4,100.00)");
        exec(target, "CREATE TABLE dst(id INT, amount DECIMAL(10,2))");

        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id, amount FROM src\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 50\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));

        var result = executor.execute(definition, context(id -> id == 1 ? source : target, Map.of(), false));

        assertTrue(result.allSucceeded());
        assertEquals(3, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
        assertEquals(0, new BigDecimal("100.00").compareTo(
            new JdbcTemplate(target).queryForObject("SELECT amount FROM dst WHERE id=4", BigDecimal.class)));

        var preview = result.previews().get("q");
        assertNotNull(preview);
        assertEquals(List.of("id", "amount"), preview.columns());
        assertEquals(4, preview.rows().size());
        assertEquals("SUCCEEDED", state(result, "q").state());
        assertEquals(4, state(result, "q").rowsIn());
        assertEquals(4, state(result, "q").rowsOut());
        assertEquals(3, state(result, "f").rowsOut());
        assertEquals(3, state(result, "k").rowsIn());
    }

    @Test
    void sqlTransformSelectPassesDefinitionValidation() throws Exception {
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id, amount FROM src\"}}," +
            "{\"id\":\"f\",\"component\":\"transform.filter\",\"name\":\"过滤\",\"enabled\":true,\"config\":{\"expression\":\"amount >= 50\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"f\",\"toPort\":\"in\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"f\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var errors = OrchDefinition.parse(M.readTree(def)).validate(id -> Optional.of("MYSQL")).stream()
            .filter(issue -> "ERROR".equals(issue.severity()))
            .toList();

        assertTrue(errors.isEmpty(), errors.toString());
        assertTrue(errors.stream().noneMatch(issue -> "NO_EXECUTABLE_SOURCE".equals(issue.code())));
    }

    @Test
    void sqlTransformBindsNamedParameters() throws Exception {
        var source = db();
        var target = db();
        exec(source, "CREATE TABLE items(id INT)");
        exec(source, "INSERT INTO items VALUES (1),(2),(3)");
        exec(target, "CREATE TABLE dst(id INT)");

        String def = "{\"schemaVersion\":1,\"variables\":[{\"name\":\"min_id\",\"type\":\"NUMBER\",\"valueSource\":\"MANUAL\",\"required\":true}],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id FROM items WHERE id >= :min_id\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var definition = OrchDefinition.parse(M.readTree(def));
        assertTrue(executor.canExecute(definition));
        var result = executor.execute(definition, context(id -> id == 1 ? source : target, Map.of("min_id", 2), false));

        assertTrue(result.allSucceeded());
        assertEquals(List.of(2, 3), new JdbcTemplate(target).queryForList("SELECT id FROM dst ORDER BY id", Integer.class));
        assertEquals(2, result.previews().get("q").rows().size());
    }

    @Test
    void sqlTransformRejectsBlankSql() throws Exception {
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"   \"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> null);
        var error = assertThrows(Exception.class,
            () -> executor.execute(OrchDefinition.parse(M.readTree(def)), context(id -> null, Map.of(), false)));

        assertTrue(errorMessages(error).contains("q"));
        assertTrue(errorMessages(error).contains("SQL 不能为空"));
    }

    @Test
    void sqlTransformRejectsMultipleStatementsAtRouteBuild() throws Exception {
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id FROM src; DELETE FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> null);
        var error = assertThrows(Exception.class,
            () -> executor.execute(OrchDefinition.parse(M.readTree(def)), context(id -> null, Map.of(), false)));

        assertTrue(errorMessages(error).contains("q"));
        assertTrue(errorMessages(error).contains("多语句"));
    }

    @Test
    void sqlTransformRejectsNonSelectQueryAtRouteBuild() throws Exception {
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"DELETE FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> null);
        var error = assertThrows(Exception.class,
            () -> executor.execute(OrchDefinition.parse(M.readTree(def)), context(id -> null, Map.of(), false)));

        assertTrue(errorMessages(error).contains("q"));
        assertTrue(errorMessages(error).contains("SELECT/WITH"));
    }

    @Test
    void sqlTransformDryRunReadsButDoesNotWrite() throws Exception {
        var source = db();
        var target = db();
        exec(source, "CREATE TABLE src(id INT)");
        exec(source, "INSERT INTO src VALUES (1),(2)");
        exec(target, "CREATE TABLE dst(id INT)");

        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> id == 1 ? source : target);
        var result = executor.execute(OrchDefinition.parse(M.readTree(def)),
            context(id -> id == 1 ? source : target, Map.of(), true));

        assertTrue(result.allSucceeded());
        assertEquals(2, result.previews().get("q").rows().size());
        assertEquals(2, state(result, "q").rowsOut());
        assertEquals(2, state(result, "k").rowsIn());
        assertEquals(0, state(result, "k").rowsOut());
        assertEquals(0, new JdbcTemplate(target).queryForObject("SELECT COUNT(*) FROM dst", Integer.class));
    }

    @Test
    void canExecuteRejectsDmlTransform() throws Exception {
        // 正对照：同形状的 SELECT 版本由 sqlTransformSelectStartsChainAndLandsRows 与 EngineSelectorTest 覆盖。
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"DML\",\"sql\":\"UPDATE t SET v=1\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> null);
        assertFalse(executor.canExecute(OrchDefinition.parse(M.readTree(def))));
    }

    @Test
    void canExecuteRejectsSqlTransformWithUpstreamEdge() throws Exception {
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"s\",\"component\":\"source.mysql\",\"name\":\"源\",\"enabled\":true,\"config\":{\"sourceId\":1,\"readMode\":\"SQL\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":2,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[" +
            "{\"id\":\"e1\",\"from\":\"s\",\"fromPort\":\"out\",\"to\":\"q\",\"toPort\":\"dep\",\"kind\":\"DATA\"}," +
            "{\"id\":\"e2\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> null);
        assertFalse(executor.canExecute(OrchDefinition.parse(M.readTree(def))));
    }

    @Test
    void canExecuteRejectsSqlTransformSharingSinkConnection() throws Exception {
        String def = "{\"schemaVersion\":1,\"variables\":[],\"nodes\":[" +
            "{\"id\":\"q\",\"component\":\"transform.sql\",\"name\":\"SQL\",\"enabled\":true,\"config\":{\"sourceId\":1,\"sqlMode\":\"SELECT\",\"sql\":\"SELECT id FROM src\"}}," +
            "{\"id\":\"k\",\"component\":\"sink.mysql\",\"name\":\"写\",\"enabled\":true,\"config\":{\"sourceId\":1,\"table\":\"dst\",\"writeMode\":\"APPEND\"}}]," +
            "\"edges\":[{\"id\":\"e\",\"from\":\"q\",\"fromPort\":\"out\",\"to\":\"k\",\"toPort\":\"in\",\"kind\":\"DATA\"}]}";

        var executor = new CamelRouteExecutor(camelContext, id -> null);
        assertFalse(executor.canExecute(OrchDefinition.parse(M.readTree(def))));
    }

    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }

    private static void exec(DataSource source, String sql) {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static ExecutionContext context(CamelTaskRunner.DataSourceProvider provider,
                                            Map<String, Object> variables, boolean dryRun) {
        return new ExecutionContext(1L, 1L, DATE, variables, dryRun, provider,
            new RunCancelContext(), ExecutionSinks.NOOP, ExecutionContext.noopNodeSink(), 100, 10000, null);
    }

    private static ExecutionResult.NodeState state(ExecutionResult result, String nodeId) {
        return result.states().stream().filter(state -> state.nodeKey().equals(nodeId)).findFirst().orElseThrow();
    }

    private static String errorMessages(Throwable error) {
        var messages = new StringBuilder();
        for (var current = error; current != null; current = current.getCause()) {
            messages.append(current.getMessage()).append('\n');
        }
        return messages.toString();
    }
}
