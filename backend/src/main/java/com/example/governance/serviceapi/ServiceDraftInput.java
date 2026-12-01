package com.example.governance.serviceapi;

import java.util.List;

/** Client-submitted service draft payload; server rebuilds trusted object snapshots. */
public record ServiceDraftInput(
        String name,
        String description,
        String method,
        String path,
        String mode,
        long sourceId,
        List<Long> objectIds,
        List<String> outputFields,
        List<ServiceInput.Parameter> parameters,
        List<ServiceDefinition.Condition> conditions,
        List<ServiceDefinition.Sort> sort,
        String sql,
        int maxPageSize) {}
