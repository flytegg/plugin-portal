package gg.flyte.pluginportal.plugin;

import gg.flyte.pluginportal.bootstrap.PortalEntry;
import gg.flyte.pluginportal.bootstrap.SelfUpdate;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.util.logging.Level;

/**
 * Bukkit main class, plain Java on purpose: it runs the self-update bootstrap before any Kotlin class
 * loads, then starts the rest of Plugin Portal by name. A release that fails anywhere after this point
 * still gets replaced by the next one.
 */
public class PluginPortal extends JavaPlugin {
    public static PluginPortal instance;

    private SelfUpdate selfUpdate;
    private PortalEntry portal;

    @Override
    public void onLoad() {
        instance = this;
        if (selfUpdate != null) return;
        try {
            selfUpdate = new SelfUpdate(new SelfUpdate.Host(getLogger(), getDataFolder(), loadedJar(), getServer().getUpdateFolderFile(),
                    getDescription().getVersion(), platform(), minecraft(), "pp", false));
            selfUpdate.boot();
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "[self-update] Could not start the updater: " + t, t);
        }
    }

    @Override
    public void onEnable() {
        if (selfUpdate == null) onLoad();
        if (selfUpdate != null && !selfUpdate.enabling()) {
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            portal = (PortalEntry) Class.forName("gg.flyte.pluginportal.plugin.BukkitPortal", true, getClassLoader())
                    .getConstructor(JavaPlugin.class, File.class)
                    .newInstance(this, loadedJar());
            portal.enable();
        } catch (Throwable t) {
            Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            getLogger().log(Level.SEVERE, "Plugin Portal failed to start: " + cause + ". The self-updater already ran: "
                    + "a fixed release, or the last working JAR after two failed starts, loads on the next restart.", cause);
            if (selfUpdate != null) selfUpdate.failed();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        if (selfUpdate != null) selfUpdate.started();
    }

    @Override
    public void onDisable() {
        try {
            if (portal != null) portal.disable();
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "Plugin Portal did not stop cleanly: " + t, t);
        }
        portal = null;
        if (selfUpdate != null) {
            selfUpdate.stop();
            selfUpdate.applyOwnPending();
        }
    }

    /** Paper may load a remapped copy; updates and rollback act on the JAR in the plugins folder. */
    private File loadedJar() {
        File loaded = getFile();
        File parent = loaded.getParentFile();
        if (parent != null && ".paper-remapped".equals(parent.getName())) {
            File original = new File(parent.getParentFile(), loaded.getName());
            if (original.exists()) return original;
        }
        return loaded;
    }

    private String platform() {
        if (hasClass("io.papermc.paper.threadedregions.RegionizedServer")) return "folia";
        String name = (getServer().getName() + " " + getServer().getVersion()).toLowerCase(java.util.Locale.ROOT);
        if (name.contains("paper") || name.contains("purpur") || name.contains("pufferfish")
                || hasClass("com.destroystokyo.paper.PaperConfig") || hasClass("io.papermc.paper.configuration.Configuration")) return "paper";
        return "spigot";
    }

    private String minecraft() {
        try {
            return getServer().getBukkitVersion().split("-", 2)[0];
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasClass(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
