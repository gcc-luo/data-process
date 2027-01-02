package com.example.governance.agent;

import com.example.governance.agent.file.ExcelInspectionService;
import com.example.governance.agent.manual.ManualLibrary;
import com.example.governance.agent.runtime.AgentExecutionEngine;
import com.example.governance.agent.runtime.DynamicChatModelFactory;
import com.example.governance.agent.runtime.MysqlCheckpointSaver;
import com.example.governance.agent.session.AgentAttachmentStore;
import com.example.governance.agent.session.AgentMessageStore;
import com.example.governance.agent.session.AgentPendingActionStore;
import com.example.governance.agent.session.AgentRunStore;
import com.example.governance.agent.session.AgentSessionStore;
import com.example.governance.agent.session.ContextWindowCompactor;
import com.example.governance.agent.spi.AgentDomainRouter;
import com.example.governance.agent.spi.AgentToolRegistry;
import com.example.governance.agent.spi.PlatformAgentTool;
import com.example.governance.agent.tools.file.ExcelTools;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.security.AuditLog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Spring configuration registering AI Agent Copilot stores, file tools, checkpoints, and execution engine. */
@Configuration
public class AgentConfiguration {

    @Bean
    AgentSessionStore agentSessionStore(JdbcTemplate jdbc) {
        return new AgentSessionStore(jdbc);
    }

    @Bean
    AgentMessageStore agentMessageStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        return new AgentMessageStore(jdbc, txManager);
    }

    @Bean
    AgentRunStore agentRunStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        return new AgentRunStore(jdbc, txManager);
    }

    @Bean
    AgentPendingActionStore agentPendingActionStore(JdbcTemplate jdbc) {
        return new AgentPendingActionStore(jdbc);
    }

    @Bean
    AgentAttachmentStore agentAttachmentStore(JdbcTemplate jdbc) {
        return new AgentAttachmentStore(jdbc);
    }

    @Bean
    ContextWindowCompactor contextWindowCompactor() {
        return new ContextWindowCompactor();
    }

    @Bean
    ExcelTools excelTools(
            AgentAttachmentStore attachmentStore,
            ExcelInspectionService inspectionService,
            ObjectMapper objectMapper,
            @Value("${governance.agent.upload-dir:./data/agent-uploads}") String uploadDir) {
        return new ExcelTools(attachmentStore, inspectionService, objectMapper, uploadDir);
    }

    @Bean
    PlatformAgentTool fileInspectExcelTool(ExcelTools excelTools) {
        return excelTools.inspectExcelTool();
    }

    @Bean
    PlatformAgentTool fileReadRowsTool(ExcelTools excelTools) {
        return excelTools.readRowsTool();
    }

    @Bean
    MysqlCheckpointSaver mysqlCheckpointSaver(AgentRunStore runStore, ObjectMapper objectMapper) {
        return new MysqlCheckpointSaver(runStore, objectMapper);
    }

    @Bean
    DynamicChatModelFactory dynamicChatModelFactory(AskDataModelStore askDataModelStore) {
        return new DynamicChatModelFactory(askDataModelStore);
    }

    @Bean
    AgentExecutionEngine agentExecutionEngine(
            DynamicChatModelFactory modelFactory,
            AgentDomainRouter domainRouter,
            AgentToolRegistry registry,
            AgentSessionStore sessionStore,
            AgentMessageStore messageStore,
            AgentRunStore runStore,
            AgentPendingActionStore pendingActionStore,
            ContextWindowCompactor compactor,
            MysqlCheckpointSaver checkpointSaver,
            AuditLog auditLog,
            ObjectMapper objectMapper,
            AgentAttachmentStore attachmentStore,
            ManualLibrary manualLibrary,
            @Value("${governance.agent.upload-dir:./data/agent-uploads}") String uploadDir) {
        return new AgentExecutionEngine(
                modelFactory,
                domainRouter,
                registry,
                sessionStore,
                messageStore,
                runStore,
                pendingActionStore,
                compactor,
                checkpointSaver,
                auditLog,
                objectMapper,
                attachmentStore,
                manualLibrary,
                uploadDir);
    }
}
