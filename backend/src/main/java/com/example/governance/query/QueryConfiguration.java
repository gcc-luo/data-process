package com.example.governance.query;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class QueryConfiguration {
    @Bean QueryLimits queryLimits(@org.springframework.beans.factory.annotation.Value("${governance.query.max-concurrency:8}") int concurrency, @org.springframework.beans.factory.annotation.Value("${governance.query.timeout-seconds:30}") int timeout, @org.springframework.beans.factory.annotation.Value("${governance.query.max-rows:1000}") int maxRows) { return new QueryLimits(concurrency, timeout, maxRows); }
}
