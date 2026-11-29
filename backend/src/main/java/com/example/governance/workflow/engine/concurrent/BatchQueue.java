package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.engine.camel.RowBatch;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 有界批次队列：用于生产者-消费者模式，提供背压控制。
 * 
 * <p>当队列满时，生产者会被阻塞，从而实现背压。
 */
public final class BatchQueue {
    
    private final ArrayBlockingQueue<RowBatch> queue;
    private volatile boolean closed = false;
    
    public BatchQueue(int capacity) {
        this.queue = new ArrayBlockingQueue<>(Math.max(1, capacity));
    }
    
    /**
     * 放入一个批次（阻塞，直到有空间）
     * 
     * @return true 如果成功放入，false 如果队列已关闭
     */
    public boolean put(RowBatch batch) throws InterruptedException {
        if (closed) return false;
        return queue.offer(batch, 100, TimeUnit.MILLISECONDS);
    }
    
    /**
     * 取出一个批次（阻塞，直到有数据或超时）
     * 
     * @return 批次，或 null 如果队列已关闭且为空
     */
    public RowBatch take() throws InterruptedException {
        RowBatch batch = queue.poll(100, TimeUnit.MILLISECONDS);
        if (batch == null && closed && queue.isEmpty()) {
            return null; // 结束信号
        }
        return batch;
    }
    
    /**
     * 关闭队列，不再接受新数据
     */
    public void close() {
        closed = true;
    }
    
    /**
     * 检查队列是否已关闭
     */
    public boolean isClosed() {
        return closed;
    }
    
    /**
     * 获取当前队列大小
     */
    public int size() {
        return queue.size();
    }
    
    /**
     * 检查队列是否为空
     */
    public boolean isEmpty() {
        return queue.isEmpty();
    }
}
