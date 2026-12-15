package gg.flyte.pluginportal.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import gg.flyte.pluginportal.bootstrap.PortalEntry;
import gg.flyte.pluginportal.bootstrap.SelfUpdate;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Velocity main class, plain Java on purpose: it runs the self-update bootstrap before any Kotlin class
 * loads, then starts the rest of Plugin Portal by name. Velocity has no update folder, so this class also
 * moves Plugin Portal's own staged JAR into place at shutdown, even when the rest failed to start.
 */
public final class VelocityPluginPortal {
    private final ProxyServer proxy;
    private final File dataDirectory;
    private final Logger logger = Logger.getLogger("PluginPortal");
    private SelfUpdate selfUpdate;
    private PortalEntry portal;

    @Inject
    public VelocityPluginPortal(ProxyServer proxy, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.dataDirectory = dataDirectory.toFile();
    }

    @Subscribe
    public void initialize(ProxyInitializeEvent event) {
        File pending = new File(dataDirectory, "pending-updates");
        boolean hadPending = false;
        try {
            File jar = new File(VelocityPluginPortal.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File[] before = pending.listFiles((dir, name) -> name.endsWith(".jar") && !name.equals(jar.getName()));
            hadPending = before != null && before.length > 0;
            String version = proxy.getPluginManager().getPlugin("pluginportal")
                    .flatMap(p -> p.getDescription().getVersion()).orElse("unknown");
            selfUpdate = new SelfUpdate(new SelfUpdate.Host(logger, dataDirectory, jar, pending, version, "velocity", null, "ppv", true));
            selfUpdate.boot();
        } catch (Throwable t) {
            logger.log(Level.WARNING, "[self-update] Could not start the updater: " + t, t);
        }
        if (selfUpdate != null && !selfUpdate.enabling()) return;
        try {
            portal = (PortalEntry) Class.forName("gg.flyte.pluginportal.velocity.VelocityPortal", true, getClass().getClassLoader())
                    .getConstructor(ProxyServer.class, File.class, Object.class, boolean.class)
                    .newInstance(proxy, dataDirectory, this, hadPending);
            portal.enableWithCleanup();
        } catch (Throwable t) {
            portal = null;
            Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            logger.log(Level.SEVERE, "Plugin Portal failed to start: " + cause + ". The self-updater already ran: "
                    + "a fixed release, or the last working JAR after two failed starts, loads on the next restart.", cause);
            if (selfUpdate != null) selfUpdate.failed();
            return;
        }
        if (selfUpdate != null) selfUpdate.started();
    }

    @Subscribe
    public void shutdown(ProxyShutdownEvent event) {
        try {
            if (portal != null) portal.disable();
        } catch (Throwable t) {
            logger.log(Level.WARNING, "Plugin Portal did not stop cleanly: " + t, t);
        }
        if (selfUpdate != null) selfUpdate.applyOwnPending();
    }
}
