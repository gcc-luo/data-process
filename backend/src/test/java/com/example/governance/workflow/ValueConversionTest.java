package com.example.governance.workflow;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ValueConversionTest {

    /**
     * 回归：source 节点读取 DATE 列后先转成字符串 "2026-02-01"，field-map 声明 DATETIME 时
     * 旧实现直接 String.replace(' ', 'T') 得到 "2026-02-01T"，LocalDateTime.parse 在 index 10 失败，
     * 报「Text '2026-02-01' could not be parsed at index 10」。
     */
    @Test void dateOnlyStringBecomesStartOfDayTimestamp() {
        Object converted = ValueConversion.convertType("2026-02-01", "DATETIME");
        assertInstanceOf(Timestamp.class, converted);
        assertEquals(Timestamp.valueOf("2026-02-01 00:00:00"), converted);
    }

    @Test void sqlDateAndLocalDateBecomeTimestamps() {
        assertEquals(Timestamp.valueOf("2026-02-01 00:00:00"), ValueConversion.convertType(Date.valueOf("2026-02-01"), "DATETIME"));
        assertEquals(Timestamp.valueOf("2026-02-01 00:00:00"), ValueConversion.convertType(LocalDate.of(2026, 2, 1), "DATETIME"));
        assertEquals(Timestamp.valueOf("2026-02-01 08:30:00"), ValueConversion.convertType(Timestamp.valueOf("2026-02-01 08:30:00"), "DATETIME"));
    }

    @Test void datetimeStringsKeepOriginalTime() {
        assertEquals(Timestamp.valueOf("2026-02-01 08:30:00"), ValueConversion.convertType("2026-02-01 08:30:00", "DATETIME"));
        assertEquals(Timestamp.valueOf("2026-02-01 08:30:00"), ValueConversion.convertType("2026-02-01T08:30:00", "DATETIME"));
    }

    @Test void numericTargetsAcceptJdbcValues() {
        assertEquals(3000L, ValueConversion.convertType(3000, "INTEGER"));
        assertEquals(new BigDecimal("3000"), ValueConversion.convertType("3000", "DECIMAL"));
        assertEquals("2026-02-01", ValueConversion.convertType(Date.valueOf("2026-02-01"), "STRING"));
    }
}
