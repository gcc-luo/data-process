package com.example.governance.bi;

import com.example.governance.assets.DataSourceStore;
import com.example.governance.assets.ExecutionDataSourceProvider;
import com.example.governance.bi.chart.BiChartQueryEngine;
import com.example.governance.bi.chart.BiChartStore;
import com.example.governance.bi.dashboard.BiDashboardGroupStore;
import com.example.governance.bi.dashboard.BiDashboardStore;
import com.example.governance.bi.dataset.BiDatasetGroupStore;
import com.example.governance.bi.dataset.BiDatasetStore;
import com.example.governance.bi.engine.BiQueryEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
public class BiConfiguration {

    @Bean
    BiDatasetGroupStore biDatasetGroupStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        return new BiDatasetGroupStore(jdbc, txManager);
    }

    @Bean
    BiDatasetStore biDatasetStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            BiDatasetGroupStore groupStore) {
        return new BiDatasetStore(jdbc, txManager, mapper, groupStore);
    }

    @Bean
    BiQueryEngine biQueryEngine(DataSourceStore dataSourceStore, ExecutionDataSourceProvider dataSourceProvider) {
        return new BiQueryEngine(dataSourceStore, dataSourceProvider);
    }

    @Bean
    BiDashboardGroupStore biDashboardGroupStore(JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        return new BiDashboardGroupStore(jdbc, txManager);
    }

    @Bean
    BiChartStore biChartStore(JdbcTemplate jdbc, PlatformTransactionManager txManager, ObjectMapper mapper) {
        return new BiChartStore(jdbc, txManager, mapper);
    }

    @Bean
    BiDashboardStore biDashboardStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager txManager,
            ObjectMapper mapper,
            BiDashboardGroupStore groupStore,
            BiChartStore chartStore) {
        return new BiDashboardStore(jdbc, txManager, mapper, groupStore, chartStore);
    }

    @Bean
    BiChartQueryEngine biChartQueryEngine(BiDatasetStore datasetStore, BiQueryEngine queryEngine) {
        return new BiChartQueryEngine(datasetStore, queryEngine);
    }
}
