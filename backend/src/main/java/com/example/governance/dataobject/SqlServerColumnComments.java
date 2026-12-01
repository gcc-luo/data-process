package com.example.governance.dataobject;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/** SQL Server stores column descriptions in the MS_Description extended property. */
final class SqlServerColumnComments {
    private SqlServerColumnComments() {}

    static String add(String schema, String table, String column, String commentLiteral) {
        return change("add", schema, table, column, commentLiteral);
    }

    static String change(String operation, String schema, String table, String column, String commentLiteral) {
        if (!operation.equals("add") && !operation.equals("update") && !operation.equals("drop")) throw new IllegalArgumentException("Invalid comment operation");
        return "EXEC sys.sp_" + operation + "extendedproperty @name=N'MS_Description'" + (commentLiteral == null ? "" : ", @value=N" + commentLiteral)
            + ", @level0type=N'SCHEMA', @level0name=N'" + schema
            + "', @level1type=N'TABLE', @level1name=N'" + table
            + "', @level2type=N'COLUMN', @level2name=N'" + column + "'";
    }

    static Map<String, String> read(Connection connection, String schema, String table) throws SQLException {
        String sql = "SELECT c.name, CONVERT(nvarchar(max), ep.value) FROM sys.columns c "
            + "JOIN sys.objects o ON o.object_id=c.object_id "
            + "JOIN sys.schemas s ON s.schema_id=o.schema_id "
            + "LEFT JOIN sys.extended_properties ep ON ep.class=1 AND ep.major_id=c.object_id "
            + "AND ep.minor_id=c.column_id AND ep.name=N'MS_Description' "
            + "WHERE s.name=? AND o.name=? AND o.type IN ('U','V')";
        Map<String, String> comments = new HashMap<>();
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, schema);
            statement.setString(2, table);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) comments.put(rows.getString(1), rows.getString(2));
            }
        }
        return comments;
    }
}
