package com.example.governance.workflow.engine;

import com.example.governance.workflow.OrchDefinition;

/**
 * 任务执行引擎抽象接口。
 *
 * <p>不同实现适用于不同场景：
 * <ul>
 *   <li>{@code LightweightExecutor} - 全量物化，适合 &lt;5万行的小数据量业务处理</li>
 *   <li>{@code StreamingExecutor} - 流式处理，适合大数据量同步（百万级）</li>
 * </ul>
 */
public interface TaskExecutor {

    /**
     * 执行引擎标识
     */
    String engineId();

    /**
     * 检查此引擎是否能执行给定的定义
     *
     * @param definition 编排定义
     * @return true 如果能执行
     */
    boolean canExecute(OrchDefinition definition);

    /**
     * 执行编排定义
     *
     * @param definition 编排定义（已解析、已验证）
     * @param context    执行上下文
     * @return 执行结果
     * @throws Exception 执行过程中的异常
     */
    ExecutionResult execute(OrchDefinition definition, ExecutionContext context) throws Exception;

    /**
     * 获取此引擎的最大处理能力（行数）
     *
     * @return 最大行数，Long.MAX_VALUE 表示无上限
     */
    long maxCapacity();

    /**
     * 获取此引擎的推荐数据量阈值
     * 低于此值建议使用更轻量的引擎
     *
     * @return 推荐阈值行数
     */
    long recommendedThreshold();
}
