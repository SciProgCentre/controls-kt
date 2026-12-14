# Context Registry

The `RegistryPlugin` provides a mutable, hierarchical, context-level metadata storage within `Controls-kt`. Registry entries are addressed by DataForge `Name` keys and can be read or written at runtime.

## Key Features

- **Hierarchical Layering**: Read operations combine values from the local registry, configured defaults, and the parent context registry using a `Laminate`. Local registry values take precedence over defaults, and defaults take precedence over parent values.
- **Thread-Safe Writes**: Runtime writes are synchronized using a coroutine `Mutex`.
- **Configured Defaults**: Initial or fallback values can be supplied in the plugin configuration under `defaults`.
- **Protected Keys**: Sensitive or static keys can be configured as `protectedKeys`, making them read-only and preventing modification via `write`.
- **Context Extensions**: Provides convenient `context.readRegistry()` and `context.writeRegistry()` extensions supporting both `Name` and `String` keys.

## Working with Context Registry

### Installing and Configuring the Plugin

You can install `RegistryPlugin` into a `Context` and configure defaults or protected keys:

```kotlin
val context = Context {
    plugin(RegistryPlugin) {
        // Set default values
        defaults(Meta {
            "server.host" put "localhost"
            "server.port" put 8080
        })
        
        // Protect specific keys from being overwritten
        protectedKeys("server.host")
    }
}
```

### Reading and Writing Registry Entries

Use the `Context` extension functions to read and write metadata:

```kotlin
// Read configuration with fallback to defaults or parent context
val port = context.readRegistry("server.port")?.int ?: 8080

// Write a runtime value
context.writeRegistry("sensor.calibration", Meta { "offset" put 1.5 })

// Reading a protected key succeeds, but writing to it throws an error
val host = context.readRegistry("server.host")?.string
// context.writeRegistry("server.host", "remoteHost".asMeta()) // throws IllegalStateException
```

### Context Hierarchy and Inheritance

When contexts are nested, child contexts inherit registry entries from parent contexts:

```kotlin
val parentContext = Context("parent") {
    plugin(RegistryPlugin)
}
parentContext.writeRegistry("shared.config", "parentValue".asMeta())

val childContext = parentContext.buildContext("child") {
    plugin(RegistryPlugin)
}

// childContext reads "parentValue" from parentContext registry
val inheritedValue = childContext.readRegistry("shared.config")?.string // "parentValue"

// Overriding in child context does not affect parent context
childContext.writeRegistry("shared.config", "childValue".asMeta())
```

## Demos and References

- **Demos**: `../../demo/data-platform-demo`: Demonstrates initializing `RegistryPlugin` from JSON configuration and reading runtime registry properties.
- **Source**: `../src/commonMain/kotlin/space/kscience/controls/manager/RegistryPlugin.kt`

<!-- LLM generated code: Documentation for Context Registry feature -->
