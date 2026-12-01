package com.example.governance.serviceapi;

import com.example.governance.assets.CredentialCipher;
import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.driver.ConnectionFactory;
import com.example.governance.dataobject.ObjectMetadata;
import com.example.governance.dataobject.ObjectStore;
import com.example.governance.query.QueryLimits;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
public class ServiceConfiguration {
    @Bean
    ServiceCredentialStore serviceCredentialStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager manager,
            CredentialCipher cipher,
            DataSourceStore sources,
            ConnectionFactory factory) {
        return new ServiceCredentialStore(jdbc, manager, cipher, sources, factory);
    }

    @Bean
    SqlDialectSupport sqlDialectSupport(
            @Value("${governance.data-service.verified-sql-dialects:}") List<String> verifiedDialects) {
        return new SqlDialectSupport(verifiedDialects);
    }

    @Bean
    ServiceDefinitionValidator serviceDefinitionValidator(
            JdbcTemplate jdbc,
            DataSourceStore sources,
            ObjectStore objects,
            ObjectMetadata metadata,
            ServiceCredentialStore credentials,
            SqlDialectSupport dialectSupport,
            QueryLimits limits) {
        return new ServiceDefinitionValidator(jdbc, sources, objects, metadata, credentials, dialectSupport, limits);
    }

    @Bean
    ServiceDefinitionStore serviceDefinitionStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager manager,
            ObjectMapper mapper,
            ServiceDefinitionValidator validator) {
        return new ServiceDefinitionStore(
                jdbc, manager, mapper, validator::validateDraft, validator::validatePublish);
    }

    @Bean
    SpaceAccess spaceAccess(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        return new SpaceAccess(jdbc, manager);
    }

    @Bean
    SpaceStore spaceStore(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        return new SpaceStore(jdbc, manager);
    }

    @Bean
    ServiceQueryExecutor serviceQueryExecutor(
            DataSourceStore sources,
            ObjectStore objects,
            ObjectMetadata metadata,
            ServiceCredentialStore credentials,
            SqlDialectSupport dialectSupport,
            QueryLimits limits) {
        return new ServiceQueryExecutor(sources, objects, metadata, credentials, dialectSupport, limits);
    }
}
