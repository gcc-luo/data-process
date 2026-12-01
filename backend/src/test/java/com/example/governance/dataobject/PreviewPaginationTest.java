package com.example.governance.dataobject;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.*;
import java.util.List;
import org.junit.jupiter.api.Test;
class PreviewPaginationTest {
    private PreviewPagination pagination(String product) throws Exception {
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(metadata.getDatabaseProductName()).thenReturn(product);
        return PreviewPagination.forDatabase(metadata);
    }
    @Test void oracleBoundsAndAliasCollision() throws Exception {
        var strategy = pagination("Oracle");
        String sql = strategy.sql("SELECT id, preview_row_number_ FROM items WHERE name = ?", List.of("id", "preview_row_number_"));
        assertTrue(sql.contains("ROWNUM preview_row_number__"));
        assertTrue(sql.endsWith("WHERE preview_row_number__ > ?"));
        var statement = mock(PreparedStatement.class);
        strategy.bind(statement, 2, 20, 10);
        verify(statement).setLong(2, 30); verify(statement).setLong(3, 20);
    }
    @Test void mysqlAndPostgresUseLongOffsets() throws Exception {
        for (String product : List.of("MySQL", "PostgreSQL")) {
            var strategy = pagination(product);
            assertEquals("SELECT id FROM items LIMIT ? OFFSET ?", strategy.sql("SELECT id FROM items", List.of("id")));
            var statement = mock(PreparedStatement.class);
            strategy.bind(statement, 1, 3_000_000_000L, 20);
            verify(statement).setInt(1, 20); verify(statement).setLong(2, 3_000_000_000L);
        }
    }
    @Test void oraclePaginationExecutesAcrossPagesWithFilters() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:preview_pagination;MODE=Oracle;DB_CLOSE_DELAY=-1")) {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE items (id INT, category VARCHAR(10))");
                statement.execute("INSERT INTO items VALUES (1,'a'),(2,'a'),(3,'b'),(4,'a'),(5,'a')");
            }
            var strategy = pagination("Oracle");
            String sql = strategy.sql("SELECT id FROM items WHERE category = ? ORDER BY id", List.of("id"));
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, "a");
                strategy.bind(statement, 2, 2, 2);
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next()); assertEquals(4, rows.getInt(1));
                    assertTrue(rows.next()); assertEquals(5, rows.getInt(1));
                    assertFalse(rows.next());
                }
            }
        }
    }
    @Test void unknownDatabaseFailsExplicitly() { assertThrows(SQLException.class, () -> pagination("UnknownDB")); }
}

