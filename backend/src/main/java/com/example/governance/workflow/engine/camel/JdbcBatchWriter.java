package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.RunCancelContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.*;

/**
 * JDBC 批量写入器：使用 batch insert 高效写入数据。
 */
public final class JdbcBatchWriter implements AutoCloseable {
    
    private final DataSource dataSource;
    private final String table;
    private final String writeMode;
    private final List<String> keyColumns;
    private final int batchSize;
    private final RunCancelContext cancel;
    
    private Connection connection;
    private PreparedStatement insertStatement;
    private PreparedStatement updateStatement;
    private List<String> insertColumns;
    private int pendingCount = 0;
    private long writtenCount = 0;
    
    public JdbcBatchWriter(DataSource dataSource, String table, String writeMode,
                           List<String> keyColumns, int batchSize, RunCancelContext cancel) {
        this.dataSource = dataSource;
        this.table = table;
        this.writeMode = writeMode != null ? writeMode : "APPEND";
        this.keyColumns = keyColumns != null ? keyColumns : List.of();
        this.batchSize = Math.max(100, Math.min(batchSize, 10000));
        this.cancel = cancel;
    }
    
    public void open(List<String> sourceColumns) throws Exception {
        connection = dataSource.getConnection();
        connection.setAutoCommit(false);
        
        insertColumns = new ArrayList<>(sourceColumns);
        
        // 准备 INSERT 语句
        String placeholders = String.join(",", Collections.nCopies(sourceColumns.size(), "?"));
        String insertSql = "INSERT INTO " + table + " (" + String.join(",", sourceColumns) + ") VALUES (" + placeholders + ")";
        insertStatement = connection.prepareStatement(insertSql);
        
        if (cancel != null) {
            cancel.register(insertStatement);
        }
        
        // 准备 UPDATE 语句（UPSERT 模式）
        if ("UPSERT".equals(writeMode) && !keyColumns.isEmpty()) {
            var nonKeys = sourceColumns.stream()
                .filter(c -> !keyColumns.contains(c.toLowerCase(Locale.ROOT)))
                .toList();
            String assignments = nonKeys.isEmpty() 
                ? keyColumns.get(0) + "=" + keyColumns.get(0)
                : String.join(",", nonKeys.stream().map(c -> c + "=?").toList());
            String where = String.join(" AND ", keyColumns.stream().map(k -> k + "=?").toList());
            String updateSql = "UPDATE " + table + " SET " + assignments + " WHERE " + where;
            updateStatement = connection.prepareStatement(updateSql);
            
            if (cancel != null) {
                cancel.register(updateStatement);
            }
        }
    }
    
    public void writeBatch(RowBatch batch) throws Exception {
        if (connection == null) {
            throw new IllegalStateException("Writer not opened");
        }
        
        for (var row : batch.rows()) {
            if (cancel != null && cancel.isCancelled()) {
                throw new InterruptedException("写入已取消");
            }
            
            if ("UPSERT".equals(writeMode) && updateStatement != null) {
                writeUpsertRow(row);
            } else {
                writeAppendRow(row);
            }
        }
        
        if (pendingCount >= batchSize) {
            flush();
        }
    }
    
    private void writeAppendRow(Map<String, Object> row) throws Exception {
        for (int i = 0; i < insertColumns.size(); i++) {
            String col = insertColumns.get(i).toLowerCase(Locale.ROOT);
            insertStatement.setObject(i + 1, row.get(col));
        }
        insertStatement.addBatch();
        pendingCount++;
    }
    
    private void writeUpsertRow(Map<String, Object> row) throws Exception {
        // 先尝试 UPDATE
        var paramMeta = updateStatement.getParameterMetaData();
        int paramCount = paramMeta.getParameterCount();
        
        int pos = 1;
        // SET 子句参数（非键列）
        for (String col : insertColumns) {
            if (!keyColumns.contains(col.toLowerCase(Locale.ROOT))) {
                updateStatement.setObject(pos++, row.get(col.toLowerCase(Locale.ROOT)));
            }
        }
        // WHERE 子句参数（键列）
        for (String key : keyColumns) {
            Object v = row.get(key.toLowerCase(Locale.ROOT));
            if (v == null) throw new IllegalArgumentException("主键值为空: " + key);
            updateStatement.setObject(pos++, v);
        }
        
        int changed = updateStatement.executeUpdate();
        if (changed == 0) {
            // 不存在，执行 INSERT
            for (int i = 0; i < insertColumns.size(); i++) {
                String col = insertColumns.get(i).toLowerCase(Locale.ROOT);
                insertStatement.setObject(i + 1, row.get(col));
            }
            insertStatement.executeUpdate();
        }
        writtenCount++;
    }
    
    public void flush() throws Exception {
        if (pendingCount > 0 && !"UPSERT".equals(writeMode)) {
            insertStatement.executeBatch();
            writtenCount += pendingCount;
            pendingCount = 0;
        }
    }
    
    public void commit() throws Exception {
        flush();
        if (connection != null) {
            connection.commit();
        }
    }
    
    public void rollback() throws Exception {
        if (connection != null) {
            try { connection.rollback(); } catch (Exception ignored) {}
        }
    }
    
    public long getWrittenCount() {
        return writtenCount;
    }
    
    @Override
    public void close() throws Exception {
        if (insertStatement != null) try { insertStatement.close(); } catch (Exception ignored) {}
        if (updateStatement != null) try { updateStatement.close(); } catch (Exception ignored) {}
        if (connection != null) try { connection.close(); } catch (Exception ignored) {}
    }
}
