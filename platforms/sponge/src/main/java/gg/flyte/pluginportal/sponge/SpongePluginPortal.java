package gg.flyte.pluginportal.sponge;

import com.google.inject.Inject;
import gg.flyte.pluginportal.bootstrap.SelfUpdate;
import org.spongepowered.api.Server;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.lifecycle.ConstructPluginEvent;
import org.spongepowered.api.event.lifecycle.RegisterCommandEvent;
import org.spongepowered.api.event.lifecycle.StartedEngineEvent;
import org.spongepowered.api.event.lifecycle.StoppingEngineEvent;
import org.spongepowered.plugin.PluginContainer;
import org.spongepowered.plugin.builtin.jvm.Plugin;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.file.Path;
import java.util.jar.JarFile;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Sponge main class, plain Java on purpose: it runs the self-update bootstrap before any Kotlin class
 * loads, then starts the rest of Plugin Portal by name. Sponge has no update folder, so like Velocity this
 * class moves Plugin Portal's own staged JAR into place at shutdown.
 */
@Plugin("pluginportal")
public final class SpongePluginPortal {
    private final PluginContainer container;
    private final File dataDirectory;
    private final Logger logger = Logger.getLogger("PluginPortal");
    private SelfUpdate selfUpdate;
    private SpongeEntry portal;

    @Inject
    public SpongePluginPortal(PluginContainer container, @ConfigDir(sharedRoot = false) Path configDirectory) {
        this.container = container;
        this.dataDirectory = configDirectory.toFile();
        bridgeLogging();
    }

    @Listener
    public void construct(ConstructPluginEvent event) {
        File pending = new File(dataDirectory, "pending-updates");
        File jar = ownJar();
        File[] before = pending.listFiles((dir, name) -> name.endsWith(".jar") && (jar == null || !name.equals(jar.getName())));
        boolean hadPending = before != null && before.length > 0;
        try {
            if (jar == null) throw new IOException("could not find Plugin Portal's JAR in the mods folder");
            String minecraft = Sponge.platform().minecraftVersion().name();
            selfUpdate = new SelfUpdate(new SelfUpdate.Host(logger, dataDirectory, jar, pending,
                    container.metadata().version().toString(), "sponge", minecraft, "pp", true));
            selfUpdate.boot();
        } catch (Throwable t) {
            logger.log(Level.WARNING, "[self-update] Could not start the updater: " + t, t);
        }
        if (selfUpdate != null && !selfUpdate.enabling()) return;
        try {
            portal = (SpongeEntry) Class.forName("gg.flyte.pluginportal.sponge.SpongePortal", true, getClass().getClassLoader())
                    .getConstructor(PluginContainer.class, File.class, File.class, boolean.class)
                    .newInstance(container, dataDirectory, jar, hadPending);
            if (selfUpdate != null) selfUpdate.awaitingEnable();
        } catch (Throwable t) {
            failed(t);
        }
    }

    @Listener
    public void registerCommands(RegisterCommandEvent<Command.Raw> event) {
        if (portal == null || (selfUpdate != null && !selfUpdate.enabling())) return;
        try {
            portal.registerCommands(event);
            if (selfUpdate != null) selfUpdate.awaitingEnable();
        } catch (Throwable t) {
            portal = null;
            failed(t);
        }
    }

    @Listener
    public void started(StartedEngineEvent<Server> event) {
        if (portal == null || (selfUpdate != null && !selfUpdate.enabling())) return;
        try {
            portal.enableWithCleanup();
        } catch (Throwable t) {
            portal = null;
            failed(t);
            return;
        }
        if (selfUpdate != null) selfUpdate.started();
    }

    @Listener
    public void stopping(StoppingEngineEvent<Server> event) {
        disable();
        if (selfUpdate != null) selfUpdate.applyOwnPending();
    }

    private void disable() {
        try {
            if (portal != null) portal.disable();
        } catch (Throwable t) {
            logger.log(Level.WARNING, "Plugin Portal did not stop cleanly: " + t, t);
        }
        portal = null;
    }

    private void failed(Throwable t) {
        Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
        logger.log(Level.SEVERE, "Plugin Portal failed to start: " + cause + ". The self-updater already ran: "
                + "a fixed release, or the last working JAR after two failed starts, loads on the next restart.", cause);
        if (selfUpdate != null) selfUpdate.failed();
    }

    /** ModLauncher reports a union: code source, not a file, so fall back to the mods folder JAR that holds this class. */
    private File ownJar() {
        try {
            URI uri = SpongePluginPortal.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            if ("file".equals(uri.getScheme()) && new File(uri).isFile()) return new File(uri);
        } catch (Throwable ignored) {
            // Fall through to the mods folder.
        }
        File[] jars = Sponge.game().gameDirectory().resolve("mods").toFile()
                .listFiles((dir, name) -> name.endsWith(".jar"));
        if (jars == null) return null;
        String self = SpongePluginPortal.class.getName().replace('.', '/') + ".class";
        for (File file : jars) {
            try (JarFile jar = new JarFile(file)) {
                if (jar.getEntry(self) != null) return file;
            } catch (IOException ignored) {
                // Not a readable JAR.
            }
        }
        return null;
    }

    /** Shared code logs through java.util.logging; send it to this plugin's Sponge logger so it reaches the console and logs. */
    private void bridgeLogging() {
        org.apache.logging.log4j.Logger target = container.logger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                String message = record.getMessage();
                Throwable thrown = record.getThrown();
                int level = record.getLevel().intValue();
                if (level >= Level.SEVERE.intValue()) target.error(message, thrown);
                else if (level >= Level.WARNING.intValue()) target.warn(message, thrown);
                else if (level >= Level.INFO.intValue()) target.info(message, thrown);
                else target.debug(message, thrown);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
    }
}
