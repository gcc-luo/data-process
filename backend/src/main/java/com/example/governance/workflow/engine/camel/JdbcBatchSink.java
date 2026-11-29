package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.OrchDefinition;
import com.example.governance.workflow.RunCancelContext;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Bounded JDBC batches; the caller controls the enclosing Spring transaction. */
final class JdbcBatchSink {
    private final JdbcTemplate jdbc;
    private final String table;
    private final int batchSize;
    private final int timeoutSeconds;
    private final RunCancelContext cancel;
    private final List<Object[]> pending = new ArrayList<>();
    private List<String> columns;
    private String sql;

    JdbcBatchSink(DataSource dataSource, String table, int batchSize, int timeoutSeconds, RunCancelContext cancel) {
        if (!table.matches(OrchDefinition.QUALIFIED)) throw new IllegalArgumentException("目标表名非法: " + table);
        if (batchSize < 1 || batchSize > 10000) throw new IllegalArgumentException("批次大小必须在 1 到 10000 之间");
        this.jdbc = new JdbcTemplate(dataSource);
        this.table = table;
        this.batchSize = batchSize;
        this.timeoutSeconds = Math.min(timeoutSeconds, 3600);
        this.cancel = cancel;
    }

    void add(Map<String, Object> row) throws InterruptedException {
        checkCancelled();
        if (row == null || row.isEmpty()) throw new IllegalArgumentException("目标节点没有可写入的字段");
        List<String> incoming = new ArrayList<>(row.keySet());
        if (columns == null) {
            if (incoming.stream().anyMatch(col -> !col.matches(OrchDefinition.IDENT))) throw new IllegalArgumentException("目标列名非法");
            columns = List.copyOf(incoming);
            sql = "INSERT INTO " + table + " (" + String.join(",", columns) + ") VALUES (" + String.join(",", Collections.nCopies(columns.size(), "?")) + ")";
        } else if (incoming.size() != columns.size() || !incoming.containsAll(columns)) {
            throw new IllegalArgumentException("目标行字段不一致");
        }
        pending.add(columns.stream().map(row::get).toArray());
        if (pending.size() >= batchSize) flush();
    }

    void flush() throws InterruptedException {
        checkCancelled();
        if (pending.isEmpty()) return;
        var active = new java.util.concurrent.atomic.AtomicReference<PreparedStatement>();
        int[] results;
        try {
            results = jdbc.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override public void setValues(PreparedStatement statement, int index) throws SQLException {
                if (index == 0) {
                    statement.setQueryTimeout(timeoutSeconds);
                    if (cancel != null) { active.set(statement); cancel.register(statement); }
                }
                Object[] values = pending.get(index);
                for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            }
            @Override public int getBatchSize() { return pending.size(); }
            });
        } finally {
            if (cancel != null && active.get() != null) cancel.unregister(active.get());
        }
        for (int result : results) if (result == Statement.EXECUTE_FAILED) throw new IllegalStateException("批量写入失败");
        pending.clear();
        checkCancelled();
    }

    private void checkCancelled() throws InterruptedException {
        if (cancel != null && cancel.isCancelled()) throw new InterruptedException("手动停止");
    }
}
