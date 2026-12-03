package com.example.governance.bi.engine;

import com.example.governance.bi.dataset.BiDatasetModels.SqlParam;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class BiSqlGuardTest {
    @Test
    void allowsReadOnlySelectWithCteAndUnionAndSubstitutesDeclaredParams() {
        var params = List.of(
                new SqlParam("start_date", "TEXT", "2026-01-01", "开始"),
                new SqlParam("min_amt", "NUMBER", "100", "最小金额"));
        String sql = "WITH base AS (SELECT id, amount FROM orders WHERE order_date >= ${start_date}) "
                + "SELECT id, amount FROM base WHERE amount >= ${min_amt} UNION ALL SELECT 0, 0";
        String compiled = BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("start_date", "2026-02-01"));
        assertTrue(compiled.contains("'2026-02-01'"));
        assertTrue(compiled.contains("100"));
        assertFalse(compiled.contains("${"));
    }

    @Test
    void allowsSemicolonInsideStringLiteralAndRejectsInvalidCalciteSyntaxInCalciteMode() {
        String literalSql = "SELECT 'a;b' AS txt, id FROM orders WHERE note <> 'x;y'";
        assertEquals(literalSql, BiSqlGuard.validateAndBindSql(literalSql, BiDialect.MYSQL, List.of(), Map.of()));
        assertEquals(literalSql, BiSqlGuard.validateAndBindSql(literalSql, BiDialect.CALCITE, List.of(), Map.of()));

        // Native MySQL syntax (e.g. LIMIT offset, count) that Calcite rejects should still pass in MYSQL mode
        String nativeMysqlSql = "SELECT id, ';' AS sep FROM users LIMIT 5, 10";
        assertEquals(nativeMysqlSql, BiSqlGuard.validateAndBindSql(nativeMysqlSql, BiDialect.MYSQL, List.of(), Map.of()));

        // In CALCITE mode, Calcite parse failures must NOT be swallowed
        assertThrows(IllegalArgumentException.class, () ->
                BiSqlGuard.validateAndBindSql(nativeMysqlSql, BiDialect.CALCITE, List.of(), Map.of()));
    }

    @Test
    void rejectsDmlDdlMultiStatementAndDangerousFunctions() {
        List<String> unsafe = List.of(
                "INSERT INTO t VALUES (1)",
                "UPDATE t SET a = 1",
                "DELETE FROM t",
                "DROP TABLE t",
                "SELECT 1; DELETE FROM t",
                "SELECT SLEEP(5)",
                "SELECT PG_SLEEP(5)",
                "SELECT PG_SLEEP_FOR('5 seconds')",
                "SELECT \"pg_sleep\"(5)",
                "SELECT `sleep`(5)",
                "SELECT LOAD_FILE('/etc/passwd')",
                "SELECT * FROM orders INTO OUTFILE '/tmp/a.txt'",
                "SELECT * FROM orders INTO DUMPFILE '/tmp/a.bin'",
                "SELECT * INTO backup_orders FROM orders",
                "SELECT * FROM orders FOR UPDATE",
                "WITH cte AS (SELECT SLEEP(5) AS x) SELECT * FROM cte",
                "SELECT * FROM (SELECT PG_SLEEP(1) AS x) t",
                "SELECT id FROM orders WHERE SLEEP(1) = 0",
                "SELECT id FROM orders GROUP BY id HAVING BENCHMARK(1000, 1) > 0",
                "SELECT id FROM orders ORDER BY SLEEP(1)",
                "SELECT a.id FROM orders a JOIN users b ON a.user_id = b.id AND SLEEP(1) = 0",
                "SELECT UTL_HTTP.REQUEST('http://evil.local') FROM dual",
                "SELECT TRIM('x' FROM SLEEP(5)) FROM orders",
                "SELECT CONVERT(SLEEP(5) USING utf8) FROM orders",
                "SELECT id FROM orders WHERE id > ANY (SELECT SLEEP(5))",
                "SELECT SUM(id) OVER (PARTITION BY SLEEP(5)) FROM orders",
                "SELECT id FROM orders WINDOW w AS (PARTITION BY SLEEP(5))",
                "SELECT * FROM orders WHERE id = ${undeclared}"
        );
        for (String sql : unsafe) {
            assertThrows(IllegalArgumentException.class,
                    () -> BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, List.of(), Map.of()),
                    "Should reject: " + sql);
        }
    }

    @Test
    void validatesParameterTypesAndEscapesMysqlBackslashes() {
        var params = List.of(
                new SqlParam("created_at", "TIME", "2026-01-01 00:00:00", "时间"),
                new SqlParam("active", "BOOLEAN", "true", "启用"),
                new SqlParam("keyword", "TEXT", "foo", "关键字"),
                new SqlParam("limit_n", "NUMBER", "10", "数量"));
        String sql = "SELECT id FROM orders WHERE created_at >= ${created_at} AND active = ${active} AND name = ${keyword} LIMIT ${limit_n}";
        String compiled = BiSqlGuard.validateAndBindSql(
                sql,
                BiDialect.MYSQL,
                params,
                Map.of("keyword", "O'Reilly\\admin", "active", "false"));
        assertTrue(compiled.contains("'2026-01-01 00:00:00'"));
        assertTrue(compiled.contains("FALSE"));
        assertTrue(compiled.contains("'O''Reilly\\\\admin'"));
        assertTrue(compiled.contains("10"));

        // Ensure trailing backslash in MySQL param cannot break out of quotes to inject SQL
        String backslashAttempt = BiSqlGuard.validateAndBindSql(
                "SELECT id FROM orders WHERE name = ${keyword}",
                BiDialect.MYSQL,
                List.of(new SqlParam("keyword", "TEXT", "a", "k")),
                Map.of("keyword", "\\"));
        assertTrue(backslashAttempt.contains("'\\\\'"));

        assertThrows(IllegalArgumentException.class, () ->
                BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("limit_n", "10; DROP TABLE orders")));
        assertThrows(IllegalArgumentException.class, () ->
                BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("active", "1 OR 1=1")));
        assertThrows(IllegalArgumentException.class, () ->
                BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("created_at", "2026-99-99")));
        assertThrows(IllegalArgumentException.class, () ->
                BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("created_at", "2026-02-30 12:00:00")));
        assertThrows(IllegalArgumentException.class, () ->
                BiSqlGuard.validateAndBindSql(sql, BiDialect.MYSQL, params, Map.of("created_at", "2026-01-01'; DROP TABLE orders--")));
    }

    @Test
    void validatesAndCompilesCalculatedFieldExpressions() {
        var refs = Map.of("amount", "t1.`amount`", "cost", "t1.`cost`", "name", "t1.`name`");
        String compiled = BiSqlGuard.compileCalcExpression("ROUND(([amount] - [cost]) / NULLIF([amount], 0), 2)", refs, BiDialect.MYSQL);
        assertEquals("ROUND((t1.`amount` - t1.`cost`) / NULLIF(t1.`amount`, 0), 2)", compiled);

        String caseExpr = BiSqlGuard.compileCalcExpression("CASE WHEN [amount] > 0 THEN TRIM([name]) ELSE 'N/A' END", refs, BiDialect.MYSQL);
        assertEquals("CASE WHEN t1.`amount` > 0 THEN TRIM(t1.`name`) ELSE 'N/A' END", caseExpr);

        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("[unknown_col] + 1", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("SLEEP(5)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("\"sleep\"(5)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("`sleep`(5)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("TRIM('x' FROM SLEEP(5))", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("CONVERT(SLEEP(5) USING utf8)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("SLEEP(5) OVER ()", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("SUM([amount]) OVER ()", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("(SELECT MAX(id) FROM users)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("COALESCE((SELECT 1), 0)", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("GROUP_CONCAT([name])", refs, BiDialect.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> BiSqlGuard.compileCalcExpression("[amount]; DROP TABLE x", refs, BiDialect.MYSQL));
    }
}
