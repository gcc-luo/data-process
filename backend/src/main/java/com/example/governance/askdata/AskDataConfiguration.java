package com.example.governance.askdata;

import com.example.governance.askdata.chat.AskDataChatOrchestrator;
import com.example.governance.askdata.chat.AskDataSessionStore;
import com.example.governance.askdata.engine.AskDataQueryExecutor;
import com.example.governance.askdata.engine.AskDataSchemaResolver;
import com.example.governance.askdata.engine.AskDataSqlValidator;
import com.example.governance.askdata.knowledge.AskDataKnowledgeDirStore;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;
import com.example.governance.askdata.log.AskDataLogStore;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.askdata.rag.InMemoryVectorIndexStore;
import com.example.governance.askdata.rag.VectorIndexStore;
import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.DatabaseInspector;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.example.governance.dataobject.DataMaskingService;
import com.example.governance.dataobject.ObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Spring configuration registering AskData stores, clients, and engines. */
@Configuration
public class AskDataConfiguration {

    @Bean
    AskDataModelStore askDataModelStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            CredentialCipher cipher) {
        return new AskDataModelStore(jdbc, txManager, cipher);
    }

    @Bean
    AskDataModelClient askDataModelClient(ObjectMapper mapper) {
        return new AskDataModelClient(mapper);
    }

    @Bean
    AskDataKnowledgeDirStore askDataKnowledgeDirStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager) {
        return new AskDataKnowledgeDirStore(jdbc, txManager);
    }

    @Bean
    AskDataKnowledgeStore askDataKnowledgeStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper) {
        return new AskDataKnowledgeStore(jdbc, txManager, mapper);
    }

    @Bean
    InMemoryVectorIndexStore vectorIndexStore(AskDataKnowledgeStore kbStore) {
        return new InMemoryVectorIndexStore(kbStore);
    }

    @Bean
    AskDataRagPipeline askDataRagPipeline(
            AskDataKnowledgeStore kbStore,
            AskDataModelStore modelStore,
            AskDataModelClient modelClient,
            VectorIndexStore vectorIndexStore) {
        return new AskDataRagPipeline(kbStore, modelStore, modelClient, vectorIndexStore);
    }

    @Bean
    AskDataSqlValidator askDataSqlValidator() {
        return new AskDataSqlValidator();
    }

    @Bean
    AskDataSchemaResolver askDataSchemaResolver(
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine,
            DataSourceStore dataSourceStore,
            DatabaseInspector databaseInspector) {
        return new AskDataSchemaResolver(biDatasetStore, biQueryEngine, dataSourceStore, databaseInspector);
    }

    @Bean
    AskDataQueryExecutor askDataQueryExecutor(
            AskDataSchemaResolver schemaResolver,
            ExecutionDataSourceProvider dataSourceProvider,
            BiDatasetStore biDatasetStore,
            BiQueryEngine biQueryEngine,
            ObjectStore objectStore,
            DataMaskingService masking) {
        return new AskDataQueryExecutor(
                schemaResolver, dataSourceProvider, biDatasetStore, biQueryEngine, objectStore, masking);
    }

    @Bean
    AskDataSessionStore askDataSessionStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper) {
        return new AskDataSessionStore(jdbc, txManager, mapper);
    }

    @Bean
    AskDataChatOrchestrator askDataChatOrchestrator(
            AskDataSessionStore sessionStore,
            AskDataModelStore modelStore,
            AskDataModelClient modelClient,
            AskDataRagPipeline ragPipeline,
            AskDataSchemaResolver schemaResolver,
            AskDataQueryExecutor queryExecutor,
            ObjectMapper mapper) {
        return new AskDataChatOrchestrator(
                sessionStore, modelStore, modelClient, ragPipeline, schemaResolver, queryExecutor, mapper);
    }

    @Bean
    AskDataLogStore askDataLogStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            AskDataKnowledgeStore kbStore,
            AskDataRagPipeline ragPipeline,
            AskDataSchemaResolver schemaResolver) {
        return new AskDataLogStore(jdbc, txManager, mapper, kbStore, ragPipeline, schemaResolver);
    }
}
