package com.example.governance.workflow;

import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskSchedulePollerTest {
    @Test void continuousNewSchedulesCannotPreventCycleFromReturningToEarlierFailures() {
        var schedules = mock(TaskScheduleStore.class); var poller = new TaskSchedulePoller(schedules);
        when(schedules.maxScheduleId()).thenReturn(101L, 201L);
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(101L))).thenReturn(
                java.util.stream.LongStream.rangeClosed(1, 100).mapToObj(id -> new TaskScheduleStore.DueSchedule(id, 1L)).toList());
        when(schedules.dueAfter(any(), eq(1L), eq(100L), eq(100), eq(101L))).thenReturn(
                java.util.List.of(new TaskScheduleStore.DueSchedule(101L, 1L)));
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(201L))).thenReturn(
                java.util.List.of(new TaskScheduleStore.DueSchedule(1L, 1L)));
        when(schedules.fireDue(eq(1L), any())).thenThrow(new OrchDefinition.ComponentUnavailableException("n", "source.plugin"));
        poller.ready(); poller.poll(); poller.poll(); poller.poll();
        verify(schedules, times(2)).fireDue(eq(1L), any());
        verify(schedules).dueAfter(any(), isNull(), eq(0L), eq(100), eq(201L));
    }
    @Test void unavailableFirstPageDoesNotStarveLaterSchedules() {
        var schedules = mock(TaskScheduleStore.class);
        var poller = new TaskSchedulePoller(schedules);
        poller.poll(); verifyNoInteractions(schedules);
        var first = java.util.stream.LongStream.rangeClosed(1, 100)
                .mapToObj(id -> new TaskScheduleStore.DueSchedule(id, 1L)).toList();
        when(schedules.maxScheduleId()).thenReturn(101L);
        when(schedules.dueAfter(any(), isNull(), eq(0L), eq(100), eq(101L))).thenReturn(first);
        when(schedules.dueAfter(any(), eq(1L), eq(100L), eq(100), eq(101L)))
                .thenReturn(java.util.List.of(new TaskScheduleStore.DueSchedule(101L, 1L)));
        when(schedules.fireDue(longThat(id -> id <= 100), any()))
                .thenThrow(new OrchDefinition.ComponentUnavailableException("node", "source.plugin"));
        doReturn(Optional.of(44L)).when(schedules).fireDue(eq(101L), any());
        poller.ready(); poller.poll(); poller.poll();
        verify(schedules).fireDue(eq(101L), any());
        verify(schedules).dueAfter(any(), eq(1L), eq(100L), eq(100), eq(101L));
    }
}
