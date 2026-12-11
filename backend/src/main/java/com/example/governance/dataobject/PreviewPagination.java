package com.example.governance.dataobject;

import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Locale;

/** Database-specific pagination for physical data sources. */
interface PreviewPagination {
    String sql(String query, java.util.List<String> fields);
    void bind(PreparedStatement statement, int firstParameter, long offset, int size) throws SQLException;

    static PreviewPagination forDatabase(DatabaseMetaData metadata) throws SQLException {
        String product = metadata.getDatabaseProductName().toLowerCase(Locale.ROOT);
        if (product.contains("microsoft sql server")) return SqlServerPagination.INSTANCE;
        if (product.contains("oracle")) return OraclePagination.INSTANCE;
        if (product.contains("mysql") || product.contains("postgresql") || product.equals("h2") || product.contains("dm dbms") || product.contains("dameng") || product.contains("kingbase")) return LimitOffsetPagination.INSTANCE;
        throw new SQLException("不支持的数据预览分页数据库类型: " + metadata.getDatabaseProductName());
    }

    enum SqlServerPagination implements PreviewPagination {
        INSTANCE;
        public String sql(String query, java.util.List<String> fields) { return query + " ORDER BY (SELECT NULL) OFFSET ? ROWS FETCH NEXT ? ROWS ONLY"; }
        public void bind(PreparedStatement statement, int firstParameter, long offset, int size) throws SQLException {
            statement.setLong(firstParameter, offset);
            statement.setInt(firstParameter + 1, size);
        }
    }

    enum LimitOffsetPagination implements PreviewPagination {
        INSTANCE;
        public String sql(String query, java.util.List<String> fields) { return query + " LIMIT ? OFFSET ?"; }
        public void bind(PreparedStatement statement, int firstParameter, long offset, int size) throws SQLException {
            statement.setInt(firstParameter, size);
            statement.setLong(firstParameter + 1, offset);
        }
    }

    private static boolean containsIgnoreCase(java.util.List<String> fields, String value) {
        return fields.stream().anyMatch(value::equalsIgnoreCase);
    }

    /** ROWNUM pagination works on Oracle 11g and later. The extra column follows all selected fields. */
    enum OraclePagination implements PreviewPagination {
        INSTANCE;
        public String sql(String query, java.util.List<String> fields) {
            String alias = "preview_row_number_";
            while (containsIgnoreCase(fields, alias)) alias += "_";
            return "SELECT * FROM (SELECT preview_inner_.*, ROWNUM " + alias + " FROM (" + query
                + ") preview_inner_ WHERE ROWNUM <= ?) WHERE " + alias + " > ?";
        }
        public void bind(PreparedStatement statement, int firstParameter, long offset, int size) throws SQLException {
            statement.setLong(firstParameter, Math.addExact(offset, size));
            statement.setLong(firstParameter + 1, offset);
        }
    }
}


