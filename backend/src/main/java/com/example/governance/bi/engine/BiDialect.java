package com.example.governance.bi.engine;

import org.apache.calcite.avatica.util.Quoting;
import org.apache.calcite.sql.parser.SqlParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dialect-specific identifier quoting, table qualification, and row limiting. */
public enum BiDialect {
    MYSQL("`", "`", Quoting.BACK_TICK),
    POSTGRESQL("\"", "\"", Quoting.DOUBLE_QUOTE),
    ORACLE("\"", "\"", Quoting.DOUBLE_QUOTE),
    SQLSERVER("[", "]", Quoting.BRACKET),
    H2("\"", "\"", Quoting.DOUBLE_QUOTE),
    CALCITE("`", "`", Quoting.BACK_TICK);

    private final String openQuote;
    private final String closeQuote;
    private final Quoting calciteQuoting;

    BiDialect(String openQuote, String closeQuote, Quoting calciteQuoting) {
        this.openQuote = openQuote;
        this.closeQuote = closeQuote;
        this.calciteQuoting = calciteQuoting;
    }

    public static BiDialect fromSourceType(String sourceType) {
        if (sourceType == null) return POSTGRESQL;
        return switch (sourceType.toUpperCase(Locale.ROOT)) {
            case "MYSQL", "MARIADB", "DORIS", "STARROCKS" -> MYSQL;
            case "POSTGRESQL", "PG", "KINGBASE", "DM", "DAMENG" -> POSTGRESQL;
            case "ORACLE" -> ORACLE;
            case "SQLSERVER", "MSSQL" -> SQLSERVER;
            case "H2" -> H2;
            default -> POSTGRESQL;
        };
    }

    public SqlParser.Config calciteParserConfig() {
        return SqlParser.config().withQuoting(calciteQuoting).withCaseSensitive(false);
    }

    public String quote(String identifier) {
        if (identifier == null || identifier.isBlank()) throw new IllegalArgumentException("SQL identifier cannot be blank");
        String escaped = closeQuote.equals("\"")
                ? identifier.replace("\"", "\"\"")
                : closeQuote.equals("`") ? identifier.replace("`", "``")
                : identifier.replace("]", "]]");
        return openQuote + escaped + closeQuote;
    }

    public String qualifyTable(String... parts) {
        List<String> quoted = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) quoted.add(quote(part.trim()));
        }
        if (quoted.isEmpty()) throw new IllegalArgumentException("Table name is required");
        return String.join(".", quoted);
    }

    public String qualifyDbTable(String catalog, String schema, String table) {
        if (table == null || table.isBlank()) throw new IllegalArgumentException("Table name is required");
        String cleanCatalog = catalog == null || catalog.isBlank() ? null : catalog.trim();
        String cleanSchema = schema == null || schema.isBlank() ? null : schema.trim();
        String cleanTable = table.trim();
        return switch (this) {
            case MYSQL -> {
                String db = cleanSchema != null ? cleanSchema : cleanCatalog;
                yield db != null ? qualifyTable(db, cleanTable) : qualifyTable(cleanTable);
            }
            case POSTGRESQL, ORACLE, H2 -> cleanSchema != null ? qualifyTable(cleanSchema, cleanTable) : qualifyTable(cleanTable);
            case SQLSERVER -> (cleanCatalog != null && cleanSchema != null && !cleanCatalog.equals(cleanSchema))
                    ? qualifyTable(cleanCatalog, cleanSchema, cleanTable)
                    : qualifyTable(cleanSchema != null ? cleanSchema : cleanCatalog, cleanTable);
            case CALCITE -> qualifyTable(cleanCatalog, cleanSchema, cleanTable);
        };
    }

    public String wrapLimit(String selectSql, int limit) {
        int safeLimit = Math.max(1, Math.min(1000, limit));
        return switch (this) {
            case SQLSERVER -> "SELECT TOP " + safeLimit + " * FROM (" + selectSql + ") _bi_lim";
            case ORACLE -> "SELECT * FROM (" + selectSql + ") _bi_lim WHERE ROWNUM <= " + safeLimit;
            default -> "SELECT * FROM (" + selectSql + ") _bi_lim LIMIT " + safeLimit;
        };
    }
}
