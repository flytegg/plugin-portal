package gg.flyte.pluginportal.common.runtime

import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.representer.Representer
import java.io.File
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Small YAML document abstraction shared by both platform adapters. */
class YamlConfiguration private constructor(private var values: MutableMap<String, Any?>, private var separator: Char) {
    constructor() : this(linkedMapOf(), '.')
    companion object {
        fun loadConfiguration(file: File) = YamlConfiguration().apply {
            if (file.exists()) loadFromString(file.readText())
        }
    }
    fun options() = this
    fun pathSeparator(value: Char) = apply { separator = value }

    @Synchronized fun loadFromString(content: String) {
        val loaded = Yaml(SafeConstructor(LoaderOptions())).load<Any?>(content)
        require(loaded == null || loaded is Map<*, *>) { "YAML root must be a mapping" }
        @Suppress("UNCHECKED_CAST")
        values = (loaded as? Map<String, Any?>)?.toMutableMap() ?: linkedMapOf()
    }
    @Synchronized fun get(path: String): Any? {
        var current: Any? = values
        path.split(separator).forEach { part -> current = (current as? Map<*, *>)?.get(part) }
        return current
    }
    fun contains(path: String) = get(path) != null
    fun getString(path: String, default: String? = null): String? = get(path)?.toString() ?: default
    fun getBoolean(path: String, default: Boolean = false): Boolean = get(path) as? Boolean ?: default
    fun getStringList(path: String): List<String> = (get(path) as? List<*>)?.filterIsInstance<String>() ?: emptyList()
    @Synchronized fun getKeys(deep: Boolean): Set<String> {
        require(!deep) { "Only direct YAML keys are supported" }
        return values.keys.toSet()
    }
    fun getConfigurationSection(path: String): YamlConfiguration? {
        @Suppress("UNCHECKED_CAST")
        val section = get(path) as? Map<String, Any?> ?: return null
        return YamlConfiguration(section.toMutableMap(), separator)
    }
    @Synchronized fun set(path: String, value: Any?) {
        val parts = path.split(separator)
        var current = values
        for (part in parts.dropLast(1)) {
            @Suppress("UNCHECKED_CAST")
            val child = (current[part] as? Map<String, Any?>)?.toMutableMap() ?: linkedMapOf()
            current[part] = child
            current = child
        }
        if (value == null) current.remove(parts.last()) else current[parts.last()] = value
    }
    @Synchronized fun save(file: File) {
        file.absoluteFile.parentFile.mkdirs()
        val dumper = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            isProcessComments = true
        }
        val yaml = Yaml(SafeConstructor(LoaderOptions()), Representer(dumper), dumper, LoaderOptions().apply { isProcessComments = true })
        val document = yaml.represent(values)
        // Keep the comments of the file being replaced; Bukkit's config did, and 3.x configs rely on them.
        if (file.exists()) runCatching { file.reader().use(yaml::compose) }.getOrNull()?.let { copyComments(it, document) }
        val text = StringWriter().also { yaml.serialize(document, it) }.toString()
        val temporary = Files.createTempFile(file.absoluteFile.parentFile.toPath(), ".${file.name}", ".tmp")
        try {
            Files.writeString(temporary, text)
            Files.move(temporary, file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temporary) }
    }

    private fun copyComments(from: Node, to: Node) {
        to.blockComments = from.blockComments
        to.inLineComments = from.inLineComments
        to.endComments = from.endComments
        if (from !is MappingNode || to !is MappingNode) return
        val previous = from.value.associateBy { (it.keyNode as? ScalarNode)?.value }
        for (entry in to.value) {
            val match = previous[(entry.keyNode as? ScalarNode)?.value] ?: continue
            copyComments(match.keyNode, entry.keyNode)
            copyComments(match.valueNode, entry.valueNode)
        }
    }
}
