package com.example.governance.mysql;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest
class DataClassificationMigrationTest {
    @Autowired JdbcTemplate jdbc;
    @Test void dataObjectFieldsHasClassificationColumnsWithDefaults() {
        Function<String,String> defaultValue = value -> value == null ? null : value.replaceAll("^'|'$", "");
        List<Map.Entry<String,String>> columns = jdbc.query(
            "SELECT COLUMN_NAME, COLUMN_DEFAULT FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME='DATA_OBJECT_FIELDS' AND COLUMN_NAME IN ('CLASSIFICATION_LEVEL','MASKING_STRATEGY')",
            (r,n) -> Map.entry(r.getString(1), defaultValue.apply(r.getString(2))));
        var defaults = columns.stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertEquals("PUBLIC", defaults.get("CLASSIFICATION_LEVEL"));
        assertEquals("NONE", defaults.get("MASKING_STRATEGY"));
    }
}
