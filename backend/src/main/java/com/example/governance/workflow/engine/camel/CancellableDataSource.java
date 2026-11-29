package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.RunCancelContext;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

/** Registers statements created by Camel SQL so task cancellation reaches active reads. */
final class CancellableDataSource extends DelegatingDataSource {
    private final RunCancelContext cancel;
    private final int timeoutSeconds;
    private final int fetchSize;

    CancellableDataSource(DataSource delegate, RunCancelContext cancel, int timeoutSeconds) {
        this(delegate, cancel, timeoutSeconds, 500);
    }

    CancellableDataSource(DataSource delegate, RunCancelContext cancel, int timeoutSeconds, int fetchSize) {
        super(delegate);
        if (fetchSize < 0 || fetchSize > 10000) throw new IllegalArgumentException("游标批大小必须在 0 到 10000 之间");
        this.cancel = cancel;
        this.timeoutSeconds = Math.min(timeoutSeconds, 3600);
        this.fetchSize = fetchSize;
    }

    @Override public Connection getConnection() throws SQLException { return wrap(super.getConnection()); }
    @Override public Connection getConnection(String user, String password) throws SQLException { return wrap(super.getConnection(user, password)); }

    private Connection wrap(Connection connection) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            try {
                Object result = method.invoke(connection, args);
                if (result instanceof Statement statement &&
                    (method.getName().equals("createStatement") || method.getName().equals("prepareStatement") || method.getName().equals("prepareCall"))) {
                    return wrapStatement(statement);
                }
                return result;
            } catch (InvocationTargetException ex) { throw ex.getCause(); }
        });
    }

    private Statement wrapStatement(Statement statement) throws SQLException {
        try { statement.setQueryTimeout(timeoutSeconds); if (fetchSize > 0) statement.setFetchSize(fetchSize); }
        catch (SQLException ex) { try { statement.close(); } catch (SQLException closeFailure) { ex.addSuppressed(closeFailure); } throw ex; }
        if (cancel != null) cancel.register(statement);
        Class<?> type = statement instanceof CallableStatement ? CallableStatement.class : statement instanceof PreparedStatement ? PreparedStatement.class : Statement.class;
        return (Statement) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            try { return method.invoke(statement, args); }
            catch (InvocationTargetException ex) { throw ex.getCause(); }
            finally { if (method.getName().equals("close") && cancel != null) cancel.unregister(statement); }
        });
    }
}
