# Module controls-server

A combined Magix event loop server with web server for visualization.

## Documentation

- [Controls Server Endpoints](./docs/endpoints.md): Complete reference for HTTP, WebSocket, and Magix endpoints for inspecting device trees, reading/writing properties, subscribing to property updates, dispatching messages, and exporting historical storage data.


## Usage

## Artifact:

The Maven coordinates of this project are `space.kscience:controls-server:0.5.0-dev-7`.

**Gradle Kotlin DSL:**
```kotlin
repositories {
    maven("https://repo.kotlin.link")
    mavenCentral()
}

dependencies {
    implementation("space.kscience:controls-server:0.5.0-dev-7")
}
```
