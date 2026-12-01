package com.example.governance.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ExecutionEngineSelectionTest {
    @Test void reportsTheActualExecutorSelectedForEachDefinition() throws Exception {
        var mapper = new ObjectMapper();
        var camel = new DefaultCamelContext();
        try (var runner = new CamelTaskRunner(id -> null, null, new HttpTargetGuard(""), 50000, null, camel)) {
            var linear = OrchDefinition.parse(mapper.readTree("""
                {"schemaVersion":1,"nodes":[
                  {"id":"s","component":"source.mysql","config":{"sourceId":1}},
                  {"id":"k","component":"sink.mysql","config":{"sourceId":2}}],
                  "edges":[{"id":"e","from":"s","to":"k"}]}
                """));
            var unsupported = OrchDefinition.parse(mapper.readTree("""
                {"schemaVersion":1,"nodes":[{"id":"h","component":"source.http","config":{}}],"edges":[]}
                """));
            assertEquals("CAMEL_ROUTE", runner.executionEngine(linear));
            assertEquals("UNSUPPORTED", runner.executionEngine(unsupported));

            var retry = OrchDefinition.parse(mapper.readTree("""
                {"schemaVersion":1,"nodes":[
                  {"id":"s","component":"source.mysql","retry":{"enabled":true,"maxAttempts":2,"intervalSeconds":1,"backoff":"FIXED","maxIntervalSeconds":2},"config":{"sourceId":1}},
                  {"id":"k","component":"sink.mysql","config":{"sourceId":2}}],
                  "edges":[{"id":"e","from":"s","to":"k"}]}
                """));
            var selection = runner.executionSelection(retry);
            assertNull(selection.executor());
            assertEquals("UNSUPPORTED", selection.explanation().engineId());
            assertEquals("NODE_RETRY", selection.explanation().reasonCode());
        } finally { camel.stop(); }
    }
}
