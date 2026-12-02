# Ports

The `ports` feature provides a common API for byte-level asynchronous data communication with hardware and network endpoints. It handles sending and receiving raw byte arrays or specialized phrases (delimited/framed messages).

## Core Port Interfaces

- **`AsynchronousPort`**: A non-blocking port that sends bytes asynchronously via `send(ByteArray)` / `send(String)` and receives incoming byte chunks via a `Flow<ByteArray>` obtained from `subscribe()`. Supports lifecycle management (`start()`, `stop()`, `lifecycleState`).
- **`SynchronousPort`**: A request-response port interface ensuring single-active-request mutex semantics (`respond { ... }`, `respondFixedMessageSize`, `respondAsSource`).
- **Synchronous Adapter**: Any `AsynchronousPort` can be wrapped into a `SynchronousPort` using `port.asSynchronousPort(mutex)`.

## Standard Port Implementations in `controls-core`

The `controls-core` module provides standard JVM NIO-based port implementations:

- **`ChannelPort`**: An asynchronous port wrapping a Java NIO `ByteChannel` for general socket/channel communication.
- **`TcpPort`**: Factory and convenience functions to create and connect TCP ports:
  - `TcpPort.build(context, host, port)`
  - `TcpPort.start(context, host, port)`
- **`UdpPort`**: Factory and convenience functions to create and connect UDP ports supporting remote and optional local binding:
  - `UdpPort.build(context, remoteHost, remotePort, localPort, localHost)`
  - `UdpPort.start(context, remoteHost, remotePort, localPort, localHost)`
- **`DatagramChannelPort`**: An asynchronous port wrapping a `DatagramChannel` for direct datagram receiving and transmission.
- **`Ports` & `JvmPortsPlugin`**: DataForge plugin for loading and building ports dynamically from `Meta` configurations (e.g., `type = "tcp"`, `type = "udp"`).

> *Note: Serial ports (`controls-serial`) and Ktor-based network ports (`controls-ports-ktor`) are provided in separate modules.*

## Delimiters and Phrase Processing Tools

Hardware protocols frequently group byte streams into delimited phrases (e.g., text commands terminated by `\r\n` or semicolon). The `space.kscience.controls.ports` package provides extension tools to handle framing:

### Asynchronous Delimiter Extensions

- **`AsynchronousPort.stringsDelimitedIncoming(delimiter: String): Flow<String>`**: Emits complete UTF-8 strings split by the given string delimiter.
- **`AsynchronousPort.delimitedIncoming(delimiter: ByteArray): Flow<ByteArray>`**: Emits complete byte array phrases split by the given byte sequence delimiter.
- **`Flow<ByteArray>.withDelimiter(delimiter: ByteArray): Flow<ByteArray>`**: Transforms an arbitrary stream of incoming byte chunks into delimited message byte arrays.
- **`Flow<ByteArray>.withStringDelimiter(delimiter: String): Flow<String>`**: Transforms incoming byte chunks into UTF-8 decoded strings split by delimiter.

### Synchronous Delimiter Extensions

- **`SynchronousPort.respondStringWithDelimiter(data: String, delimiter: String): String`**: Sends a string request and waits for the first incoming response string up to the specified delimiter.
- **`SynchronousPort.respondWithDelimiter(data: ByteArray, delimiter: ByteArray): ByteArray`**: Sends a request and waits for a response byte array up to the specified delimiter.

### Additional I/O Tools

- **`Flow<ByteArray>.consumeAsSource(scope: CoroutineScope): Source`**: Bridges an incoming byte flow into a `kotlinx.io.Source` buffer.

## Examples

### 1. Asynchronous UDP / TCP with Delimiters

```kotlin
// Start a TCP port
val port = TcpPort.start(context, host = "192.168.1.100", port = 5000)

// Listen for line-delimited phrases
launch {
    port.stringsDelimitedIncoming("\r\n").collect { line ->
        println("Received line: $line")
    }
}

// Send commands
port.send("GET_STATUS\r\n")
```

### 2. Synchronous Request-Response with Delimiters

```kotlin
val syncPort = port.asSynchronousPort()

val response = syncPort.respondStringWithDelimiter("READ_TEMP\n", delimiter = "\n")
println("Device response: $response")
```

### 3. Dynamic Port Configuration via DataForge Plugin

```kotlin
val meta = Meta {
    "type" put "tcp"
    "host" put "127.0.0.1"
    "port" put 9099
}

val portsPlugin = context.request(Ports)
val port = portsPlugin.buildAsynchronousPort(meta)
port.start()
```

## Demos and Tests

- **Tests**:
  - `../src/commonTest/kotlin/space/kscience/controls/ports/PortDelimiterTest.kt`: Unit tests for phrase splitting, delimiter handling, and fragmented chunk parsing.
  - `../src/jvmTest/kotlin/space/kscience/controls/ports/ChannelPortTest.kt`: Integration tests for TCP/UDP communication and delimiter streams over socket channels.
  - `../src/jvmTest/kotlin/space/kscience/controls/ports/AsynchronousPortIOTest.kt`: Additional port I/O tests.
- **Demos**: 
  - `../../controls-modbus`: Implements Modbus protocol over ports.
  - `../../controls-serial`: Provides serial port implementation for the ports API.
  - `../../controls-ports-ktor`: Multiplatform Ktor-based network ports.
  - `../../demo/mks-pdr900`: Demo for a real device using ports.

<!-- LLM generated code: Documentation for Ports feature, standard ports, and delimiter tools -->
