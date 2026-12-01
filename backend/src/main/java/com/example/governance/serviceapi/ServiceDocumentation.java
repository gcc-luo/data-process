package com.example.governance.serviceapi;

import java.util.List;

/** Public-facing contract, deliberately excluding SQL, source identities and credentials. */
public record ServiceDocumentation(String name, String description, String method, String path,
        long version, List<ServiceInput.Parameter> parameters, int maxPageSize,
        List<String> outputFields, Integer limitPerMinute) {
    public static ServiceDocumentation from(ServiceDefinition definition, long version, Integer limit) {
        return new ServiceDocumentation(definition.name(), definition.description(), definition.method(),
                definition.path(), version, definition.parameters(), definition.maxPageSize(),
                definition.outputFields(), limit);
    }
}
