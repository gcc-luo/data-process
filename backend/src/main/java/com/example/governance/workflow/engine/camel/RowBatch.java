package com.example.governance.workflow.engine.camel;

import java.util.List;
import java.util.Map;

/**
 * 行批次：流式处理中的数据单元。
 * 包含一批行数据及其列名信息。
 */
public record RowBatch(
    List<String> columns,
    List<Map<String, Object>> rows,
    long batchIndex,
    boolean lastBatch
) {
    public int size() {
        return rows.size();
    }
    
    public boolean isEmpty() {
        return rows.isEmpty();
    }
    
    /** 创建空批次（用于结束信号） */
    public static RowBatch empty(List<String> columns, long batchIndex) {
        return new RowBatch(columns, List.of(), batchIndex, true);
    }
    
    /** 合并两个批次（用于聚合） */
    public RowBatch merge(RowBatch other) {
        var mergedRows = new java.util.ArrayList<>(this.rows);
        mergedRows.addAll(other.rows);
        return new RowBatch(this.columns, mergedRows, this.batchIndex, other.lastBatch);
    }
}
