package gg.flyte.pluginportal.bootstrap;

/** The rest of Plugin Portal, loaded by name only after the self-update bootstrap has run. */
public interface PortalEntry {
    void enable() throws Exception;

    /** Velocity and Sponge do not disable a runtime whose startup throws. */
    default void enableWithCleanup() throws Exception {
        try {
            enable();
        } catch (Throwable failure) {
            try {
                disable();
            } catch (Throwable cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    void disable();
}
