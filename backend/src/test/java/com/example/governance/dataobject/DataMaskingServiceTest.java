package com.example.governance.dataobject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DataMaskingServiceTest {
    @Test void maskValueAppliesEachStrategy() {
        assertEquals("1****4", DataMaskingService.maskValue("1234", MaskingStrategy.MASK));
        assertEquals("1****8", DataMaskingService.maskValue("13812345678", MaskingStrategy.MASK));
        assertEquals(null, DataMaskingService.maskValue("1234", MaskingStrategy.EMPTY));
        assertEquals("1234", DataMaskingService.maskValue("1234", MaskingStrategy.NONE));
        assertNotNull(DataMaskingService.maskValue("1234", MaskingStrategy.HASH));
        assertEquals("12****4", DataMaskingService.maskValue("1234", MaskingStrategy.PARTIAL));
        assertEquals("13****8", DataMaskingService.maskValue("13812345678", MaskingStrategy.PARTIAL));
        assertEquals("abc", DataMaskingService.maskValue("abc", MaskingStrategy.MASK));
        assertEquals("abc", DataMaskingService.maskValue("abc", MaskingStrategy.PARTIAL));
        assertEquals("12", DataMaskingService.maskValue("12", MaskingStrategy.MASK));
        assertNull(DataMaskingService.maskValue(null, MaskingStrategy.MASK));
        assertNull(DataMaskingService.maskValue(null, MaskingStrategy.HASH));
        assertNull(DataMaskingService.maskValue(null, MaskingStrategy.PARTIAL));
        assertNull(DataMaskingService.maskValue(null, MaskingStrategy.NONE));
        assertNull(DataMaskingService.maskValue(null, MaskingStrategy.EMPTY));
    }
    @Test void stricterPicksHigherLevelThenMoreAggressiveStrategy() {
        FieldClassification confidential = new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK);
        FieldClassification internal = new FieldClassification(1L, "phone", ClassificationLevel.INTERNAL, MaskingStrategy.EMPTY);
        FieldClassification publicNone = new FieldClassification(1L, "phone", ClassificationLevel.PUBLIC, MaskingStrategy.NONE);
        // 级别更高者优先（CONFIDENTIAL > INTERNAL > PUBLIC），与入参顺序无关
        assertEquals(confidential, DataMaskingService.stricter(confidential, internal));
        assertEquals(confidential, DataMaskingService.stricter(internal, confidential));
        assertEquals(internal, DataMaskingService.stricter(internal, publicNone));
        assertEquals(internal, DataMaskingService.stricter(publicNone, internal));
        // 同级取更激进策略：EMPTY > HASH > MASK > PARTIAL > NONE
        FieldClassification empty = new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.EMPTY);
        FieldClassification hash = new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.HASH);
        FieldClassification mask = new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK);
        FieldClassification partial = new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.PARTIAL);
        FieldClassification none = new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.NONE);
        assertEquals(empty, DataMaskingService.stricter(mask, empty));
        assertEquals(empty, DataMaskingService.stricter(empty, mask));
        assertEquals(hash, DataMaskingService.stricter(mask, hash));
        assertEquals(hash, DataMaskingService.stricter(hash, mask));
        assertEquals(mask, DataMaskingService.stricter(partial, mask));
        assertEquals(mask, DataMaskingService.stricter(none, mask));
        assertEquals(partial, DataMaskingService.stricter(none, partial));
        // 空值兜底与平手
        assertNull(DataMaskingService.stricter(null, null));
        assertEquals(confidential, DataMaskingService.stricter(confidential, null));
        assertEquals(confidential, DataMaskingService.stricter(null, confidential));
        assertEquals(mask, DataMaskingService.stricter(mask, new FieldClassification(2L, "tel", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK)));
    }
    @Test void hashIsDeterministicSha256Hex() {
        String h1 = DataMaskingService.maskValue("secret", MaskingStrategy.HASH);
        String h2 = DataMaskingService.maskValue("secret", MaskingStrategy.HASH);
        assertEquals(h1, h2);
        assertEquals(64, h1.length());
        assertEquals(h1, h1.toLowerCase());
        assertTrue(h1.matches("[0-9a-f]{64}"));
    }
    @Test void maskMasksMappedColumnsWhenNoPlaintextPermission() {
        Map<String, FieldClassification> byOutputName = new HashMap<>();
        byOutputName.put("phone", new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK));
        DataMaskingService.ColumnMapping mapping = new DataMaskingService.ColumnMapping(byOutputName);
        Map<String, Object> row1 = new LinkedHashMap<>();
        row1.put("id", 1);row1.put("phone", "13812345678");row1.put("name", "张三");row1.put("SUM(x)", 100);
        Map<String, Object> row2 = new LinkedHashMap<>();
        row2.put("id", 2);row2.put("phone", "13987654321");row2.put("name", "李四");
        List<Map<String, Object>> rows = List.of(row1, row2);
        DataMaskingService.MaskResult result = DataMaskingService.mask(rows, mapping, false);
        assertTrue(result.anyMasked());
        assertEquals("1****8", result.rows().get(0).get("phone"));
        assertEquals("1****1", result.rows().get(1).get("phone"));
        assertEquals(1, result.rows().get(0).get("id"));
        assertEquals("张三", result.rows().get(0).get("name"));
        assertEquals(100, result.rows().get(0).get("SUM(x)"));
        assertEquals("李四", result.rows().get(1).get("name"));
        assertEquals(4, result.rows().get(0).size());
        assertEquals(3, result.rows().get(1).size());
        assertEquals(2, result.rows().size());
    }
    @Test void maskKeepsPlaintextWhenPermissionGranted() {
        Map<String, FieldClassification> byOutputName = new HashMap<>();
        byOutputName.put("phone", new FieldClassification(1L, "phone", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.MASK));
        DataMaskingService.ColumnMapping mapping = new DataMaskingService.ColumnMapping(byOutputName);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1);row.put("phone", "13812345678");
        DataMaskingService.MaskResult result = DataMaskingService.mask(List.of(row), mapping, true);
        assertFalse(result.anyMasked());
        assertEquals("13812345678", result.rows().get(0).get("phone"));
        assertEquals(1, result.rows().get(0).get("id"));
    }
    @Test void maskLeavesUnmappedColumnsAndNullsUntouched() {
        Map<String, FieldClassification> byOutputName = new HashMap<>();
        byOutputName.put("email", new FieldClassification(1L, "email", ClassificationLevel.CONFIDENTIAL, MaskingStrategy.HASH));
        DataMaskingService.ColumnMapping mapping = new DataMaskingService.ColumnMapping(byOutputName);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("SUM(x)", 999);row.put("email", "a@b.com");row.put("note", "keep");
        Map<String, Object> nullRow = new LinkedHashMap<>();
        nullRow.put("email", null);
        DataMaskingService.MaskResult result = DataMaskingService.mask(List.of(row, nullRow), mapping, false);
        assertTrue(result.anyMasked());
        assertEquals(999, result.rows().get(0).get("SUM(x)"));
        assertEquals(64, ((String) result.rows().get(0).get("email")).length());
        assertNull(result.rows().get(1).get("email"));
        assertEquals("keep", result.rows().get(0).get("note"));
    }
    @Test void maskHandlesEmptyRowsAndEmptyMapping() {
        DataMaskingService.MaskResult emptyRows = DataMaskingService.mask(List.of(), new DataMaskingService.ColumnMapping(Map.of()), false);
        assertFalse(emptyRows.anyMasked());
        assertTrue(emptyRows.rows().isEmpty());
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("a", 1);
        DataMaskingService.MaskResult emptyMapping = DataMaskingService.mask(List.of(row), new DataMaskingService.ColumnMapping(Map.of()), false);
        assertFalse(emptyMapping.anyMasked());
        assertEquals(1, emptyMapping.rows().get(0).get("a"));
    }
}
