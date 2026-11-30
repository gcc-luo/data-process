package com.example.governance.workflow;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ComponentPreflightApiTest {
    @Test void taskStartAndRetryReturnNodeAndComponentInJson() {
        var runs = mock(TaskRunService.class);
        var unavailable = new OrchDefinition.ComponentUnavailableException("pluginNode", "source.plugin");
        when(runs.start(anyLong(), anyInt(), any(), any(), any())).thenThrow(unavailable);
        doThrow(unavailable).when(runs).retry(anyLong(), anyLong(), any());
        var controller = new TaskController(null, null, null, null, runs, null, null, null, null);
        var start = controller.run(1, new TaskController.RunRequest(1, LocalDate.now(), null), null);
        var retry = controller.retry(1, 1, null);
        for (var result : new org.springframework.http.ResponseEntity<?>[]{start, retry}) {
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, result.getStatusCode());
            var message = ((Map<?, ?>) result.getBody()).get("error").toString();
            assertTrue(message.contains("pluginNode"));
            assertTrue(message.contains("source.plugin"));
        }
    }

    @Test void workflowStartAndRetryReturnNodeAndComponentInJson() {
        var service = mock(WorkflowRunService.class);
        var unavailable = new OrchDefinition.ComponentUnavailableException("pluginNode", "source.plugin");
        when(service.start(anyLong(), anyInt(), any(), any())).thenThrow(unavailable);
        doThrow(unavailable).when(service).retry(anyLong(), any());
        var controller = new WorkflowController(null, null, null, service, null, null);
        var start = controller.start(1, new WorkflowController.RunRequest(1, LocalDate.now()), null);
        var retry = controller.retry(1, null);
        for (var result : new org.springframework.http.ResponseEntity<?>[]{start, retry}) {
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, result.getStatusCode());
            var message = ((Map<?, ?>) result.getBody()).get("error").toString();
            assertTrue(message.contains("pluginNode"));
            assertTrue(message.contains("source.plugin"));
        }
    }
}
