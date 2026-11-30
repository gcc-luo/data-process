package com.example.governance.workflow;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkflowComponentPreflightTest {
    @Test void retryChecksPendingSuccessorsBeforeReexecutingFailedNode() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db); var tx = new DataSourceTransactionManager(db);
        var tasks = new TaskVersionStore(jdbc, tx);
        long first = OrchFixtures.published(tasks, "first", "{}");
        long second = OrchFixtures.published(tasks, "second", "{}");
        var definitions = new WorkflowDefinitionStore(jdbc, tx);
        long workflow = definitions.create("daily", List.of(new WorkflowDefinitionStore.Node("a", first, 1),
                new WorkflowDefinitionStore.Node("b", second, 1)), List.of(new WorkflowGraph.Edge("a", "b")));
        var runner = mock(CamelTaskRunner.class);
        var runs = new WorkflowRunStore(jdbc, tx, definitions, tasks, runner);
        long run = runs.create(workflow, 1, LocalDate.now());
        runs.claimReady(run); runs.finish(run, "a", false);
        doAnswer(call -> {
            TaskVersionStore.Version task = call.getArgument(0);
            if (task.taskId() == second) throw new OrchDefinition.ComponentUnavailableException("p", "source.plugin");
            return null;
        }).when(runner).requireExecutableComponents(any());
        var failure = assertThrows(OrchDefinition.ComponentUnavailableException.class, () -> runs.retryFailed(run));
        assertTrue(failure.getMessage().contains("工作流节点 b"));
        assertEquals("FAILED", runs.status(run));
        assertEquals("PENDING", runs.view(run).orElseThrow().nodes().stream().filter(n -> n.key().equals("b")).findFirst().orElseThrow().state());
    }

    @Test void unavailableComponentsDoNotCreateRunsAdvanceSchedulesOrChangeRetryStates() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db); var tx = new DataSourceTransactionManager(db);
        var tasks = new TaskVersionStore(jdbc, tx);
        long task = OrchFixtures.published(tasks, "task", "{}");
        var definitions = new WorkflowDefinitionStore(jdbc, tx);
        long workflow = definitions.create("daily", List.of(new WorkflowDefinitionStore.Node("n", task, 1)), List.of());
        var runner = mock(CamelTaskRunner.class);
        var runs = new WorkflowRunStore(jdbc, tx, definitions, tasks, runner);
        var unavailable = new OrchDefinition.ComponentUnavailableException("pluginNode", "source.plugin");
        doThrow(unavailable).when(runner).requireExecutableComponents(any());
        var failure = assertThrows(OrchDefinition.ComponentUnavailableException.class, () -> runs.create(workflow, 1, LocalDate.now()));
        assertTrue(failure.getMessage().contains("工作流节点 n"));
        assertTrue(failure.getMessage().contains("pluginNode"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM workflow_runs", Integer.class));

        var schedules = new WorkflowScheduleStore(jdbc, tx, definitions, runs);
        Instant now = Instant.parse("2026-11-30T00:00:00Z");
        long schedule = schedules.create(workflow, 1, "0 * * * * *", "UTC", now);
        long next = schedules.list().get(0).nextFireEpoch();
        assertThrows(OrchDefinition.ComponentUnavailableException.class,
                () -> schedules.fireDue(schedule, Instant.ofEpochMilli(next)));
        assertEquals(next, schedules.list().get(0).nextFireEpoch());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM workflow_runs", Integer.class));

        reset(runner);
        long run = runs.create(workflow, 1, LocalDate.now());
        runs.claimReady(run); runs.finish(run, "n", false);
        doThrow(unavailable).when(runner).requireExecutableComponents(any());
        assertThrows(OrchDefinition.ComponentUnavailableException.class, () -> runs.retryFailed(run));
        assertEquals("FAILED", runs.status(run));
        assertEquals("FAILED", runs.view(run).orElseThrow().nodes().get(0).state());

        assertTrue(runs.scheduleRetry(run, "n", 1, 1, now));
        assertThrows(OrchDefinition.ComponentUnavailableException.class, () -> runs.activateDueRetries(run, now.plusSeconds(1)));
        assertEquals("WAITING", runs.status(run));
        assertEquals("RETRY_WAIT", runs.view(run).orElseThrow().nodes().get(0).state());
    }
}
