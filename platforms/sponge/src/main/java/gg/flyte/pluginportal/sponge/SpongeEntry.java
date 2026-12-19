package gg.flyte.pluginportal.sponge;

import gg.flyte.pluginportal.bootstrap.PortalEntry;

/** Sponge registers commands before the server starts, so the entry also takes the registration event. */
public interface SpongeEntry extends PortalEntry {
    void registerCommands(Object registerCommandEvent);
}
