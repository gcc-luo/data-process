package com.example.governance.serviceapi;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SqlReadOnlyValidatorTest {
    private static final List<SqlReadOnlyValidator.AllowedTable> TABLES = List.of(
        new SqlReadOnlyValidator.AllowedTable(
            ServiceQueryCompiler.Engine.POSTGRESQL, "db", "crm", "customer", Set.of("customer_id", "customer_name")),
        new SqlReadOnlyValidator.AllowedTable(
            ServiceQueryCompiler.Engine.POSTGRESQL, "db", "crm", "orders", Set.of("customer_id", "amount")));
    private static final Set<String> PARAMS = Set.of("customerId");

    @Test void acceptsWhitelistedSingleAndJoinedQueriesAndRejectsAllUnsafeVariants() {
        var single = SqlReadOnlyValidator.validate(
            "SELECT c.customer_id FROM crm.customer c WHERE c.customer_id = :customerId",
            ServiceQueryCompiler.Engine.POSTGRESQL, "crm", TABLES, PARAMS);
        assertEquals(List.of("customer_id"), single.outputColumns());
        assertEquals(List.of("customerId"), single.parameterNames());
        assertFalse(single.baseSql().contains(":customerId"));

        var joined = SqlReadOnlyValidator.validate(
            "SELECT c.customer_name, o.amount FROM crm.customer c LEFT JOIN crm.orders o ON c.customer_id = o.customer_id WHERE c.customer_id = :customerId",
            ServiceQueryCompiler.Engine.POSTGRESQL, "crm", TABLES, PARAMS);
        assertEquals(List.of("customer_name", "amount"), joined.outputColumns());
        assertEquals(List.of("customerId"), joined.parameterNames());

        List<String> rejected = List.of(
            "SELECT * FROM crm.customer",
            "SELECT customer_id FROM crm.customer c JOIN crm.orders o ON c.customer_id=o.customer_id",
            "SELECT nextval('s') FROM crm.customer",
            "WITH x AS (DELETE FROM crm.customer RETURNING customer_id) SELECT customer_id FROM x",
            "SELECT customer_id INTO copied FROM crm.customer",
            "SELECT customer_id FROM crm.customer FOR UPDATE",
            "SELECT customer_id FROM crm.customer; DELETE FROM crm.customer",
            "SELECT customer_id FROM crm.not_registered",
            "SELECT customer_id FROM other_db.crm.customer",
            "SELECT customer_id FROM crm.customer WHERE customer_id = :unknown"
        );
        for (String sql : rejected) {
            assertThrows(IllegalArgumentException.class, () ->
                SqlReadOnlyValidator.validate(sql, ServiceQueryCompiler.Engine.POSTGRESQL, "crm", TABLES, PARAMS),
                "Expected reject: " + sql);
        }
    }

    @Test void rejectsExtraDisallowedSqlConstructsAndLimits() {
        List<String> disallowed = List.of(
            "SELECT c.customer_id FROM crm.customer c RIGHT JOIN crm.orders o ON c.customer_id = o.customer_id",
            "SELECT c.customer_id FROM crm.customer c CROSS JOIN crm.orders o",
            "SELECT c.customer_id FROM crm.customer c LIMIT 10",
            "SELECT c.customer_id FROM crm.customer c OFFSET 5",
            "SELECT DISTINCT c.customer_id FROM crm.customer c",
            "SELECT c.customer_id FROM crm.customer c WHERE c.customer_id IN (SELECT o.customer_id FROM crm.orders o)",
            "SELECT c.customer_id FROM crm.customer c GROUP BY c.customer_id",
            "SELECT c.customer_id FROM crm.customer@remote_db c"
        );
        for (String sql : disallowed) {
            assertThrows(IllegalArgumentException.class, () ->
                SqlReadOnlyValidator.validate(sql, ServiceQueryCompiler.Engine.POSTGRESQL, "crm", TABLES, PARAMS),
                "Expected reject: " + sql);
        }
        String oversized = "SELECT c.customer_id FROM crm.customer c WHERE c.customer_name = '" + "a".repeat(66000) + "'";
        assertThrows(IllegalArgumentException.class, () ->
            SqlReadOnlyValidator.validate(oversized, ServiceQueryCompiler.Engine.POSTGRESQL, "crm", TABLES, PARAMS));
    }

    @Test void compilesDialectSpecificPaginationAndDefaultUnverifiedMatrix() {
        var validated = SqlReadOnlyValidator.validate(
            "SELECT c.customer_id FROM crm.customer c WHERE c.customer_id = :customerId ORDER BY c.customer_id ASC",
            ServiceQueryCompiler.Engine.POSTGRESQL, "crm", TABLES, PARAMS);
        var paged = SqlReadOnlyValidator.compilePaged(
            validated, ServiceQueryCompiler.Engine.POSTGRESQL, new ServiceInput.Parsed(2, 10, Map.of("customerId", "1001")));
        assertTrue(paged.pageSql().endsWith("LIMIT ? OFFSET ?"));
        assertEquals(List.of("1001", 10, 10L), paged.pageValues());

        var matrix = new SqlDialectSupport();
        for (var engine : ServiceQueryCompiler.Engine.values()) {
            assertFalse(matrix.isVerified(engine));
            assertThrows(SqlDialectSupport.SqlDialectUnverifiedException.class, () -> matrix.requireVerified(engine));
        }
        var verifiedPg = new SqlDialectSupport(List.of("postgresql"));
        assertTrue(verifiedPg.isVerified(ServiceQueryCompiler.Engine.POSTGRESQL));
        assertFalse(verifiedPg.isVerified(ServiceQueryCompiler.Engine.MYSQL));
    }
}
