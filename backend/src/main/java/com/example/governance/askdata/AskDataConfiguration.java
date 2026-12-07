package com.example.governance.askdata;

import com.example.governance.askdata.knowledge.AskDataKnowledgeDirStore;
import com.example.governance.askdata.knowledge.AskDataKnowledgeStore;
import com.example.governance.askdata.model.AskDataModelClient;
import com.example.governance.askdata.model.AskDataModelStore;
import com.example.governance.askdata.rag.AskDataRagPipeline;
import com.example.governance.askdata.rag.InMemoryVectorIndexStore;
import com.example.governance.askdata.rag.VectorIndexStore;
import com.example.governance.assets.CredentialCipher;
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
}
