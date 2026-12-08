package gg.flyte.pluginportal.common.managers

import gg.flyte.pluginportal.common.types.LocalPlugin
import gg.flyte.pluginportal.common.types.enums.MarketplacePlatform
import gg.flyte.pluginportal.common.util.JarPluginMetadata
import java.io.File

internal data class RecognizedPlatformIdentity(
    val platformId: String,
    val entryId: String,
)

internal data class RecognizedJar(
    val pluginName: String,
    val version: String,
    val platforms: Map<MarketplacePlatform, RecognizedPlatformIdentity>,
)

internal data class ManualUpdateJar(
    val file: File,
    val sha256: String,
    val sha512: String,
    val metadata: JarPluginMetadata?,
    val recognized: RecognizedJar? = null,
)

internal data class ManualUpdateLink(
    val plugin: LocalPlugin,
    val jar: ManualUpdateJar,
)

internal data class PendingManualUpdate(
    val plugin: LocalPlugin,
    val candidates: List<ManualUpdateJar>,
)

internal data class ManualUpdateReconciliation(
    val recovered: List<ManualUpdateLink>,
    val pending: List<PendingManualUpdate>,
    val unresolved: List<LocalPlugin>,
)

internal fun reconcileManualUpdates(
    stalePlugins: List<LocalPlugin>,
    candidateJars: List<ManualUpdateJar>,
): ManualUpdateReconciliation {
    data class Edge(val pluginIndex: Int, val jarIndex: Int, val confident: Boolean)

    val edges = mutableListOf<Edge>()
    stalePlugins.forEachIndexed { pluginIndex, plugin ->
        val recognizedMatches = candidateJars.mapIndexedNotNull { jarIndex, jar ->
            val identity = jar.recognized?.platforms?.get(plugin.platform)
            if (identity?.platformId == plugin.platformId && jar.recognized.version.isNotBlank()) {
                Edge(pluginIndex, jarIndex, confident = true)
            } else null
        }

        if (recognizedMatches.isNotEmpty()) {
            edges += recognizedMatches
            return@forEachIndexed
        }

        candidateJars.forEachIndexed { jarIndex, jar ->
            val metadata = jar.metadata ?: return@forEachIndexed
            if (jar.recognized != null) return@forEachIndexed
            val descriptorName = metadata.name ?: return@forEachIndexed
            val savedDescriptorName = plugin.descriptorName
            val expectedName = savedDescriptorName ?: plugin.name
            if (!descriptorName.equals(expectedName, ignoreCase = true)) return@forEachIndexed

            val savedMainClass = plugin.descriptorMainClass
            val mainClassMatches = savedMainClass == null || metadata.mainClass == savedMainClass
            val identityWasPreviouslyObserved = savedDescriptorName != null && mainClassMatches
            edges += Edge(pluginIndex, jarIndex, confident = identityWasPreviouslyObserved)
        }
    }

    val edgesByPlugin = edges.groupBy(Edge::pluginIndex)
    val edgesByJar = edges.groupBy(Edge::jarIndex)
    val recovered = mutableListOf<ManualUpdateLink>()
    val recoveredPluginIndexes = mutableSetOf<Int>()
    val recoveredJarIndexes = mutableSetOf<Int>()

    edges.forEach { edge ->
        if (
            edge.confident && edgesByPlugin[edge.pluginIndex]?.size == 1 &&
            edgesByJar[edge.jarIndex]?.size == 1 &&
            recoveredPluginIndexes.add(edge.pluginIndex) && recoveredJarIndexes.add(edge.jarIndex)
        ) {
            recovered += ManualUpdateLink(stalePlugins[edge.pluginIndex], candidateJars[edge.jarIndex])
        }
    }

    val pending = edgesByPlugin
        .filterKeys { it !in recoveredPluginIndexes }
        .map { (pluginIndex, pluginEdges) ->
            PendingManualUpdate(
                plugin = stalePlugins[pluginIndex],
                candidates = pluginEdges.map { candidateJars[it.jarIndex] },
            )
        }
    val unresolved = stalePlugins.filterIndexed { index, _ -> index !in edgesByPlugin }

    return ManualUpdateReconciliation(recovered, pending, unresolved)
}

internal fun LocalPlugin.recoveredWith(jar: ManualUpdateJar): LocalPlugin {
    val recognizedIdentity = jar.recognized?.platforms?.get(platform)
        ?.takeIf { it.platformId == platformId }
    val metadata = jar.metadata
    return copy(
        entryId = recognizedIdentity?.entryId ?: entryId,
        name = jar.recognized?.pluginName ?: name,
        version = jar.recognized?.version ?: metadata?.version ?: version,
        sha256 = jar.sha256,
        sha512 = jar.sha512,
        descriptorName = metadata?.name ?: descriptorName,
        descriptorMainClass = metadata?.mainClass ?: descriptorMainClass,
        descriptorVersion = metadata?.version ?: descriptorVersion,
        manualUpdateUnresolved = false,
    )
}