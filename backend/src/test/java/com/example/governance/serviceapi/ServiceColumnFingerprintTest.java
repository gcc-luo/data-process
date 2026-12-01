package com.example.governance.serviceapi;

import com.example.governance.dataobject.ObjectMetadata.Column;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceColumnFingerprintTest {
    private Column col(int ordinal, String name, int jdbc, String nullable, String remarks) {
        return new Column(ordinal, name, "VARCHAR", jdbc, 32, null, nullable, "NO",
                "NO", "NO", null, remarks);
    }

    @Test void orderAndRemarksDoNotChangeTheFingerprint() {
        var id = col(1, "编号", Types.VARCHAR, "NO", null);
        var label = col(2, "名称", Types.VARCHAR, "YES", "旧注释");
        String original = ServiceColumnFingerprint.of(List.of(id, label));
        assertTrue(original.matches("[0-9a-f]{64}"));
        assertEquals(original, ServiceColumnFingerprint.of(List.of(
                col(2, "名称", Types.VARCHAR, "YES", "新注释"), id)));
        assertNotEquals(original, ServiceColumnFingerprint.of(List.of(id,
                col(2, "名称", Types.NVARCHAR, "YES", "旧注释"))));
    }

    @Test void ambiguousShapeCannotBePublished() {
        var id = col(1, "id", Types.INTEGER, "NO", null);
        assertThrows(IllegalArgumentException.class, () -> ServiceColumnFingerprint.of(List.of()));
        assertThrows(IllegalArgumentException.class, () -> ServiceColumnFingerprint.of(List.of(id, id)));
        assertThrows(IllegalArgumentException.class, () -> ServiceColumnFingerprint.of(List.of(
                col(1, "id", Types.INTEGER, "UNKNOWN", null))));
    }
}