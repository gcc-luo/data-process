package com.example.governance.serviceapi;

import java.util.List;

public record ServiceDefinition(String name, String description, String method, String path,
        String mode, long sourceId, List<ObjectRef> objects, List<String> outputFields,
        List<ServiceInput.Parameter> parameters, List<Condition> conditions, List<Sort> sort,
        String sql, int maxPageSize) {
    public record ObjectRef(long id, long sourceId, String identityHash, long version, String metadataHash) {}
    public record Condition(String field, String operator, String parameter) {}
    public record Sort(String field, String direction) {}
}
