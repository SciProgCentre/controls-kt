# Changelog

## Unreleased

### Added

- Add context registry storage and `RegistryPlugin`.
- Add synchronous and asynchronous serial communication tests using the virtual serial bridge in `controls-serial`.
- Add tests for `TcpPort` construction, TCP communication, and connection lifecycle in `controls-core`.

### Changed
- Synchronous port uses Source instead of flow of chunks

### Deprecated

### Removed

### Fixed

- Handle cancellation-induced stream closure while shutting down the Linux virtual serial bridge.

### Security

## 0.5.0 - 2026-12-02

### Added

- Update documentation on ports in `controls-core/docs/ports.md` to cover standard ports (ChannelPort, TcpPort, UdpPort, DatagramChannelPort) and delimiter/phrase processing tools.
- Add tests for delimiter handling with asynchronous ports and UDP channel ports in `controls-core`.
- Add tests for `ChannelPort` UDP communication and `DatagramChannelPort` subscription in `controls-core`.
- Add documentation for `controls-server` HTTP and WebSocket endpoints in `controls-server/docs/endpoints.md`.
- Add documentation on storage organization and strategies in the data platform demo (`demo/data-platform-demo/docs/storage-organization.md`).
- Add documentation on `FileDeviceMessageStorage` in `controls-storage/docs/fileDeviceMessageStorage.md`.
- Add `compressHistory` option to `FileDeviceMessageStorage` to convert rotated JSONL files to ZIP-compressed envelope (`.df`) files in the background.
- Add documentation for `TagTableConfiguration` JSON serialization structure in `controls-table/docs/tagTableConfiguration.md`.
- Add documentation for `ConstructorDeviceConfiguration` JSON serialization structure in `controls-constructor/docs/deviceConfiguration.md`.
- Implement the Wet Gas Cleaning Plant digital twin simulation model and standalone Compose Desktop demonstrator entry point in `demo/constructor/src/jvmMain/kotlin/WetGasCleaningPlant.kt`.
- Add configuration-based `tableExporter` construction and CSV export of selected tags, quality, and source state in the data platform demo.
- Implement `tableExporter` for merging tag and device-property histories into a time-aligned table.
- Add File-based implementation for DeviceMessageStorage `FileDeviceMessageStorage` in `controls-storage`.
- Add tests for malformed file reading in `FileDeviceMessageStorage`.
- Add `includeOldValues` flag for `readTimeSeries`, `flowBinaryData`, and `storeData` in `controls-table`.
- Add documentation on TagState, quality configuration, and evaluation algorithms to `controls-table` docs.
- Add tests to `ComputationDevice` and register it as device factory in `ControlsExpressionPlugin` for `ConstructorPlugin.construct` support.
- Add tests for numerical correctness for `integrate` and `differentiate`.
- Add tests for formula-based `math` expressions and `MathValueStateFactory`.
- Separate module controls-expressions to evaluate expressions on ValueState
- Add `TagTablePlugin.register` to register tables without starting acquisition.
- Add division, mean and numeric constants to state expressions.
- Read holding registers, coils, discrete inputs and float values in Modbus tag table columns.
- Renamed method `build` to `buildDevice` in DeviceWithStateBuilder to avoid possible conflict with `build` in Factory.
- Add `SpecificDevice` and `SpecificDeviceTree` to add specification safety in the form of compile-time type safety.
- Controls-utilities module with `Alarm` and `Accumulator` virtual devices.
- `ConstructorBinding` and `BoundStateHolder` for named component inputs.
- Nullable expressions and `StateExpression.State` for value-state factories.
- Parameter descriptors for Alarm and Accumulator.
- Add write extensions for modbus

### Changed

- Refactor `deviceTreeModule` to use plain endpoint structure mirroring device API (`readProperty`, `writeProperty`, `subscribeToProperty`).
- Update controls server routes and tests to include capabilities for devices and message storages.
- `parameters` and `meta` are replaced with `attributes` for all property and device configurations for better consistency 
- Separate property value flow for properties in devices
- Simplified caching logic in caching device. No longer uses internal API.
- ValueStateExpression uses contextual bindings. Direct device property binding is removed. Instead, we use state via ConstructorPlugin.
- StateExpressions renamed to ValueStateExpressions.
- Expressions moved to a separate module.
- **BREAKING** `TagTable` implementations must provide `readTagWithTime` and expose messages as `SharedFlow`.
- **BREAKING** `DeviceConfiguration` is renamed to `ConstructorDeviceConfiguration`.
- **BREAKING** `templates` is renamed to `components` in constructor configuration.
- Device and value-state factories resolve by full name; ambiguous short names are rejected.
- `AlarmSetting` thresholds default to null; at least one threshold is still required.

### Deprecated

- UdpSocketPort

### Fixed

