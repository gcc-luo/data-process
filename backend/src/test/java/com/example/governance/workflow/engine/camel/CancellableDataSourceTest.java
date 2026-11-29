package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.RunCancelContext;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import static org.mockito.Mockito.*;

class CancellableDataSourceTest {
    @Test void cancellingClosesOverActiveQueryAndUnregistersOnClose() throws Exception {
        var delegate = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        when(delegate.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(statement);
        var cancel = new RunCancelContext();
        var wrapped = new CancellableDataSource(delegate, cancel, 20);
        var active = wrapped.getConnection().prepareStatement("SELECT 1");
        verify(statement).setQueryTimeout(20);
        verify(statement).setFetchSize(500);
        cancel.cancel();
        verify(statement).cancel();
        active.close();
        cancel.cancel();
        verify(statement, times(1)).cancel();
    }
    @Test void customFetchSizeIsAppliedToSourceStatement() throws Exception {
        var delegate = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(PreparedStatement.class);
        when(delegate.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(statement);
        var wrapped = new CancellableDataSource(delegate, new RunCancelContext(), 30, 128);
        wrapped.getConnection().prepareStatement("SELECT 1").close();
        verify(statement).setFetchSize(128);
    }
}
