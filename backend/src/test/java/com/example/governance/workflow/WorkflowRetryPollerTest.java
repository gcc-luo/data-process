package com.example.governance.workflow;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkflowRetryPollerTest {
    @Test void continuousNewRetriesCannotPreventCycleFromReturningToEarlierFailures() {
        var runs = mock(WorkflowRunStore.class); var dispatcher = mock(WorkflowDispatcher.class);
        var poller = new WorkflowRetryPoller(runs, dispatcher);
        when(runs.maxRunId()).thenReturn(101L, 201L);
        when(runs.dueRetriesAfter(any(), eq(0L), eq(100), eq(101L)))
                .thenReturn(java.util.stream.LongStream.rangeClosed(1, 100).boxed().toList());
        when(runs.dueRetriesAfter(any(), eq(100L), eq(100), eq(101L))).thenReturn(List.of(101L));
        when(runs.dueRetriesAfter(any(), eq(0L), eq(100), eq(201L))).thenReturn(List.of(1L));
        when(runs.activateDueRetries(eq(1L), any())).thenThrow(new OrchDefinition.ComponentUnavailableException("n", "source.plugin"));
        poller.ready(); poller.poll(); poller.poll(); poller.poll();
        verify(runs, times(2)).activateDueRetries(eq(1L), any());
        verify(runs).dueRetriesAfter(any(), eq(0L), eq(100), eq(201L));
    }
    @Test void dispatchesOnlyRetriesActivatedAfterReadiness() {
        var runs = mock(WorkflowRunStore.class); var dispatcher = mock(WorkflowDispatcher.class);
        var poller = new WorkflowRetryPoller(runs, dispatcher);
        poller.poll(); verifyNoInteractions(runs);
        when(runs.maxRunId()).thenReturn(2L);
        when(runs.dueRetriesAfter(any(), eq(0L), eq(100), eq(2L))).thenReturn(List.of(1L, 2L));
        when(runs.activateDueRetries(eq(1L), any())).thenReturn(true);
        when(runs.activateDueRetries(eq(2L), any())).thenReturn(false);
        poller.ready(); poller.poll();
        verify(dispatcher).dispatch(1); verify(dispatcher, never()).dispatch(2);
    }
    @Test void unavailableFirstPageDoesNotStarveLaterRetries() {
        var runs = mock(WorkflowRunStore.class); var dispatcher = mock(WorkflowDispatcher.class);
        var poller = new WorkflowRetryPoller(runs, dispatcher);
        when(runs.maxRunId()).thenReturn(101L);
        when(runs.dueRetriesAfter(any(), eq(0L), eq(100), eq(101L)))
                .thenReturn(java.util.stream.LongStream.rangeClosed(1, 100).boxed().toList());
        when(runs.dueRetriesAfter(any(), eq(100L), eq(100), eq(101L))).thenReturn(List.of(101L));
        when(runs.activateDueRetries(longThat(id -> id <= 100), any()))
                .thenThrow(new OrchDefinition.ComponentUnavailableException("node", "source.plugin"));
        doReturn(true).when(runs).activateDueRetries(eq(101L), any());
        poller.ready(); poller.poll(); poller.poll();
        verify(dispatcher).dispatch(101L);
        verify(runs).dueRetriesAfter(any(), eq(100L), eq(100), eq(101L));
    }
}
