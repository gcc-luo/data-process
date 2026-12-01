package com.example.governance.serviceapi;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServiceDocumentationTest {
    @Test void exportsPublishedSnapshotAndExcludesOfflineSpaceGrants() {
        var definitions = mock(ServiceDefinitionStore.class);
        var spaces = mock(SpaceStore.class);
        var published = new ServiceDefinition("已发布名称", "", "GET", "orders", "OBJECT", 1,
                List.of(), List.of("id"), List.of(), List.of(), List.of(), null, 100);
        var changedDraft = new ServiceDefinition("未发布名称", "", "GET", "new-path", "OBJECT", 1,
                List.of(), List.of("id"), List.of(), List.of(), List.of(), null, 100);
        when(definitions.find(10)).thenReturn(new ServiceDefinitionStore.Draft(10, 2, "PUBLISHED", 1L, changedDraft));
        when(definitions.version(10, 1)).thenReturn(published);
        var controller = new ServiceManagementController(definitions, null, null, spaces, null, null);
        assertEquals("orders", controller.documentation(10).path());
        when(spaces.find(3)).thenReturn(new SpaceStore.SpaceView(3, "空间", "", "", true, "", ""));
        when(spaces.listGrants(3)).thenReturn(List.of(
                new SpaceStore.GrantView(3, 10, "订单", "GET", "orders", "PUBLISHED", 30),
                new SpaceStore.GrantView(3, 11, "旧服务", "GET", "old", "OFFLINE", 20)));
        var docs = new SpaceManagementController(spaces, definitions, null).documentation(3);
        assertEquals(1, docs.services().size());
        assertEquals("已发布名称", docs.services().get(0).name());
        assertEquals(30, docs.services().get(0).limitPerMinute());
        when(definitions.find(11)).thenReturn(new ServiceDefinitionStore.Draft(11, 1, "OFFLINE", 1L, published));
        assertThrows(IllegalStateException.class, () -> controller.documentation(11));
    }
    @Test void contractDoesNotExposeInternalSqlOrDataSourceDetails() throws Exception {
        var definition = new ServiceDefinition("订单", "说明", "POST", "orders", "SQL", 123,
                List.of(new ServiceDefinition.ObjectRef(1, 123, "secret-identity", 1, "secret-hash")),
                List.of("result_id"), List.of(new ServiceInput.Parameter("id", "INTEGER", true)), List.of(), List.of(),
                "SELECT secret_column FROM internal_table", 50);
        var doc = ServiceDocumentation.from(definition, 3, 60);
        String json = new ObjectMapper().writeValueAsString(doc);
        assertEquals(3, doc.version());
        assertEquals(60, doc.limitPerMinute());
        assertEquals(List.of("result_id"), doc.outputFields());
        assertFalse(json.contains("internal_table"));
        assertFalse(json.contains("secret-identity"));
        assertFalse(json.contains("sourceId"));
    }
}
