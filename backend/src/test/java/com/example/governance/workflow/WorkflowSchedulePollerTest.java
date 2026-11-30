package com.example.governance.workflow;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkflowSchedulePollerTest {
    @Test void continuousNewSchedulesCannotPreventCycleFromReturningToEarlierFailures() {
        var schedules = mock(WorkflowScheduleStore.class); var dispatcher = mock(WorkflowDispatcher.class);
        var poller = new WorkflowSchedulePoller(schedules, dispatcher);
        when(schedules.maxScheduleId()).thenReturn(101L, 201L);
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(101L))).thenReturn(
                java.util.stream.LongStream.rangeClosed(1, 100).mapToObj(id -> new WorkflowScheduleStore.DueSchedule(id, 1L)).toList());
        when(schedules.dueAfter(any(), eq(1L), eq(100L), eq(100), eq(101L))).thenReturn(
                List.of(new WorkflowScheduleStore.DueSchedule(101L, 1L)));
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(201L))).thenReturn(
                List.of(new WorkflowScheduleStore.DueSchedule(1L, 1L)));
        when(schedules.fireDue(eq(1L), any())).thenThrow(new OrchDefinition.ComponentUnavailableException("n", "source.plugin"));
        poller.ready(); poller.poll(); poller.poll(); poller.poll();
        verify(schedules, times(2)).fireDue(eq(1L), any());
        verify(schedules).dueAfter(any(), isNull(), eq(0L), eq(100), eq(201L));
    }
    @Test void waitsForReadinessAndContinuesAfterOneScheduleFails() {
        var schedules = mock(WorkflowScheduleStore.class);
        var dispatcher = mock(WorkflowDispatcher.class);
        var poller = new WorkflowSchedulePoller(schedules, dispatcher);
        poller.poll(); verifyNoInteractions(schedules);
        when(schedules.maxScheduleId()).thenReturn(2L);
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(2L))).thenReturn(List.of(
                new WorkflowScheduleStore.DueSchedule(1L, 1L), new WorkflowScheduleStore.DueSchedule(2L, 1L)));
        when(schedules.fireDue(eq(1L), any())).thenThrow(new IllegalStateException());
        when(schedules.fireDue(eq(2L), any())).thenReturn(Optional.of(44L));
        poller.ready(); poller.poll();
        verify(dispatcher).dispatch(44L);
    }
    @Test void unavailableFirstPageDoesNotStarveLaterSchedules() {
        var schedules = mock(WorkflowScheduleStore.class); var dispatcher = mock(WorkflowDispatcher.class);
        var poller = new WorkflowSchedulePoller(schedules, dispatcher);
        var first = java.util.stream.LongStream.rangeClosed(1, 100)
                .mapToObj(id -> new WorkflowScheduleStore.DueSchedule(id, 1L)).toList();
        when(schedules.maxScheduleId()).thenReturn(101L);
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(101L))).thenReturn(first);
        when(schedules.dueAfter(any(), eq(1L), eq(100L), eq(100), eq(101L)))
                .thenReturn(List.of(new WorkflowScheduleStore.DueSchedule(101L, 1L)));
        when(schedules.fireDue(longThat(id -> id <= 100), any()))
                .thenThrow(new OrchDefinition.ComponentUnavailableException("node", "source.plugin"));
        doReturn(Optional.of(44L)).when(schedules).fireDue(eq(101L), any());
        poller.ready(); poller.poll(); poller.poll();
        verify(dispatcher).dispatch(44L);
        verify(schedules).dueAfter(any(), eq(1L), eq(100L), eq(100), eq(101L));
    }
}
