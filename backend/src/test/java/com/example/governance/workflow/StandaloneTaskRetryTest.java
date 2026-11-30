package com.example.governance.workflow;

import com.example.governance.security.AuditLog;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StandaloneTaskRetryTest {
    @Test void componentPreflightRejectsStartAndRetryWithoutCreatingOrMutatingRun() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate();
        var jdbc = new JdbcTemplate(db); var manager = new DataSourceTransactionManager(db);
        var tasks = new TaskVersionStore(jdbc, manager); long task = OrchFixtures.published(tasks, "task", "{}");
        var runner = mock(CamelTaskRunner.class);
        var executor = mock(ThreadPoolTaskExecutor.class);
        var service = new TaskRunService(jdbc, tasks, runner, executor, mock(AuditLog.class));
        var tx = new TransactionTemplate(manager); var date = LocalDate.of(2026, 11, 30);
        doThrow(new OrchDefinition.ComponentUnavailableException("pluginNode", "source.plugin"))
                .when(runner).requireExecutableComponents(any());
        var failure = assertThrows(OrchDefinition.ComponentUnavailableException.class,
                () -> tx.execute(status -> service.start(task, 1, date, null)));
        assertTrue(failure.getMessage().contains("pluginNode"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_runs WHERE task_id=?", Integer.class, task));
        verify(executor, never()).execute(any(Runnable.class));

        reset(runner);
        long run = tx.execute(status -> service.start(task, 1, date, null));
        jdbc.update("UPDATE task_runs SET state='FAILED' WHERE id=?", run);
        jdbc.update("UPDATE task_run_attempts SET state='FAILED' WHERE run_id=?", run);
        doThrow(new OrchDefinition.ComponentUnavailableException("pluginNode", "source.plugin"))
                .when(runner).requireExecutableComponents(any());
        assertThrows(OrchDefinition.ComponentUnavailableException.class,
                () -> tx.executeWithoutResult(status -> service.retry(task, run, null)));
        assertEquals("FAILED", jdbc.queryForObject("SELECT state FROM task_runs WHERE id=?", String.class, run));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM task_run_attempts WHERE run_id=?", Integer.class, run));
        verify(executor, times(1)).execute(any(Runnable.class));
    }

    @Test void failedRunCanRetryWithPinnedVersionAndAttemptHistory() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate(); var jdbc = new JdbcTemplate(db); var manager = new DataSourceTransactionManager(db);
        var tasks = new TaskVersionStore(jdbc, manager); long task = OrchFixtures.published(tasks, "task", "{}");
        var jobs = new CopyOnWriteArrayList<Runnable>(); var executor = mock(ThreadPoolTaskExecutor.class);
        doAnswer(call -> { jobs.add(call.getArgument(0)); return null; }).when(executor).execute(any(Runnable.class));
        var runner = mock(CamelTaskRunner.class); doThrow(new IllegalStateException("sensitive")).doReturn(null).when(runner).execute(any(), any(), any(), any(), any(), anyInt(), anyInt());
        var audit = mock(AuditLog.class); var service = new TaskRunService(jdbc, tasks, runner, executor, audit);
        var date = LocalDate.of(2026, 11, 16); var tx = new TransactionTemplate(manager);
        long run = tx.execute(status -> service.start(task, 1, date, null)); jobs.get(0).run();
        assertEquals("FAILED", service.list(task).get(0).state());
        tasks.addVersion(task, "{\"updated\":true}");
        tx.executeWithoutResult(status -> service.retry(task, run, null)); assertEquals(2, jobs.size());
        jobs.get(1).run(); var view = service.list(task).get(0);
        assertEquals("SUCCEEDED", view.state()); assertEquals(1, view.taskVersion());
        assertEquals(java.util.List.of("FAILED", "SUCCEEDED"), view.attempts().stream().map(TaskRunService.Attempt::state).toList());
        assertEquals("任务执行失败", view.attempts().get(0).errorMessage());
        verify(runner, times(2)).execute(argThat(version -> version.version() == 1), argThat(ctx -> date.equals(ctx.businessDate())), any(), any(), any(), anyInt(), anyInt());
        verify(audit).success(null, "task.retry", "task_run", run);
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> service.retry(task, run, null)));
        assertThrows(IllegalArgumentException.class, () -> tx.executeWithoutResult(status -> service.retry(task + 1, run, null)));
    }
    @Test void recoveryAndConcurrentRetryCannotRunAnOldAttemptTwice() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(db).load().migrate(); var jdbc = new JdbcTemplate(db); var manager = new DataSourceTransactionManager(db);
        var tasks = new TaskVersionStore(jdbc, manager); long task = OrchFixtures.published(tasks, "task", "{}");
        var jobs = new CopyOnWriteArrayList<Runnable>(); var executor = mock(ThreadPoolTaskExecutor.class);
        doAnswer(call -> { jobs.add(call.getArgument(0)); return null; }).when(executor).execute(any(Runnable.class));
        var runner = mock(CamelTaskRunner.class); var service = new TaskRunService(jdbc, tasks, runner, executor, mock(AuditLog.class));
        long run = new TransactionTemplate(manager).execute(status -> service.start(task,1,LocalDate.now(),null));
        assertEquals(1, service.recover()); assertEquals("INTERRUPTED", service.list(task).get(0).attempts().get(0).state());
        var gate = new java.util.concurrent.CountDownLatch(1); var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Boolean> retry = () -> { gate.await(); try { new TransactionTemplate(manager).executeWithoutResult(status -> service.retry(task,run,null)); return true; } catch (IllegalStateException ex) { return false; } };
            var a = pool.submit(retry); var b = pool.submit(retry); gate.countDown();
            assertEquals(1, (a.get() ? 1 : 0) + (b.get() ? 1 : 0));
            assertEquals(2,jobs.size()); jobs.get(0).run();
            assertEquals("PENDING",service.list(task).get(0).state()); verify(runner, never()).execute(any(),any(),any(),any(),any(),anyInt(),anyInt());
            jobs.get(1).run(); var view = service.list(task).get(0);
            assertEquals("SUCCEEDED",view.state()); assertEquals(java.util.List.of("INTERRUPTED","SUCCEEDED"),view.attempts().stream().map(TaskRunService.Attempt::state).toList());
            verify(runner,times(1)).execute(any(),any(),any(),any(),any(),anyInt(),anyInt());
        } finally { pool.shutdownNow(); }
    }
}
