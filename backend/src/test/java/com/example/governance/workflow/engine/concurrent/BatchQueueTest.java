package com.example.governance.workflow.engine.concurrent;

import com.example.governance.workflow.engine.camel.RowBatch;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BatchQueueTest {
    
    @Test
    void putAndTake() throws Exception {
        var queue = new BatchQueue(10);
        
        var batch = new RowBatch(List.of("id"), List.of(Map.of("id", 1)), 0, true);
        assertTrue(queue.put(batch));
        
        var taken = queue.take();
        assertNotNull(taken);
        assertEquals(1, taken.rows().size());
    }
    
    @Test
    void backpressureWhenFull() throws Exception {
        var queue = new BatchQueue(2);
        
        var batch = new RowBatch(List.of("id"), List.of(), 0, false);
        assertTrue(queue.put(batch));
        assertTrue(queue.put(batch));
        
        // 队列已满，第三次 put 应该阻塞
        AtomicInteger putCount = new AtomicInteger(0);
        Thread producer = new Thread(() -> {
            try {
                queue.put(batch); // 这会阻塞
                putCount.incrementAndGet();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.start();
        
        Thread.sleep(50);
        assertEquals(0, putCount.get()); // 还没放进去
        
        queue.take(); // 消费一个，释放空间
        producer.join(1000);
        assertEquals(1, putCount.get()); // 现在放进去了
    }
    
    @Test
    void closeSignalsEnd() throws Exception {
        var queue = new BatchQueue(10);
        queue.close();
        
        assertFalse(queue.put(new RowBatch(List.of(), List.of(), 0, true)));
        assertNull(queue.take());
    }
    
    @Test
    void multipleBatches() throws Exception {
        var queue = new BatchQueue(10);
        
        for (int i = 0; i < 5; i++) {
            var batch = new RowBatch(List.of("id"), List.of(Map.of("id", i)), i, i == 4);
            queue.put(batch);
        }
        
        assertEquals(5, queue.size());
        
        for (int i = 0; i < 5; i++) {
            var batch = queue.take();
            assertNotNull(batch);
            assertEquals(i, batch.batchIndex());
        }
        
        assertTrue(queue.isEmpty());
    }
}
