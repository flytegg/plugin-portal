package org.spongepowered.plugin

import org.apache.logging.log4j.Logger
import org.apache.maven.artifact.versioning.ArtifactVersion
import org.spongepowered.plugin.metadata.PluginMetadata

interface PluginContainer {
    fun metadata() = PluginMetadata { object : ArtifactVersion { override fun toString() = "4.0.1" } }
    fun logger() = object : Logger {}
}
