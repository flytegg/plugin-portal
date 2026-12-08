package gg.flyte.pluginportal.bootstrap;

/** The rest of Plugin Portal, loaded by name only after the self-update bootstrap has run. */
public interface PortalEntry {
    void enable() throws Exception;

    void disable();
}
