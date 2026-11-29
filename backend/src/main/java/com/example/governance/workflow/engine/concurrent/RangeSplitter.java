package com.example.governance.workflow.engine.concurrent;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 主键范围分片器：将数据按主键范围分成多个片段，支持并行读取。
 * 
 * <p>分片策略：
 * <ul>
 *   <li>查询主键最小值和最大值</li>
 *   <li>按范围均匀分成 N 个片段</li>
 *   <li>每个片段生成一个 SQL 条件</li>
 * </ul>
 */
public final class RangeSplitter {
    
    private final DataSource dataSource;
    private final String table;
    private final String splitColumn;
    private final int splitCount;
    
    public RangeSplitter(DataSource dataSource, String table, String splitColumn, int splitCount) {
        this.dataSource = dataSource;
        this.table = table;
        this.splitColumn = splitColumn;
        this.splitCount = Math.max(1, splitCount);
    }
    
    /**
     * 获取分片列表
     * 
     * @return 分片列表，每个分片包含 SQL 条件和参数
     */
    public List<Split> split() throws Exception {
        if (splitCount <= 1) {
            return List.of(new Split(null, new Object[0]));
        }
        
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            
            // 查询最小值和最大值
            ResultSet rs = stmt.executeQuery(
                "SELECT MIN(" + splitColumn + "), MAX(" + splitColumn + ") FROM " + table
            );
            
            if (!rs.next() || rs.getObject(1) == null) {
                return List.of(new Split(null, new Object[0])); // 空表
            }
            
            long min = rs.getLong(1);
            long max = rs.getLong(2);
            
            if (min == max) {
                return List.of(new Split(null, new Object[0])); // 只有一个值
            }
            
            // 计算每个分片的范围
            long range = max - min + 1;
            long chunkSize = (range + splitCount - 1) / splitCount; // 向上取整
            
            List<Split> splits = new ArrayList<>();
            for (int i = 0; i < splitCount; i++) {
                long start = min + i * chunkSize;
                long end = start + chunkSize - 1;
                
                if (i == splitCount - 1) {
                    // 最后一个分片，确保覆盖到最大值
                    end = max;
                }
                
                if (start > max) break;
                
                String condition = splitColumn + " >= ? AND " + splitColumn + " <= ?";
                Object[] params = new Object[]{start, end};
                splits.add(new Split(condition, params));
            }
            
            return splits;
        }
    }
    
    /**
     * 单个分片
     */
    public record Split(String condition, Object[] params) {
        /**
         * 将分片条件应用到基础 SQL
         */
        public String applyTo(String baseSql) {
            if (condition == null) return baseSql;
            // 假设 baseSql 是 SELECT ... FROM table
            return baseSql + " WHERE " + condition;
        }
        
        /**
         * 将分片条件插入到已有 WHERE 子句
         */
        public String applyToWithWhere(String baseSql, String existingWhere) {
            if (condition == null) return baseSql;
            if (existingWhere == null || existingWhere.isBlank()) {
                return baseSql + " WHERE " + condition;
            }
            return baseSql + " WHERE " + existingWhere + " AND " + condition;
        }
    }
}
