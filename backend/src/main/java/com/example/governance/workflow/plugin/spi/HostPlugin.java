package com.example.governance.workflow.plugin.spi;

/**
 * Host-facing metadata and lifecycle contract for trusted plugins.
 * A declaration does not make a component executable: the host must independently
 * validate the installed package, compatibility and runtime implementation.
 * The host invokes start at most once and calls close after every start attempt,
 * including failures. Implementations must release partially acquired resources.
 * The public no-argument constructor and descriptor() must not acquire external
 * resources or start threads; resource acquisition belongs in start().
 */
public interface HostPlugin extends AutoCloseable {
    String API_VERSION = "1";

    PluginDescriptor descriptor();

    void start() throws Exception;

    @Override
    void close() throws Exception;
}
