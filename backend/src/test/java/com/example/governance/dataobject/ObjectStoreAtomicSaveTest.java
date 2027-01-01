package com.example.governance.dataobject;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
/**
 * PUT 字段分级整批原子性回归：批内任一条失败必须整体回滚，不留半更新状态
 * （修复：原先逐条 saveFieldClassification 各自隐式事务，中途失败只留失败审计）。
 */
@SpringBootTest
class ObjectStoreAtomicSaveTest {
    @Autowired ObjectStore store;
    @Autowired JdbcTemplate jdbc;
    private static final String OBJECT_NAME = "原子分级测试", DIR_NAME = "原子分级测试目录";
    @BeforeEach void setup() {
        cleanup();
        jdbc.update("INSERT INTO data_sources(id,name,source_type,version_profile,host,port,database_name,username,password_cipher) VALUES (9892,'原子分级源','MYSQL','MYSQL:8.x','localhost',3306,'test','test','cipher')");
    }
    @AfterEach void cleanup() {
        jdbc.update("DELETE FROM data_object_fields WHERE object_id IN (SELECT id FROM data_objects WHERE display_name='" + OBJECT_NAME + "')");
        jdbc.update("DELETE FROM data_objects WHERE display_name='" + OBJECT_NAME + "'");
        jdbc.update("DELETE FROM object_directories WHERE name='" + DIR_NAME + "'");
    }
    @Test void batchSaveRollsBackCompletelyOnMidLoopFailure() {
        long dir = store.createDirectory(DIR_NAME, null);
        var fields = List.of(
            new ObjectStore.Field(1, "id", "INT", null, null, "NO", "YES", null),
            new ObjectStore.Field(2, "phone", "VARCHAR", null, null, "YES", "NO", null));
        long objectId = store.register(dir, new ObjectStore.Identity(9892, "test", "schema_a", "customers_atomic", "TABLE"), OBJECT_NAME, "", fields);
        store.saveFieldClassification(objectId, "id", ClassificationLevel.INTERNAL, MaskingStrategy.HASH);
        // 第二条 level=null 触发 NPE，模拟批内中途失败
        assertThrows(Exception.class, () -> store.saveFieldClassifications(objectId, Arrays.asList(
            new FieldClassification(objectId, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK),
            new FieldClassification(objectId, "broken", null, MaskingStrategy.NONE))));
        assertEquals("HASH", jdbc.queryForObject("SELECT masking_strategy FROM data_object_fields WHERE object_id=" + objectId + " AND field_name='id'", String.class), "既有配置不受影响");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM data_object_fields WHERE object_id=" + objectId + " AND field_name='phone' AND classification_level<>'PUBLIC'", Integer.class), "失败前已写入的条目应随事务整体回滚");
    }
}
