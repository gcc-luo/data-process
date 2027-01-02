package com.example.governance.workflow;

import org.springframework.context.annotation.Bean;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@EnableScheduling
public class WorkflowConfiguration {
    static final String BUILTIN_COMPONENT_OWNER = "builtin";
    @Bean com.example.governance.workflow.catalog.ComponentCatalog componentCatalog() {
        var catalog = new com.example.governance.workflow.catalog.ComponentCatalog();
        catalog.replace(BUILTIN_COMPONENT_OWNER, catalog.snapshot(), "initial", OrchComponents.all());
        return catalog;
    }
    @Bean TaskVersionStore taskVersionStore(JdbcTemplate jdbc, PlatformTransactionManager tx, com.example.governance.lineage.TaskLineageService lineage) { return new TaskVersionStore(jdbc, tx, lineage); }
    @Bean OrchDraftStore orchDraftStore(JdbcTemplate jdbc, PlatformTransactionManager tx) { return new OrchDraftStore(jdbc, tx); }
    @Bean TaskDirectoryStore taskDirectoryStore(JdbcTemplate jdbc, PlatformTransactionManager tx) { return new TaskDirectoryStore(jdbc, tx); }
    @Bean ExecutionDataSourceProvider executionDataSourceProvider(DataSourceStore sources, com.example.governance.assets.driver.ConnectionFactory factory) { return new ExecutionDataSourceProvider(sources, factory); }
    @Bean WatermarkStore watermarkStore(JdbcTemplate jdbc) { return new WatermarkStore(jdbc); }
    @Bean HttpTargetGuard httpTargetGuard(@org.springframework.beans.factory.annotation.Value("${governance.http.allowed-hosts:}") String allowedHosts) { return new HttpTargetGuard(allowedHosts); }
    @Bean(destroyMethod = "close") CamelTaskRunner camelTaskRunner(ExecutionDataSourceProvider provider, WatermarkStore watermarks, HttpTargetGuard guard,
            @org.springframework.beans.factory.annotation.Value("${governance.orch.max-artifact-rows:50000}") int maxArtifactRows,
            org.apache.camel.CamelContext camelContext, com.example.governance.workflow.catalog.ComponentCatalog catalog) throws Exception {
        return new CamelTaskRunner(provider, watermarks, guard, maxArtifactRows, null, camelContext, catalog);
    }
    @Bean ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler(); scheduler.setPoolSize(3); scheduler.setThreadNamePrefix("scheduler-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true); scheduler.setAwaitTerminationSeconds(30); return scheduler;
    }
    @Bean ThreadPoolTaskExecutor workflowExecutor() {
        var executor = new ThreadPoolTaskExecutor(); executor.setCorePoolSize(2); executor.setMaxPoolSize(2); executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("workflow-"); executor.setWaitForTasksToCompleteOnShutdown(true); executor.setAwaitTerminationSeconds(30);
        return executor;
    }
    @Bean TaskExecutionLimiter taskExecutionLimiter(@org.springframework.beans.factory.annotation.Value("${governance.execution.max-concurrent:8}") int maxConcurrent) { return new TaskExecutionLimiter(maxConcurrent); }
    @Bean SmartInitializingSingleton recoverInterruptedRuns(TaskRunService taskRuns) { return taskRuns::recover; }
    @Bean TaskScheduleStore taskScheduleStore(JdbcTemplate jdbc, PlatformTransactionManager tx, TaskVersionStore tasks, TaskRunService runs) { return new TaskScheduleStore(jdbc, tx, tasks, runs); }
    @Bean TaskSchedulePoller taskSchedulePoller(TaskScheduleStore schedules) { return new TaskSchedulePoller(schedules); }
    @Bean TaskDefinitionValidator taskDefinitionValidator(DataSourceStore sources, com.example.governance.workflow.catalog.ComponentCatalog catalog) { return new TaskDefinitionValidator(sources, catalog); }
}