- Fix write exception on logical properties and add unit tests for DeviceBuilder property accessibility (readable, writeable, and logical).
- Watch storage subdirectories recursively, including newly created directories, and remove deleted subtree entries from the index.
- Close Ktor TCP and UDP sockets and selector managers when ports stop or fail to open.
- Add error handling for property subscription and async writing (quasi-synchronous access is handled by the caller)
- Include quality columns in PLC and replay time-series headers when requested.
- Give native envelope metadata its final name only after it is written, so a running index does not read partial files.
- Use quality names when reading tag values with quality metadata.
- Register the storage index monitor before the initial scan, so files created meanwhile are indexed once, and let the next query retry a failed start.
- Scan the storage directory again after a watch overflow instead of stopping the storage index monitor.
- Fix trapezoid accumulation and initial state in `ValueState.integrate`.
- Fix duplicate registration of `deviceProperty` factory in `ControlsExpressionPlugin` and dependency list serialization in `MathValueStateFactory`.
- Preserve OPC status and source timestamps in Meta reads while keeping server-time samples; outbound quality-only forwarding is unchanged.
- Keep scalar OPC payloads scalar when Meta contains only reserved `@opc` annotations.
- Do not add storage anchor rows when compression is disabled.
- Rebuild storage index intervals on start and wait for the directory monitor to stop.
- Use the distant past as the timestamp of an empty state combination instead of failing.
- Report an undefined alarm state for NaN values.
- Order storage intervals by bounds and path for reliable deletion.
- Resolve and filter storage watch paths while serializing index tree access.
- Ignore repeated starts of device constructors.
- Report `ReplayTagTable` as started after a successful `start()`.
- Pass values and matching timestamps to timed collection and map state combinations.
- Read each input value and timestamp together in map and combine getters.
- Interrupt the directory monitor's blocking wait on cancellation.
- Keep sample timestamps in tag tables and provide current values without caching state in each tag adapter.
- Omit unknown source timestamps in OPC UA property updates.
- Close every observer of a producer timeline instead of failing on the second one.
- Compare the generation origin with the actual start event.
- Use relative source names in remote device message flows.
- Pass the configured target input name to component bindings.
- Fix initialization and source dependencies in `differentiate`; ignore null samples and invalid time marks.
- Return null from `resolveDeviceOrNull` when an existing ancestor has a missing descendant.
- Report invalid device library configuration instead of discarding validation results.
- Preserve source time in constructor property messages instead of stamping them with the current clock.
- Propagate converter descriptors to constructor properties while preserving caller overrides.
- Read explicit null values with nullable converters and include null in their descriptors.

## 0.4.0 - 2026-07-18

### Added

- Controls-table module to work with compact data from PLC
- Introduce separate classes for DeviceFactory and DeviceTreeFactory
- Add DeviceTreeSpec
- `TimerState` implements `Clock`.
- `setCachedValue` API for `CachingDevice` to directly manipulate cached value and solve circular write problem with virtual properties.
- Flow control simulation
- Value averaging plot extension
- PLC4X bindings
- Shortcuts to access all Controls devices in a magix network.
- `DeviceClient` properly evaluates lifecycle and logs
- `PeerConnection` API for direct device-device binary sharing
- DeviceDrawable2D intermediate visualization implementation
- New interface `WithLifeCycle`. Change Port API to adhere to it.

### Changed

- Flow and mechanical models moved to controls-models modules
- Minor change to the continuous model library
- **BREAKING** Removed Model and replaced it with Device.
- **BREAKING** DeviceHub is renamed to `DeviceTree`, has optional `rootDevice` and its children are `DeviceTree`s instead of `Device`s.
- **BREAKING** DeviceHub works with string device names instead of `Name`.
- ValueState now works both with and without time mark. Time is automatically provided and could be accessed with several new methods. 
- **BREAKING** Full refactor of device spec and device builders. Now device spec is a separate content. There is a `DeviceWithStateFactory` that could be used to create both specification and device factory at the same time. 
- Add optional names to model states and submodels
- `StateContainer` renamed to `Constructor`
- Separate StateContainer and MutableStateContainer
- `DeviceState` renamed to `ValueState`
- Update logic of `DeviceState` to properly address subscriptions.
- `getProperty` renamed to `getCachedProperty` for `CachingDevice`
- Milo migrated to the stable version
- Constructor properties return `DeviceState` in order to be able to subscribe to them
- Refactored ports. Now we have `AsynchronousPort` as well as `SynchronousPort`
- `DeviceClient` now initializes property and action descriptors eagerly.
- `DeviceHub` now works with `Name` instead of `NameToken`. Tree-like structure is made using `Path`. Device messages no longer have access to sub-devices.
- Add some utility methods to ports. Synchronous port response could be now consumed as `Source`.
- `DeviceLifecycleState` is replaced by `LifecycleState`.
- Time is now the mandatory first field of all device messages

### Fixed

- Fix a problem with rsocket endpoint with no filter.

## 0.3.0 - 2024-03-04

### Added

- Device lifecycle message
- Low-code constructor
- Automatic description generation for spec properties (JVM only)

### Changed

- Property caching moved from core `Device` to the `CachingDevice`
- `DeviceSpec` properties no explicitly pass property name to getters and setters.
- `DeviceHub.respondHubMessage` now returns a list of messages to allow querying multiple devices. Device server also returns an array.
- DataForge 0.8.0

### Fixed

- Property writing does not trigger change if logical state already is the same as value to be set.
- Modbus-slave triggers only once for multi-register write.
- Removed unnecessary scope in hub messageFlow

## 0.2.2-dev-1 - 2023-09-24

### Changed

- updating logical state in `DeviceBase` is now protected and called `propertyChanged()`
- `DeviceBase` tries to read property after write if the writer does not set the value.

## 0.2.1 - 2023-09-24

### Added

- Core interfaces for building a device server
- Magix service for binding controls devices (both as RPC client and server)
- A plugin for Controls-kt device server on top of modbus-rtu/modbus-tcp protocols
- A client and server connectors for OPC-UA via Eclipse Milo
- Implementation of byte ports on top os ktor-io asynchronous API
- Implementation of direct serial port communication with JSerialComm
- A combined Magix event loop server with web server for visualization.
- An API for stand-alone Controls-kt device or a hub.
- An implementation of controls-storage on top of JetBrains Xodus.
- A kotlin API for magix standard and some zero-dependency magix services
- Java API to work with magix endpoints without Kotlin
- MQTT client magix endpoint
- RabbitMQ client magix endpoint
- Magix endpoint (client) based on RSocket
- A magix event loop implementation in Kotlin. Includes HTTP/SSE and RSocket routes.
- Magix history database API
- ZMQ client endpoint for Magix
