package com.example.governance.dataobject;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;

class SqlServerColumnCommentsTest {
    @Test void createAndAddColumnPublishUnicodeCommentSafely() {
        var dialect = ObjectDialect.forProfile("SQLSERVER:general");
        var id = new ObjectDialect.Field("id", "INT", null, null, false, true);
        var name = new ObjectDialect.Field("name", "VARCHAR", 20, null, true, false, "客户'名称");
        var before = new ObjectDialect.Table("dbo", "customers", List.of(id));
        var after = new ObjectDialect.Table("dbo", "customers", List.of(id, name));
        var create = dialect.createStatements(after);
        assertEquals(2, create.size());
        String comment = create.get(1);
        assertTrue(comment.contains("sys.sp_addextendedproperty"));
        assertTrue(comment.contains("@value=N'客户''名称'"));
        assertTrue(comment.contains("@level0name=N'dbo'"));
        assertTrue(comment.contains("@level1name=N'customers'"));
        assertTrue(comment.contains("@level2name=N'name'"));
        var changes = dialect.planChanges(before, after);
        assertEquals(2, changes.size());
        assertEquals(comment, changes.get(1).sql());
        assertThrows(IllegalArgumentException.class, () -> dialect.createStatements(new ObjectDialect.Table("dbo", "bad';drop", List.of(name))));
    }

    @Test void existingColumnCommentCanBeAddedUpdatedAndRemoved() {
        var dialect = ObjectDialect.forProfile("SQLSERVER:general");
        var none = new ObjectDialect.Field("name", "VARCHAR", 20, null, true, false, null);
        var first = new ObjectDialect.Field("name", "VARCHAR", 20, null, true, false, "原注释");
        var changed = new ObjectDialect.Field("name", "VARCHAR", 20, null, true, false, "新注释");
        var cleared = new ObjectDialect.Field("name", "VARCHAR", 20, null, true, false, "");
        java.util.function.Function<ObjectDialect.Field,ObjectDialect.Table> table = f -> new ObjectDialect.Table("dbo", "t", List.of(f));
        assertTrue(dialect.planChanges(table.apply(none), table.apply(first)).get(0).sql().contains("sp_addextendedproperty"));
        assertTrue(dialect.planChanges(table.apply(first), table.apply(changed)).get(0).sql().contains("sp_updateextendedproperty"));
        assertTrue(dialect.planChanges(table.apply(first), table.apply(cleared)).get(0).sql().contains("sp_dropextendedproperty"));
    }

    @Test void readUsesParameterizedSchemaAndTableAndKeepsMissingComments() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rows = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true, true, false);
        when(rows.getString(1)).thenReturn("id", "name");
        when(rows.getString(2)).thenReturn(null, "客户名称");
        var comments = SqlServerColumnComments.read(connection, "dbo", "customers");
        assertTrue(comments.containsKey("id"));
        assertNull(comments.get("id"));
        assertEquals("客户名称", comments.get("name"));
        verify(statement).setString(1, "dbo");
        verify(statement).setString(2, "customers");
    }
}
