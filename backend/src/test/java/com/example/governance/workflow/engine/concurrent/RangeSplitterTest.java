package com.example.governance.workflow.engine.concurrent;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.*;

class RangeSplitterTest {
    
    private static DriverManagerDataSource db() {
        return new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    }
    
    private static void exec(DataSource s, String sql) {
        try (var c = s.getConnection(); var st = c.createStatement()) { st.execute(sql); } 
        catch (Exception e) { throw new RuntimeException(e); }
    }
    
    @Test
    void splitEmptyTable() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        
        var splitter = new RangeSplitter(db, "t", "id", 4);
        var splits = splitter.split();
        
        assertEquals(1, splits.size());
        assertNull(splits.get(0).condition());
    }
    
    @Test
    void splitSingleValue() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        exec(db, "INSERT INTO t VALUES (5)");
        
        var splitter = new RangeSplitter(db, "t", "id", 4);
        var splits = splitter.split();
        
        assertEquals(1, splits.size());
        assertNull(splits.get(0).condition());
    }
    
    @Test
    void splitRangeInto4Chunks() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        for (int i = 1; i <= 100; i++) {
            exec(db, "INSERT INTO t VALUES (" + i + ")");
        }
        
        var splitter = new RangeSplitter(db, "t", "id", 4);
        var splits = splitter.split();
        
        assertEquals(4, splits.size());
        
        // 验证分片范围
        assertEquals("id >= ? AND id <= ?", splits.get(0).condition());
        assertEquals(1L, splits.get(0).params()[0]);
        assertEquals(25L, splits.get(0).params()[1]);
        
        // Chunk 2: [51, 75]
        assertEquals(51L, splits.get(2).params()[0]);
        assertEquals(75L, splits.get(2).params()[1]);
        // Chunk 3: [76, 100] — 最后一个分片覆盖到最大值
        assertEquals(76L, splits.get(3).params()[0]);
        assertEquals(100L, splits.get(3).params()[1]);
    }
    
    @Test
    void splitWithSinglePartition() throws Exception {
        var db = db();
        exec(db, "CREATE TABLE t(id INT)");
        exec(db, "INSERT INTO t VALUES (1),(2),(3)");
        
        var splitter = new RangeSplitter(db, "t", "id", 1);
        var splits = splitter.split();
        
        assertEquals(1, splits.size());
        assertNull(splits.get(0).condition()); // 单分片无条件
    }
}
