package space.kscience.controls.manager

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.kscience.dataforge.context.AbstractPlugin
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.PluginFactory
import space.kscience.dataforge.context.PluginTag
import space.kscience.dataforge.meta.*
import space.kscience.dataforge.names.Name
import space.kscience.dataforge.names.parseAsName

/**
 * A context plugin that provides a mutable registry.
 *
 * Registry entries are addressed by [Name] keys and can be read from or written to at runtime.
 * Read operations combine values from the local registry, configured defaults, and the parent
 * context registry, if available. Local registry values have precedence over defaults, and
 * defaults have precedence over parent registry values.
 *
 * The plugin can be configured with default values and protected keys. Protected keys are
 * read-only for this registry and cannot be overwritten with [write].
 *
 * @param meta plugin configuration containing optional defaults and protected key declarations.
 */
public class RegistryPlugin(meta: Meta) : AbstractPlugin(meta) {
    override val tag: PluginTag get() = Companion.tag

    private val registry: MutableMeta = MutableMeta()

    private val defaultValues = meta[defaults]

    private val protectedKeyNames = meta[protectedKeys]?.map { it.parseAsName() } ?: emptyList()

    /**
     * Reads registry value associated with the specified key.
     *
     * The returned value is composed from the value stored in this registry, the configured default value,
     * and the value available from the parent context registry, when any of them exists.
     *
     * @param key the name of the metadata entry to read.
     * @return the metadata associated with the key, or null if no registry, default, or parent value exists.
     */
    public fun read(key: Name): Meta? {
        val registryValue = registry[key]
        val defaultValue = defaultValues?.get(key)
        val parentValue = context.parent?.plugins?.get(RegistryPlugin)?.read(key)
        return if (registryValue != null || defaultValue != null || parentValue != null) {
            Laminate(registryValue, defaultValue, parentValue)
        } else {
            null
        }

    }

    private val mutex = Mutex()

    /**
     * Writes a registry value associated with the specified key.
     *
     * The value is stored in this registry and replaces any previously stored value for the same key.
     * Protected keys cannot be written and cause an error.
     *
     * @param key the name of the metadata entry to write.
     * @param value the metadata value to associate with the key.
     */
    public suspend fun write(key: Name, value: Meta) {
        if (key in protectedKeyNames) error("Key $key is protected")
        mutex.withLock {
            registry[key] = value
        }
    }

    public companion object : PluginFactory<RegistryPlugin>, MetaSpec() {
        override val tag: PluginTag = PluginTag("registry", group = PluginTag.DATAFORGE_GROUP)

        /**
         * Default values
         */
        public val defaults: MetaRef<Meta> by metaItem()

        /**
         * Keys that could not be written to
         */
        public val protectedKeys: MetaRef<List<String>> by stringList()

        override fun build(context: Context, meta: Meta): RegistryPlugin = RegistryPlugin(meta)

    }
}

/**
 * Reads the context registry value associated with the specified key.
 */
public fun Context.readRegistry(key: Name): Meta? = plugins[RegistryPlugin]?.read(key)

public fun Context.readRegistry(key: String): Meta? = readRegistry(key.parseAsName())

/**
 * Writes the context registry value associated with the specified key.
 */
public suspend fun Context.writeRegistry(key: Name, value: Meta) {
    plugins[RegistryPlugin]?.write(key, value) ?: error("Registry plugin not registered")
}

public suspend fun Context.writeRegistry(key: String, value: Meta){
    writeRegistry(key.parseAsName(), value)
}