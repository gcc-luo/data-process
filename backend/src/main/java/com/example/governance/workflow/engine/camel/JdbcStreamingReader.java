package com.example.governance.workflow.engine.camel;

import com.example.governance.workflow.RunCancelContext;
import com.example.governance.workflow.SqlParameters;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;
import java.util.function.Consumer;

/**
 * JDBC 流式读取器：使用游标逐批读取数据，不全量加载。
 * 
 * <p>关键特性：
 * <ul>
 *   <li>使用 {@code fetchSize} 控制每次从数据库获取的行数</li>
 *   <li>通过回调函数逐批传递数据，内存占用恒定</li>
 *   <li>支持取消操作</li>
 * </ul>
 */
public final class JdbcStreamingReader implements AutoCloseable {
    
    private final DataSource dataSource;
    private final String sql;
    private final List<Object> parameters;
    private final int fetchSize;
    private final RunCancelContext cancel;
    
    private Connection connection;
    private PreparedStatement statement;
    private ResultSet resultSet;
    private List<String> columns;
    
    public JdbcStreamingReader(DataSource dataSource, String sql, List<Object> parameters, 
                               int fetchSize, RunCancelContext cancel) {
        this.dataSource = dataSource;
        this.sql = sql;
        this.parameters = parameters != null ? parameters : List.of();
        this.fetchSize = Math.max(100, Math.min(fetchSize, 10000));
        this.cancel = cancel;
    }
    
    public void open() throws Exception {
        connection = dataSource.getConnection();
        connection.setReadOnly(true);
        
        var parsed = SqlParameters.parse(sql);
        statement = connection.prepareStatement(parsed.jdbcSql());
        statement.setFetchSize(fetchSize);
        
        // 绑定参数
        for (int i = 0; i < parameters.size(); i++) {
            statement.setObject(i + 1, parameters.get(i));
        }
        
        if (cancel != null) {
            cancel.register(statement);
        }
        
        resultSet = statement.executeQuery();
        
        // 读取列名
        var meta = resultSet.getMetaData();
        columns = new ArrayList<>();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            columns.add(meta.getColumnLabel(i).toLowerCase(Locale.ROOT));
        }
    }
    
    public List<String> getColumns() {
        return columns;
    }
    
    /**
     * 逐批读取数据
     * 
     * @param batchSize 每批行数
     * @param consumer  批次消费者
     * @return 总读取行数
     */
    public long readBatches(int batchSize, Consumer<RowBatch> consumer) throws Exception {
        if (resultSet == null) {
            throw new IllegalStateException("Reader not opened");
        }
        
        long totalRead = 0;
        long batchIndex = 0;
        List<Map<String, Object>> batch = new ArrayList<>(batchSize);
        
        while (resultSet.next()) {
            if (cancel != null && cancel.isCancelled()) {
                throw new InterruptedException("读取已取消");
            }
            
            batch.add(readRow());
            totalRead++;
            
            if (batch.size() >= batchSize) {
                consumer.accept(new RowBatch(columns, new ArrayList<>(batch), batchIndex, false));
                batch.clear();
                batchIndex++;
            }
        }
        
        // 发送最后一批
        if (!batch.isEmpty()) {
            consumer.accept(new RowBatch(columns, batch, batchIndex, true));
        } else {
            consumer.accept(RowBatch.empty(columns, batchIndex));
        }
        
        return totalRead;
    }
    
    private Map<String, Object> readRow() throws Exception {
        var row = new LinkedHashMap<String, Object>();
        for (int i = 0; i < columns.size(); i++) {
            Object value = resultSet.getObject(i + 1);
            row.put(columns.get(i), convertValue(value));
        }
        return row;
    }
    
    private Object convertValue(Object value) {
        if (value == null) return null;
        if (value instanceof java.math.BigDecimal || value instanceof String || value instanceof Boolean) return value;
        if (value instanceof Number n) return new java.math.BigDecimal(n.toString());
        if (value instanceof java.sql.Date || value instanceof java.sql.Timestamp || value instanceof java.sql.Time) return value.toString();
        if (value instanceof java.time.LocalDate || value instanceof java.time.LocalDateTime || 
            value instanceof java.time.OffsetDateTime || value instanceof java.time.Instant) return value.toString();
        if (value instanceof byte[]) return value;
        return value.toString();
    }
    
    @Override
    public void close() throws Exception {
        if (resultSet != null) try { resultSet.close(); } catch (Exception ignored) {}
        if (statement != null) try { statement.close(); } catch (Exception ignored) {}
        if (connection != null) try { connection.close(); } catch (Exception ignored) {}
    }
}
